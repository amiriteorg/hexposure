"""Our own nodes, with the real ComfyUI but without a graphics card: COMFY=path/to/ComfyUI python nodes/test_nodes.py

Not in tests/, because the station's comfy.py would hide ComfyUI's own "comfy"."""

import json
import os
import shutil
import subprocess
import sys
import tempfile
import types
import unittest
from fractions import Fraction
from pathlib import Path
from unittest.mock import patch

COMFY = os.environ.get("COMFY")


@unittest.skipUnless(COMFY, "COMFY says where ComfyUI is")
class Nodes(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        sys.argv = [sys.argv[0], "--cpu"]  # ComfyUI reads its own options from here
        sys.path[:0] = [COMFY, str(Path(__file__).resolve().parent)]
        import comfy.options
        comfy.options.enable_args_parsing()
        import folder_paths
        import hexposure_nodes
        cls.node, cls.folder = hexposure_nodes.Loras(), tempfile.TemporaryDirectory()
        folder_paths.folder_names_and_paths["loras"] = ([cls.folder.name], {".safetensors"})

    @classmethod
    def tearDownClass(cls):
        cls.folder.cleanup()

    def setUp(self):
        import comfy.model_patcher
        import torch
        torch.manual_seed(1)
        torch.set_default_dtype(torch.float64)  # with 32 bits, rounding alone makes a difference of 0.00002 here
        self.addCleanup(torch.set_default_dtype, torch.float32)
        net = torch.nn.Module()
        net.diffusion_model = torch.nn.Sequential(torch.nn.Linear(6, 8), torch.nn.Linear(8, 5))
        net.model_config = types.SimpleNamespace(unet_config={})
        self.net, self.before = net, [layer.weight.clone() for layer in net.diffusion_model]
        self.model = comfy.model_patcher.ModelPatcher(net, torch.device("cpu"), torch.device("cpu"))

    def lora(self, name, *layers, alpha=None, extra=None):
        """Writes a LoRA and gives back what it adds to each layer."""
        import safetensors.torch
        import torch
        file, adds = {}, {}
        for i in layers:
            high, wide = self.before[i].shape
            up, down = torch.randn(high, 2), torch.randn(2, wide)
            file |= {f"diffusion_model.{i}.lora_B.weight": up, f"diffusion_model.{i}.lora_A.weight": down}
            if alpha:
                file[f"diffusion_model.{i}.alpha"] = torch.tensor(alpha)
            adds[i] = up @ down * (alpha / 2 if alpha else 1)
        safetensors.torch.save_file(file | (extra or {}), Path(self.folder.name) / name)
        return adds

    def shows(self, model, changes):
        """Draws with the model, and compares with a model that has the changes in its numbers."""
        import torch
        self.enterContext(torch.inference_mode())  # as ComfyUI does it
        x = torch.randn(2, 1500, 6)  # more than goes through in one piece
        bias = [layer.bias for layer in self.net.diffusion_model]
        want = x
        for i, weight in enumerate(self.before):
            want = torch.nn.functional.linear(want, weight + changes.get(i, 0), bias[i])
        model.patch_model(load_weights=False)
        model.inject_model()
        got = self.net.diffusion_model(x)
        model.eject_model()
        self.assertLess((got - want).abs().max().item(), 1e-12)
        plain = self.net.diffusion_model(x)
        self.assertTrue(torch.equal(plain, torch.nn.functional.linear(torch.nn.functional.linear(x, self.before[0], bias[0]), self.before[1], bias[1])), "the model is as before")

    def test_several_loras_work_together(self):
        a, b = self.lora("a.safetensors", 0, 1), self.lora("b.safetensors", 1, alpha=4.0)
        for _ in range(2):
            model, = self.node.add(self.model, json.dumps([["a.safetensors", 0.5], ["b.safetensors", 2.0]]))
            self.shows(model, {0: a[0] * 0.5, 1: a[1] * 0.5 + b[1] * 2})
        model, = self.node.add(self.model, json.dumps([["b.safetensors", 1.0], ["a.safetensors", 0]]))
        self.shows(model, {1: b[1]})

    def test_what_is_no_plain_lora_goes_into_the_model(self):
        import torch
        self.lora("dora.safetensors", 1, extra={"diffusion_model.1.dora_scale": torch.ones(5, 1), "diffusion_model.0.diff_b": torch.ones(8)})
        model, = self.node.add(self.model, json.dumps([["dora.safetensors", 1.0]]))
        self.assertEqual(model.injections, {})
        self.assertEqual(set(model.patches), {"diffusion_model.1.weight", "diffusion_model.0.bias"})

    def test_a_lora_for_another_model_is_refused(self):
        import safetensors.torch
        import torch
        safetensors.torch.save_file({"lora_unet_other.lora_up.weight": torch.ones(2, 2)}, Path(self.folder.name) / "other.safetensors")
        with self.assertRaisesRegex(ValueError, "made for another model"):
            self.node.add(self.model, json.dumps([["other.safetensors", 1.0]]))

    # Videos

    def film(self, name, count, sound=True, turn=0, size=(64, 48)):
        """A video whose pictures are all of another grey, with uneven times as from a phone."""
        import av
        import numpy as np
        path, times = Path(self.folder.name) / name, []
        with av.open(str(path), "w") as file:
            stream = file.add_stream("libx264", rate=25, options={"crf": "1"})
            coder = stream.codec_context
            coder.width, coder.height, coder.pix_fmt = *size, "yuv420p"
            stream.time_base = coder.time_base = Fraction(1, 9000)
            voice = file.add_stream("aac", rate=48000, layout="mono") if sound else None
            for i in range(count):
                picture = np.full((size[1], size[0], 3), 20 + i * 3, np.uint8)
                picture[:8, :8] = 250  # one corner, to see how it is turned
                frame = av.VideoFrame.from_ndarray(picture, format="rgb24")
                frame.pts, frame.time_base = i * 360 + i % 3 * 40, Fraction(1, 9000)
                times.append(frame.pts)
                file.mux(stream.encode(frame))
            file.mux(stream.encode(None))
            if voice:
                noise = av.AudioFrame.from_ndarray((np.sin(np.arange(48000) / 20) * 0.2).astype(np.float32)[None], format="fltp", layout="mono")
                noise.sample_rate, noise.pts = 48000, 0
                file.mux(voice.encode(noise))
                file.mux(voice.encode(None))
        if turn:
            flat = path.replace(path.with_name("flat.mp4"))
            subprocess.run(["ffmpeg", "-v", "error", "-y", "-display_rotation:v:0", str(turn), "-i", str(flat), "-map", "0", "-c", "copy", "-video_track_timescale", "9000", str(path)], check=True)
        return path, times

    def redraw(self, count, **more):
        """Enlarges a video without a model. Gives back what the two models got, and the pictures of the result."""
        import av
        import numpy as np
        from hexposure_nodes import enlarge
        (source, times), to, got = self.film("in.mp4", count, **more), Path(self.folder.name) / "out.mp4", []

        def level(pictures):
            return [round((float(p[40:, 40:].mean()) - 20) / 3) for p in pictures]

        class Relay:
            def small(self, picture):
                return picture

            def begin(self, pictures):
                got.append(level(pictures))

            def between(self, number, pictures):
                got.append((number, level(pictures)))
                return [np.repeat(np.repeat(p, 2, 0), 2, 1) for p in pictures]

        high, wide = (64, 48) if more.get("turn") else (48, 64)
        enlarge.redraw(source, to, wide * 2, high * 2, Relay())
        with av.open(str(to)) as file:
            frames = [(f.pts * f.time_base, f.to_ndarray(format="rgb24")) for f in file.decode(video=0)]
        with av.open(str(source)) as a, av.open(str(to)) as b:
            voices = [[bytes(p) for p in f.demux(f.streams.audio[0]) if p.size] if f.streams.audio else None for f in (a, b)]
        self.assertEqual(voices[0], voices[1], "the sound is the same")
        self.assertEqual([t for t, _ in frames], [Fraction(t, 9000) for t in times], "each picture comes when it came before")
        return got, [p for _, p in frames]

    def test_a_video_keeps_all_pictures_their_times_and_its_sound(self):
        from comfy.ldm.wan.model_vsr import relay_keyframes
        for count in (1, 2, 15, 16, 17, 31, 40):
            with self.subTest(count=count):
                (few, *parts), pictures = self.redraw(count)
                # The same pictures as in ComfyUI's own nodes, and each part goes from one of them to the next.
                self.assertEqual(few, relay_keyframes(count))
                self.assertEqual(parts, [(i, list(range(a, b + 1))) for i, (a, b) in enumerate(zip(few, few[1:] or few))])
                self.assertEqual(pictures[0].shape, (96, 128, 3))
                for i, picture in enumerate(pictures):
                    self.assertLess(abs(float(picture[40:, 40:].mean()) - (20 + i * 3)), 2.5, f"picture {i} of {count}")
        self.redraw(5, sound=False)

    def test_a_second_after_the_other_is_the_same_as_all_at_once(self):
        """With ComfyUI's real decoder, but with fewer layers and without what it learned."""
        import torch
        from comfy.ldm.wan.model_vsr import RelayFlash, relay_keyframes, relay_latent_size
        from hexposure_nodes.enlarge import Relay, colours
        torch.set_default_dtype(torch.float32)
        self.enterContext(torch.inference_mode())
        net = RelayFlash(4, dim=64, depth=2, num_heads=1, kv_groups=1, hidden_dim=64, head_dim=64)
        for p in net.parameters():
            p.data = torch.randn_like(p) * 0.1
        vae = types.SimpleNamespace(first_stage_model=net, decode=lambda x, vae_options: net.decode(x, **vae_options).movedim(1, -1))
        film, keys = (torch.rand(33, 40, 56, 3) * 255).byte(), relay_keyframes(33)
        relay = Relay(None, vae, 224, 160, 1)
        relay.device = torch.device("cpu")
        latent = torch.randn(1, 48, 4, *relay_latent_size(40, 56, net.latent_stride))
        relay.draw = lambda numbers: latent[:, :, numbers]
        relay.begin([relay.small(film[k].numpy()) for k in keys])
        whole = vae.decode(latent, {"lq_images": film.float() / 255})[0]
        whole = torch.stack([(colours(a, b / 255) * 255).round().byte() for a, b in zip(whole, film.float())])
        parts = []
        for i, (a, b) in enumerate(zip(keys, keys[1:])):
            parts += relay.between(i, list(film[a : b + 1].numpy()))[i > 0 :]
        self.assertEqual(len(parts), 33)
        self.assertGreater(whole.float().std().item(), 5)
        self.assertTrue(torch.equal(torch.stack([torch.from_numpy(p) for p in parts]), whole))

    def test_a_long_video_is_drawn_in_sections(self):
        import torch
        from hexposure_nodes.enlarge import BEFORE, TOGETHER, Relay
        relay, asked = Relay(None, types.SimpleNamespace(first_stage_model=types.SimpleNamespace(upscale_factor=4)), 64, 64, 1), []
        relay.draw = lambda numbers: asked.append((numbers[0], numbers[-1])) or torch.tensor(numbers).reshape(1, 1, -1, 1, 1)
        relay.begin([None] * 100)
        for i in range(99):
            self.assertEqual([relay.large(n).item() for n in (i, i + 1)], [i, i + 1])
        self.assertEqual(asked, [(0, TOGETHER - 1), (TOGETHER - BEFORE, 2 * TOGETHER - 1), (2 * TOGETHER - BEFORE, 99)])

    def test_the_models_get_pictures_of_a_useful_size(self):
        import numpy as np
        import torch
        from hexposure_nodes.enlarge import Relay
        vae = types.SimpleNamespace(first_stage_model=types.SimpleNamespace(upscale_factor=4))
        for (wide, high), (to_wide, to_high), want in (
            ((1024, 576), (1920, 1080), (1024, 576)), ((1024, 576), (3840, 2160), (1024, 576)), ((1920, 1080), (3840, 2160), (1116, 628)), ((320, 180), (3840, 2160), (960, 540)),
            ((1080, 1920), (1080, 1920), (628, 1116)), ((854, 480), (1920, 1080), (854, 480)),
        ):
            relay = Relay(None, vae, to_wide, to_high, 1)
            relay.device = torch.device("cpu")
            with self.subTest(source=(wide, high), to=(to_wide, to_high)):
                self.assertEqual(tuple(relay.small(np.zeros((high, wide, 3), np.uint8)).shape[1::-1]), want)

    def test_the_colours_stay(self):
        import torch
        from hexposure_nodes.enlarge import colours
        source = torch.rand(6, 10, 3).repeat_interleave(16, 0).repeat_interleave(16, 1) * 0.6 + 0.2
        fine = (torch.arange(320) % 2 * 0.1 - 0.05)[:, None]
        large = source.repeat_interleave(2, 0).repeat_interleave(2, 1)
        got = colours(large + fine + torch.tensor([0.03, 0.0, -0.05]), source)
        self.assertLess((got - large - fine).abs().max().item(), 1e-5)

    @unittest.skipUnless(shutil.which("ffmpeg"), "only ffmpeg's own program can mark a video as turned")
    def test_a_video_from_a_phone_is_upright(self):
        for turn, corner in ((90, (slice(-10, None), slice(0, 10))), (-90, (slice(0, 10), slice(-10, None)))):
            with self.subTest(turn=turn):
                _, pictures = self.redraw(3, turn=turn)
                self.assertEqual(pictures[0].shape, (128, 96, 3))
                self.assertGreater(float(pictures[0][corner].mean()), 200)
                self.assertLess(float(pictures[0].mean()), 40)

    # Editing

    def edit(self, count, every, start=0.0, change=None, sound=True, between=True):
        """Takes a piece out of a video, draws something into it, and puts it back. Gives the source, the result, and both of their times."""
        import av
        import torch
        from hexposure_nodes import edit
        torch.set_default_dtype(torch.float32)
        source, _ = self.film("in.mp4", 40, sound=sound, size=(320, 240))
        to = Path(self.folder.name) / "out.mp4"
        self.enterContext(patch.object(edit.folder_paths, "get_annotated_filepath", str))
        length = -(-(count - 1) // every // 4) * 4 + 1
        before, = edit.Clip().run(str(source), start, every, length, 160, 120)
        self.assertEqual(tuple(before.shape), (length, 120, 160, 3))
        after = (before + torch.randn_like(before) * 0.01 + 0.01).clamp(0, 1)
        change(after)
        if between and every > 1:
            steps = [torch.lerp(a, b, k / every) for a, b in zip(after, after[1:]) for k in range(every)]
            after = torch.stack([*steps, after[-1]])
        edit.put_back(source, to, before, after, start, every, count)
        films = []
        for path in (source, to):
            with av.open(str(path)) as file:
                films.append([(float(f.pts * f.time_base), f.to_ndarray(format="rgb24").astype(float)) for f in file.decode(video=0)])
        with av.open(str(to)) as file:
            heard = sum(1 for _ in file.decode(file.streams.audio[0])) if file.streams.audio else None
        return *films, heard

    def test_only_what_changed_goes_into_the_video(self):
        def red(pictures):
            pictures[:, 40:80, 60:100] = pictures.new_tensor([0.9, 0.1, 0.1])

        for count, every, start, between in ((25, 1, 0.0, True), (24, 2, 0.4, True), (17, 4, 0.2, True), (17, 4, 0.2, False)):
            with self.subTest(count=count, every=every, start=start, between=between):
                source, result, heard = self.edit(count, every, start, red, between=between)
                first = next(i for i, (t, _) in enumerate(source) if t >= start - 0.002)
                self.assertEqual(len(result), count)
                self.assertGreater(heard, 0)
                for (then, old), (now, new) in zip(source[first:], result):
                    self.assertAlmostEqual(then - source[first][0], now, places=3)
                    self.assertLess(abs(new[100:140, 140:180] - [230, 26, 26]).mean(), 12, "the new thing is there")
                    self.assertLess(abs(new[:, :80] - old[:, :80]).mean(), 1.5, "everything else is as it was")
                    self.assertLess(abs(new[200:] - old[200:]).mean(), 1.5)

    def test_a_new_style_changes_all_of_it(self):
        source, result, heard = self.edit(9, 1, 0.0, lambda pictures: pictures.copy_(1 - pictures), sound=False)
        self.assertEqual((len(result), heard), (9, None))
        for (_, old), (_, new) in zip(source, result):
            self.assertLess(abs(new - (255 - old))[20:-20, 20:-20].mean(), 6)

    def test_one_picture_is_tried_out(self):
        import torch
        from hexposure_nodes import edit
        from PIL import Image
        torch.set_default_dtype(torch.float32)
        source, _ = self.film("in.mp4", 40, size=(320, 240))
        self.enterContext(patch.object(edit.folder_paths, "get_annotated_filepath", str))
        before, = edit.Clip().run(str(source), 0.5, 2, 1, 160, 120)
        self.assertEqual(tuple(before.shape), (1, 120, 160, 3))
        after = before.clone()
        after[:, 40:80, 60:100] = after.new_tensor([0.9, 0.1, 0.1])
        edit.put_back(source, Path(self.folder.name) / "one.png", before, after, 0.5, 2, 1)
        with Image.open(Path(self.folder.name) / "one.png") as image:
            self.assertEqual((image.format, image.size), ("PNG", (320, 240)))
            self.assertLess(abs(torch.tensor(list(image.getpixel((160, 120)))) - torch.tensor([230, 26, 26])).float().mean(), 12)

    def test_pieces_fade_into_each_other(self):
        import torch
        from hexposure_nodes import edit
        one, two = torch.zeros(9, 2, 2, 3), torch.ones(9, 2, 2, 3)
        both, = edit.Join().run(one, two, 5)
        level = both[:, 0, 0, 0].tolist()
        self.assertEqual(len(level), 13)
        self.assertEqual((level[:4], level[9:]), ([0] * 4, [1] * 4))
        self.assertEqual([round(x * 6) for x in level[4:9]], [1, 2, 3, 4, 5])


if __name__ == "__main__":
    unittest.main()

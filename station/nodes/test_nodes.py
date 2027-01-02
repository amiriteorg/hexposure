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

    def film(self, name, count, sound=True, turn=0):
        """A video whose pictures are all of another grey, with uneven times as from a phone."""
        import av
        import numpy as np
        path, times = Path(self.folder.name) / name, []
        with av.open(str(path), "w") as file:
            stream = file.add_stream("libx264", rate=25, options={"crf": "1"})
            coder = stream.codec_context
            coder.width, coder.height, coder.pix_fmt = 64, 48, "yuv420p"
            stream.time_base = coder.time_base = Fraction(1, 9000)
            voice = file.add_stream("aac", rate=48000, layout="mono") if sound else None
            for i in range(count):
                picture = np.full((48, 64, 3), 20 + i * 3, np.uint8)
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

    def redraw(self, count, together, change=lambda picture, piece: picture, **more):
        """Enlarges a video without a model. Gives back how long the pieces were, the source and the result."""
        import av
        import numpy as np
        from hexposure_nodes import enlarge
        (source, times), to, pieces = self.film("in.mp4", count, **more), Path(self.folder.name) / "out.mp4", []

        def draw(pictures):
            pieces.append(len(pictures))
            return [change(np.repeat(np.repeat(p, 2, 0), 2, 1), len(pieces) - 1).copy() for p in pictures]

        high, wide = (64, 48) if more.get("turn") else (48, 64)
        enlarge.redraw(source, to, wide * 2, high * 2, together, draw)
        with av.open(str(to)) as file:
            frames = [(f.pts * f.time_base, f.to_ndarray(format="rgb24")) for f in file.decode(video=0)]
        with av.open(str(source)) as a, av.open(str(to)) as b:
            voices = [[bytes(p) for p in f.demux(f.streams.audio[0]) if p.size] if f.streams.audio else None for f in (a, b)]
        self.assertEqual(voices[0], voices[1], "the sound is the same")
        self.assertEqual([t for t, _ in frames], [Fraction(t, 9000) for t in times], "each picture comes when it came before")
        return pieces, [p for _, p in frames]

    def test_a_video_keeps_all_pictures_their_times_and_its_sound(self):
        for count, together, want in ((1, 9, [1]), (9, 9, [9]), (10, 9, [9, 9]), (14, 9, [9, 9]), (15, 9, [9, 9, 9]), (40, 21, [21, 21, 21])):
            with self.subTest(count=count):
                pieces, pictures = self.redraw(count, together)
                self.assertEqual(pieces, want)
                self.assertEqual(pictures[0].shape, (96, 128, 3))
                for i, picture in enumerate(pictures):
                    self.assertLess(abs(float(picture[40:, 40:].mean()) - (20 + i * 3)), 2.5, f"picture {i} of {count}")
        self.redraw(5, 9, sound=False)

    def test_pieces_go_over_into_each_other(self):
        pieces, pictures = self.redraw(14, 9, lambda picture, piece: picture * 0 + 60 + 80 * piece)
        self.assertEqual(pieces, [9, 9])
        levels = [round(float(p.mean())) for p in pictures]
        for level, want in zip(levels, [60] * 5 + [76, 92, 108, 124] + [140] * 5):
            self.assertAlmostEqual(level, want, delta=2)

    @unittest.skipUnless(shutil.which("ffmpeg"), "only ffmpeg's own program can mark a video as turned")
    def test_a_video_from_a_phone_is_upright(self):
        for turn, corner in ((90, (slice(-10, None), slice(0, 10))), (-90, (slice(0, 10), slice(-10, None)))):
            with self.subTest(turn=turn):
                _, pictures = self.redraw(3, 9, turn=turn)
                self.assertEqual(pictures[0].shape, (128, 96, 3))
                self.assertGreater(float(pictures[0][corner].mean()), 200)
                self.assertLess(float(pictures[0].mean()), 40)


if __name__ == "__main__":
    unittest.main()

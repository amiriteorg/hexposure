"""Draws a finished video again in a larger size, a second at a time."""

import contextlib
import math
from fractions import Fraction
from pathlib import Path

import av
import comfy.model_management
import comfy.sample
import comfy.utils
import folder_paths
import numpy as np
import torch
from av.video.reformatter import ColorPrimaries, ColorRange, Colorspace, ColorTrc
from comfy.ldm.wan.model_vsr import RELAY_KEYFRAME_INTERVAL as APART
from comfy.ldm.wan.model_vsr import relay_latent_size
from PIL import Image

MOST = 700_000  # Dots of a picture that the models get, where the result doesn't need more.
TOGETHER, BEFORE = 40, 4  # How many pictures the large model draws at once, and how many of those before it sees again. 40 are 25 seconds.


class Enlarge:
    """RelayVSR for videos of any length.

    Its large model draws one picture in fifteen, and the small one draws those between two of them. ComfyUI's own nodes hold the whole video in
    memory, before and after: 5 seconds in 4K have 12 GB. But the small model needs nothing except the two large pictures around it. So this node
    reads, draws and writes fifteen pictures after the other, and what comes out is the same.
    """

    @classmethod
    def INPUT_TYPES(cls):
        return {"required": {
            "model": ("MODEL",), "vae": ("VAE",), "video": ("STRING", {"tooltip": "A file in the input folder."}), "width": ("INT", {"min": 16, "max": 8192}),
            "height": ("INT", {"min": 16, "max": 8192}), "seed": ("INT", {"min": 0, "max": 2**63 - 1}), "filename_prefix": ("STRING",),
        }}

    RETURN_TYPES = ()
    OUTPUT_NODE = True
    FUNCTION = "run"
    CATEGORY = "hexposure"

    def run(self, model, vae, video, width, height, seed, filename_prefix):
        folder, name, number, _, _ = folder_paths.get_save_image_path(filename_prefix, folder_paths.get_output_directory(), width, height)
        source, to = folder_paths.get_annotated_filepath(video), Path(folder) / f"{name}_{number:05}_.mp4"
        try:
            redraw(source, to, width, height, Relay(model, vae, width, height, seed))
        except BaseException:
            to.unlink(missing_ok=True)
            raise
        return {"ui": {"images": [{"filename": to.name, "subfolder": "", "type": "output"}]}}


class Relay:
    """The two models of RelayVSR."""

    def __init__(self, model, vae, width, height, seed):
        self.model, self.vae, self.size, self.seed = model, vae, (height, width), seed
        self.times = vae.first_stage_model.upscale_factor
        self.device = comfy.model_management.get_torch_device()
        self.few, self.drawn = [], {}

    def small(self, picture):
        """A picture as the models get it. They always make it four times as large. From a large one they would draw more than anybody asked for, and a
        smaller one gives them more to do: lines come out cleaner, and faults of the source go away."""
        high, wide = picture.shape[:2]
        much = max(self.size[0] / self.times / high, self.size[1] / self.times / wide, min(1, math.sqrt(MOST / (high * wide))))
        return fit(picture, (math.ceil(high * much - 0.01), math.ceil(wide * much - 0.01)), self.device).cpu()

    def begin(self, pictures):
        self.few, self.drawn = pictures, {}
        self.large(0)

    def large(self, number):
        """What the large model makes of one of its pictures, in numbers for the small one. It draws some of them together."""
        if number not in self.drawn:
            first, end = max(0, number - BEFORE), min(number + TOGETHER, len(self.few))
            made = self.draw(list(range(first, end)))
            self.drawn = {k: v for k, v in self.drawn.items() if k == number - 1} | {k: made[:, :, k - first : k - first + 1] for k in range(number, end)}
        return self.drawn[number]

    def draw(self, numbers):
        few = torch.stack([self.few[n] for n in numbers])
        net = self.model.model.diffusion_model
        yes = [[net.positive_conditioning.unsqueeze(0).clone(), {"lq_images": few}]]
        latent = torch.zeros([1, self.model.model.latent_format.latent_channels, len(few), *relay_latent_size(*few.shape[1:3], net.latent_stride)])
        # Each picture has its own noise, so that it is the same when it is drawn a second time, for those after it.
        noise = torch.cat([comfy.sample.prepare_noise(latent[:, :, :1], self.seed + n) for n in numbers], 2)
        with silence():
            return comfy.sample.sample(self.model, noise, 1, 1.0, "euler", "simple", yes, yes, latent, disable_pbar=True, seed=self.seed)

    def between(self, number, pictures):
        """All pictures from one that the large model drew to the next one, with both of them."""
        ends = torch.cat([self.large(n) for n in range(number, min(number + 2, len(self.few)))], 2)
        with silence():
            out = self.vae.decode(ends, vae_options={"lq_images": torch.stack([self.small(p) for p in pictures])})
        return [
            (colours(fit(one, self.size, self.device), fit(source, source.shape[:2], self.device)) * 255).round_().byte().cpu().numpy()
            for one, source in zip(out.reshape(-1, *out.shape[-3:]), pictures, strict=True)
        ]


def fit(picture, size, device):
    """A picture in numbers from 0 to 1, in the size that it shall have."""
    picture = (torch.from_numpy(picture).to(device).float() / 255) if isinstance(picture, np.ndarray) else picture.to(device).float()
    if picture.shape[:2] == size:
        return picture
    return torch.nn.functional.interpolate(picture.movedim(-1, 0)[None], size, mode="bicubic", antialias=True)[0].clamp_(0, 1).movedim(0, -1)


def colours(picture, source):
    """RelayVSR makes everything a little brighter. Each area of 16 x 16 dots gets the average colour back that it had, and keeps its new details."""
    picture, source = (p.movedim(-1, 0)[None] for p in (picture, source))
    few = [max(1, n // 16) for n in source.shape[-2:]]
    off = torch.nn.functional.interpolate(source, few, mode="area") - torch.nn.functional.interpolate(picture, few, mode="area")
    return (picture + torch.nn.functional.interpolate(off, picture.shape[-2:], mode="bilinear"))[0].clamp_(0, 1).movedim(0, -1)


@contextlib.contextmanager
def silence():
    """The models tell how far they are with a part of the work. That would look like the whole."""
    hook, comfy.utils.PROGRESS_BAR_HOOK = comfy.utils.PROGRESS_BAR_HOOK, None
    try:
        yield
    finally:
        comfy.utils.PROGRESS_BAR_HOOK = hook


def redraw(source, to, width, height, relay):
    """Reads the video twice. First come the pictures for the large model, then all of them. The result has the same times and the same sound."""
    few, count = [], 0
    with av.open(str(source)) as given:
        given.streams.video[0].codec_context.thread_type = "AUTO"
        last = None
        for last in given.decode(video=0):
            if count % APART == 0:
                few.append(relay.small(upright(last)))
            count += 1
        if not count:
            raise ValueError("There are no pictures in this video.")
        if (count - 1) % APART:
            few.append(relay.small(upright(last)))
    parts = max(1, len(few) - 1)
    bar = comfy.utils.ProgressBar(parts + 1)
    relay.begin(few)
    bar.update_absolute(1)

    with av.open(str(source)) as given, av.open(str(to), "w", options={"movflags": "+faststart"}) as made:
        seen, heard = given.streams.video[0], next(iter(given.streams.audio), None)
        seen.codec_context.thread_type = "AUTO"
        out = made.add_stream("libx264", rate=seen.average_rate or Fraction(24), options={"crf": "17"})
        coder = out.codec_context
        coder.width, coder.height, coder.pix_fmt = width, height, "yuv420p"
        # The clock of the source, so that a phone's video with uneven times stays together with its sound.
        out.time_base = coder.time_base = seen.time_base
        paint(coder)
        sound = made.add_stream_from_template(heard) if heard else None
        window, times, part = [], [], 0

        def draw():
            nonlocal part
            comfy.model_management.throw_exception_if_processing_interrupted()
            # The first one of each part was the last one of the part before.
            pictures = relay.between(part, window)[part > 0 :]
            for picture, time in zip(pictures, times, strict=True):
                frame = av.VideoFrame.from_ndarray(picture, format="rgb24").reformat(
                    format="yuv420p", dst_colorspace=Colorspace.ITU709, src_color_range=ColorRange.JPEG, dst_color_range=ColorRange.MPEG,
                )
                paint(frame)
                frame.pts, frame.time_base = time, seen.time_base
                made.mux(out.encode(frame))
            part += 1
            bar.update_absolute(part + 1, preview=("JPEG", Image.fromarray(pictures[-1]), 512))
            window[:] = window[-1:]
            times.clear()

        for packet in given.demux([s for s in (seen, heard) if s]):
            if packet.stream is heard:
                if packet.dts is not None:
                    packet.stream = sound
                    made.mux(packet)
                continue
            for frame in packet.decode():
                window.append(upright(frame))
                times.append(frame.pts)
                if len(window) == APART + 1:
                    draw()
        if times:
            draw()
        made.mux(out.encode(None))


def upright(frame):
    """A picture as bytes in RGB. Phones store a video as the camera lies, and write beside it how to turn it."""
    # Without a mark, small videos have the colours of television before HD. 6 is another number for the same.
    space = {6: Colorspace.ITU601, 2: Colorspace.ITU709 if min(frame.width, frame.height) >= 720 else Colorspace.ITU601}.get(frame.colorspace, frame.colorspace)
    picture = frame.to_ndarray(format="rgb24", src_colorspace=space, dst_color_range=ColorRange.JPEG)
    return np.ascontiguousarray(np.rot90(picture, round(frame.rotation / 90) % 4))


def paint(what):
    """Says which colours these are: the usual ones of HD video."""
    what.color_primaries, what.color_trc, what.colorspace, what.color_range = ColorPrimaries.BT709, ColorTrc.IEC61966_2_1, 1, ColorRange.MPEG

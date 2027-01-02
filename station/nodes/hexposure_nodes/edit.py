"""Changes a part of somebody's video, and gives everything else back as it was filmed."""

import itertools
import math
from fractions import Fraction
from pathlib import Path

import av
import comfy.model_management
import comfy.utils
import folder_paths
import numpy as np
import torch
from av.video.reformatter import ColorRange, Colorspace
from PIL import Image

from .enlarge import fit
from .film import paint, piece, upright

WHOLE = 0.6  # When more than this part of the pictures is new, all of it is: another style, or another place.


class Clip:
    """Takes some pictures out of a video, in the size that a model can work with."""

    @classmethod
    def INPUT_TYPES(cls):
        return {"required": {
            "video": ("STRING", {"tooltip": "A file in the input folder."}), "start": ("FLOAT", {"min": 0, "max": 100_000, "step": 0.001}),
            "every": ("INT", {"min": 1, "max": 32, "tooltip": "2 takes every second picture."}), "length": ("INT", {"min": 1, "max": 1000}),
            "width": ("INT", {"min": 16, "max": 4096}), "height": ("INT", {"min": 16, "max": 4096}),
        }}

    RETURN_TYPES = ("IMAGE",)
    FUNCTION = "run"
    CATEGORY = "hexposure"

    def run(self, video, start, every, length, width, height):
        device, pictures = comfy.model_management.get_torch_device(), []
        with av.open(folder_paths.get_annotated_filepath(video)) as given:
            for i, (frame, _) in enumerate(piece(given, start)):
                if i % every == 0:
                    pictures.append(fit(upright(frame), (height, width), device).cpu())
                if len(pictures) == length:
                    break
        if not pictures:
            raise ValueError("There are no pictures in this part of the video.")
        # The models need a certain number of pictures. Somebody's video may end a moment before.
        return (torch.stack(pictures + pictures[-1:] * (length - len(pictures))),)


class Join:
    """Puts two pieces of a video together that share some pictures. In those, the first one fades into the second."""

    @classmethod
    def INPUT_TYPES(cls):
        return {"required": {"one": ("IMAGE",), "two": ("IMAGE",), "over": ("INT", {"min": 1, "max": 100, "tooltip": "So many pictures at the end of the first are also at the beginning of the second."})}}

    RETURN_TYPES = ("IMAGE",)
    FUNCTION = "run"
    CATEGORY = "hexposure"

    def run(self, one, two, over):
        two = two.to(one)
        much = (torch.arange(1, over + 1).to(one) / (over + 1))[:, None, None, None]
        return (torch.cat([one[:-over], one[-over:] * (1 - much) + two[:over] * much, two[over:]]),)


class PutBack:
    """Puts what a model changed into the video as it was filmed: with all its pictures, its size and its sound.

    A model that edits videos draws every picture anew, smaller and a little different everywhere. But only what somebody asked for should change. So this
    node looks for the places where the new pictures really differ, and takes only those.
    """

    @classmethod
    def INPUT_TYPES(cls):
        return {"required": {
            "before": ("IMAGE", {"tooltip": "The pictures that the model got."}), "after": ("IMAGE", {"tooltip": "What it made of them, perhaps with more pictures between them."}),
            "video": ("STRING",), "start": ("FLOAT", {"min": 0, "max": 100_000, "step": 0.001}), "every": ("INT", {"min": 1, "max": 32}),
            "count": ("INT", {"min": 1, "max": 100_000, "tooltip": "How many pictures of the video the result has. A single one becomes a PNG."}), "filename_prefix": ("STRING",),
        }}

    RETURN_TYPES = ()
    OUTPUT_NODE = True
    FUNCTION = "run"
    CATEGORY = "hexposure"

    def run(self, before, after, video, start, every, count, filename_prefix):
        folder, name, number, _, _ = folder_paths.get_save_image_path(filename_prefix, folder_paths.get_output_directory(), after.shape[2], after.shape[1])
        to = Path(folder) / f"{name}_{number:05}_.{'png' if count == 1 else 'mp4'}"
        try:
            put_back(folder_paths.get_annotated_filepath(video), to, before, after, start, every, count)
        except BaseException:
            to.unlink(missing_ok=True)
            raise
        return {"ui": {"images": [{"filename": to.name, "subfolder": "", "type": "output"}]}}


def wide(x, size, how):
    """Each dot gets the largest, the smallest or the average value around it."""
    x, side = x[:, None], size // 2
    if how == "average":
        return torch.nn.functional.avg_pool2d(x, size, 1, side, count_include_pad=False)[:, 0]
    return (torch.nn.functional.max_pool2d(x, size, 1, side) if how == "most" else -torch.nn.functional.max_pool2d(-x, size, 1, side))[:, 0]


def soft(x, size):
    """A blur with round edges."""
    for _ in range(3):
        x = wide(x, size, "average")
    return x


def changes(before, after, device):
    """Where something new is, from 0 to 1 for each dot, and how large a part of the video that is."""
    parts, unit = [], max(1, round(math.sqrt(before.shape[1] * before.shape[2]) / 210))  # 3 dots for 848 x 480
    for a, b in zip(before.split(8), after.split(8)):
        a, b = a.to(device).float(), b.to(device).float()
        off = b - a
        # A model moves the colours of everything a little. More than a little is what somebody asked for, such as an evening.
        off = off - off.flatten(1, 2).median(1).values[:, None, None].clamp(-0.03, 0.03)
        # A model never repeats fine texture exactly. Where the picture has a lot of it, more must be different to count.
        rough = wide((a - soft(a.mean(-1), 2 * unit + 1)[..., None]).abs().amax(-1), 4 * unit + 1, "average")
        much = wide(off.abs().amax(-1), 2 * unit - 1, "average")
        # Single dots are noise. What stays grows back to its size, and into what is next to it and differs less, such as its shadow.
        found = wide(wide((much > 0.055 + 0.6 * rough).float(), 2 * unit - 1, "least"), 2 * unit + 1, "most")
        weak = (much > 0.03 + 0.4 * rough).float()
        for _ in range(16):
            found = torch.maximum(found, wide(found, 2 * unit + 1, "most") * weak)
        found = wide(found, 2 * unit + 1, "most")
        parts.append(found.cpu())
    found = torch.cat(parts)
    # A change that is there for a single moment flickers. What was found just before or after counts as well.
    near = torch.nn.functional.max_pool1d(found.flatten(1).T[:, None], 5, 1, 2)[:, 0].T.reshape(found.shape)
    share = near.mean().item()
    if share > WHOLE:
        return None, share
    return torch.cat([soft(wide(p.to(device), 6 * unit + 1, "most"), 4 * unit + 1).cpu() for p in near.split(8)]), share


def match(new, old, mask):
    """The new part gets the light and the colours that the picture around it has."""
    keep, size = (1 - mask)[None, None], [max(2, n // 24) for n in mask.shape]
    weight = torch.nn.functional.interpolate(keep, size, mode="area")
    off = torch.nn.functional.interpolate((old - new).movedim(-1, 0)[None] * keep, size, mode="area")
    for _ in range(4):
        weight, off = (torch.nn.functional.avg_pool2d(x, 3, 1, 1) for x in (weight, off))
    return new + torch.nn.functional.interpolate(off / (weight + 0.02), mask.shape, mode="bilinear")[0].movedim(0, -1)


def merged(given, before, after, start, every, count):
    """The pictures of the video with what is new in them, one after the other."""
    device = comfy.model_management.get_torch_device()
    small, apart = tuple(after.shape[1:3]), every if len(after) > len(before) else 1
    mask, share = changes(before, after[::apart], device)
    print(f"Graven: {share:.0%} of the video is new" + (", so all of it is taken" if mask is None else ""))
    for i, (frame, _) in enumerate(piece(given, start)):
        at = i if apart > 1 or every == 1 else i // every
        if i >= count or at >= len(after) or i // every >= len(before):
            break
        comfy.model_management.throw_exception_if_processing_interrupted()
        old = fit(upright(frame), upright(frame).shape[:2], device)
        size = tuple(n // 2 * 2 for n in old.shape[:2])
        old, new = old[: size[0], : size[1]], after[at].to(device).float()
        if mask is None:
            picture = fit(new, size, device)
        else:
            one, two, part = mask[i // every].to(device), mask[min(i // every + 1, len(mask) - 1)].to(device), i % every / every
            # Between two pictures of the model the place moves from one to the other, so both count.
            here = torch.maximum(one * min(1, 2 - 2 * part), two * min(1, 2 * part))
            new = match(new, fit(old, small, device), here)
            large = torch.nn.functional.interpolate(here[None, None], size, mode="bilinear")[0, 0, ..., None]
            picture = old * (1 - large) + fit(new, size, device) * large
        yield frame, np.ascontiguousarray((picture.clamp(0, 1) * 255).round_().byte().cpu().numpy())


def put_back(source, to, before, after, start, every, count):
    bar = comfy.utils.ProgressBar(count)
    with av.open(str(source)) as given, av.open(str(source)) as again:
        pictures = merged(given, before, after, start, every, count)
        ready = next(pictures, None)
        if ready is None:
            raise ValueError("There are no pictures in this part of the video.")
        if count == 1:
            return Image.fromarray(ready[1]).save(to, compress_level=4)
        seen, heard = given.streams.video[0], next(iter(again.streams.audio), None)
        with av.open(str(to), "w", options={"movflags": "+faststart"}) as made:
            out = made.add_stream("libx264", rate=seen.average_rate or Fraction(24), options={"crf": "17"})
            coder = out.codec_context
            coder.height, coder.width, coder.pix_fmt = *ready[1].shape[:2], "yuv420p"
            out.time_base = coder.time_base = seen.time_base
            paint(coder)
            sound, first = made.add_stream_from_template(heard) if heard else None, ready[0].pts
            for i, (frame, picture) in enumerate(itertools.chain([ready], pictures)):
                result = av.VideoFrame.from_ndarray(picture, format="rgb24").reformat(
                    format="yuv420p", dst_colorspace=Colorspace.ITU709, src_color_range=ColorRange.JPEG, dst_color_range=ColorRange.MPEG,
                )
                paint(result)
                result.pts, result.time_base, last = frame.pts - first, seen.time_base, frame.pts
                made.mux(out.encode(result))
                bar.update_absolute(i + 1, preview=("JPEG", Image.fromarray(picture), 512) if i % 8 == 0 else None)
            made.mux(out.encode(None))
            if sound:
                begin, end = (float(t * seen.time_base) for t in (first, last))
                for packet in again.demux(heard):
                    if packet.dts is None or not begin - 0.02 <= float(packet.pts * heard.time_base) <= end:
                        continue
                    shift = round(begin / heard.time_base)
                    packet.pts, packet.dts, packet.stream = packet.pts - shift, packet.dts - shift, sound
                    made.mux(packet)

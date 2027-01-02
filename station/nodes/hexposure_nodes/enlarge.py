"""Draws a finished video again in a larger size, a few pictures at a time."""

import logging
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
from comfy_extras.nodes_seedvr import SeedVR2Conditioning, SeedVR2PostProcessing, SeedVR2Preprocess
from PIL import Image

SHARED = 4  # So many pictures belong to two pieces. They go over from one to the other, so that no cut shows.


class Enlarge:
    """SeedVR2 for videos of any length.

    ComfyUI's own nodes hold all pictures of the video in memory, in four versions. Ten seconds in 4K would need 90 GB. This one reads, draws and
    writes one piece after the other, so the memory that it needs depends on the size only.
    """

    @classmethod
    def INPUT_TYPES(cls):
        return {"required": {
            "model": ("MODEL",), "vae": ("VAE",), "video": ("STRING", {"tooltip": "A file in the input folder."}), "width": ("INT", {"min": 16, "max": 8192}),
            "height": ("INT", {"min": 16, "max": 8192}), "seed": ("INT", {"min": 0, "max": 2**63 - 1}), "filename_prefix": ("STRING",),
            "together": ("INT", {"default": 21, "min": 5, "max": 401, "step": 4, "tooltip": "Pictures in one piece. It takes fewer when the card's memory is too small."}),
        }}

    RETURN_TYPES = ()
    OUTPUT_NODE = True
    FUNCTION = "run"
    CATEGORY = "hexposure"

    def run(self, model, vae, video, width, height, seed, filename_prefix, together):
        folder, name, number, _, _ = folder_paths.get_save_image_path(filename_prefix, folder_paths.get_output_directory(), width, height)
        to = Path(folder) / f"{name}_{number:05}_.mp4"

        def draw(pictures):
            return larger(model, vae, pictures, width, height, seed)

        try:
            while True:
                try:
                    redraw(folder_paths.get_annotated_filepath(video), to, width, height, together, draw)
                    break
                except Exception as e:
                    comfy.model_management.raise_non_oom(e)
                    if together <= 5:
                        raise
                # Outside of the handler, because the error itself still holds the memory.
                together = (together // 2 - 1) // 4 * 4 + 1 if together > 9 else 5
                logging.info(f"Hexposure: the card's memory is too small, now {together} pictures at a time")
                comfy.model_management.soft_empty_cache()
        except BaseException:
            to.unlink(missing_ok=True)
            raise
        return {"ui": {"images": [{"filename": to.name, "subfolder": "", "type": "output"}]}}


def larger(model, vae, pictures, width, height, seed):
    """One piece, as bytes in and out. The steps and their settings are those of ComfyUI's own workflow for SeedVR2."""
    device = comfy.model_management.get_torch_device()
    want = torch.empty((len(pictures), height, width, 3))
    for to, picture in zip(want, pictures):
        small = torch.from_numpy(picture).to(device).movedim(-1, 0)[None].float() / 255
        to.copy_(torch.nn.functional.interpolate(small, (height, width), mode="bicubic", antialias=True)[0].clamp(0, 1).movedim(0, -1))
    latent = vae.encode(SeedVR2Preprocess.execute(want).result[0])
    yes, no = SeedVR2Conditioning.execute(model, {"samples": latent}).result
    noise = comfy.sample.prepare_noise(latent, seed)
    drawn = comfy.sample.sample(model, noise, 1, 1.0, "euler", "simple", yes, no, latent, disable_pbar=True, seed=seed)
    out = SeedVR2PostProcessing.execute(vae.decode(drawn), want, "lab").result[0]
    out = out.reshape(-1, *out.shape[-3:])[: len(pictures)]
    return [(one * 255).round_().clamp_(0, 255).byte().cpu().numpy() for one in out]


def redraw(source, to, width, height, together, draw):
    """Reads the video, gives `draw` its pictures in pieces, and writes what comes back, with the same times and the same sound."""
    with av.open(str(source)) as given, av.open(str(to), "w", options={"movflags": "+faststart"}) as made:
        seen, heard = given.streams.video[0], next(iter(given.streams.audio), None)
        seen.codec_context.thread_type = "AUTO"
        rate = seen.average_rate or Fraction(24)
        out = made.add_stream("libx264", rate=rate, options={"crf": "17"})
        coder = out.codec_context
        coder.width, coder.height, coder.pix_fmt = width, height, "yuv420p"
        # The clock of the source, so that a phone's video with uneven times stays together with its sound.
        out.time_base = coder.time_base = seen.time_base
        paint(coder)
        sound = made.add_stream_from_template(heard) if heard else None

        pieces = max(1, -(-(seen.frames - SHARED) // (together - SHARED))) if seen.frames else 0
        bar = comfy.utils.ProgressBar(max(1, pieces))
        window, fresh, times, held, done = [], 0, [], [], 0

        def write(picture, time):
            frame = av.VideoFrame.from_ndarray(picture, format="rgb24").reformat(
                format="yuv420p", dst_colorspace=Colorspace.ITU709, src_color_range=ColorRange.JPEG, dst_color_range=ColorRange.MPEG,
            )
            paint(frame)
            frame.pts, frame.time_base = time, seen.time_base
            made.mux(out.encode(frame))

        def piece(last):
            nonlocal fresh, held, done
            comfy.model_management.throw_exception_if_processing_interrupted()
            pictures = draw(window)
            first = len(window) - fresh - len(held)  # Before this one, all is written already.
            for i, before in enumerate(held):
                much = (i + 1) / (len(held) + 1)
                pictures[first + i] = np.round(before * (1 - much) + pictures[first + i] * much).astype(np.uint8)
            ready = pictures[first:]
            held = [] if last else ready[-SHARED:]
            for picture in ready[: len(ready) - len(held)]:
                write(picture, times.pop(0))
            fresh, done = 0, done + 1
            show = Image.fromarray(pictures[-1])
            bar.update_absolute(min(done, bar.total) if last else min(done, max(1, bar.total - 1)), preview=("JPEG", show, 512))

        for packet in given.demux([s for s in (seen, heard) if s]):
            if packet.stream is heard:
                if packet.dts is not None:
                    packet.stream = sound
                    made.mux(packet)
                continue
            for frame in packet.decode():
                # One piece is drawn only when the next picture is there, because the last piece is another one.
                if fresh and fresh == (together if not done else together - SHARED):
                    piece(False)
                window = (window + [upright(frame)])[-together:]
                times.append(frame.pts)
                fresh += 1
        if not times:
            raise ValueError("There are no pictures in this video.")
        piece(True)
        made.mux(out.encode(None))


def upright(frame):
    """A picture as bytes in RGB. Phones store a video as the camera lies, and write beside it how to turn it."""
    tall = frame.height if frame.width > frame.height else frame.width
    # Without a mark, small videos have the colours of television before HD. 6 is another number for the same.
    space = {6: Colorspace.ITU601, 2: Colorspace.ITU709 if tall >= 720 else Colorspace.ITU601}.get(frame.colorspace, frame.colorspace)
    picture = frame.to_ndarray(format="rgb24", src_colorspace=space, dst_color_range=ColorRange.JPEG)
    return np.ascontiguousarray(np.rot90(picture, round(frame.rotation / 90) % 4))


def paint(what):
    """Says which colours these are: the usual ones of HD video."""
    what.color_primaries, what.color_trc, what.colorspace, what.color_range = ColorPrimaries.BT709, ColorTrc.IEC61966_2_1, 1, ColorRange.MPEG

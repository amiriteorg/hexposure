"""Reading and writing videos as people have them. Only PyAV and NumPy, because the station uses it too."""

from fractions import Fraction

import numpy as np
from av.video.reformatter import ColorPrimaries, ColorRange, Colorspace, ColorTrc


def piece(given, start):
    """The pictures of an open video from a moment on, each with its time in seconds after the first picture."""
    seen = given.streams.video[0]
    seen.codec_context.thread_type = "AUTO"
    first = None
    for frame in given.decode(seen):
        if frame.pts is None:
            continue
        first = frame.pts if first is None else first
        at = float((frame.pts - first) * Fraction(seen.time_base))
        if at >= start - 0.002:
            yield frame, at


def upright(frame):
    """A picture as bytes in RGB. Phones store a video as the camera lies, and write beside it how to turn it."""
    # Without a mark, small videos have the colours of television before HD. 6 is another number for the same.
    space = {6: Colorspace.ITU601, 2: Colorspace.ITU709 if min(frame.width, frame.height) >= 720 else Colorspace.ITU601}.get(frame.colorspace, frame.colorspace)
    picture = frame.to_ndarray(format="rgb24", src_colorspace=space, dst_color_range=ColorRange.JPEG)
    return np.ascontiguousarray(np.rot90(picture, round(frame.rotation / 90) % 4))


def paint(what):
    """Says which colours these are: the usual ones of HD video."""
    what.color_primaries, what.color_trc, what.colorspace, what.color_range = ColorPrimaries.BT709, ColorTrc.IEC61966_2_1, 1, ColorRange.MPEG

#!/usr/bin/env python3
"""Makes a 4-bit copy of a large model for ComfyUI, in ComfyUI's own format asym_w4a8_int8, while the model is being downloaded.

    tools/w4a8.py REPO REVISION PATH OUT.safetensors [--layers REGEX]

The original never lies on the disk: a Wan half has up to 57 GB. Comfy Kitchen, the library that ComfyUI draws with, does the
compressing. At the end the sum of everything that arrived has to be the one that Hugging Face lists.
Needs PyTorch and comfy-kitchen, so run it with the Python of a ComfyUI.
"""

import argparse
import hashlib
import json
import re
import struct
import sys
import time
import urllib.request
from collections import deque
from concurrent.futures import ThreadPoolExecutor

import torch
from comfy_kitchen.tensor.w4a8_int8 import dequantize_w4a8_int8_weight, quantize_w4a8_int8_weight

SITE, PIECE, LINES = "https://huggingface.co", 32 * 1024 * 1024, 10
KINDS = {"F32": torch.float32, "F16": torch.float16, "BF16": torch.bfloat16}
NAMES = {torch.int8: "I8", torch.uint8: "U8", torch.float32: "F32", torch.bfloat16: "BF16", torch.float8_e4m3fn: "F8_E4M3"}
QUANT = {"format": "asym_w4a8_int8", "group_size": 16, "convrot_groupsize": 256}
ROOM = 1024 * 1024  # for the table of contents, which is known only at the end


def ask(url, **headers):
    return urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "hexposure", **headers}), timeout=60)


def piece(url, first, last):
    for attempt in range(8):
        try:
            with ask(url, Range=f"bytes={first}-{last}") as reply:
                data = reply.read()
            if reply.status == 206 and len(data) == last - first + 1:
                return data
        except OSError:
            pass
        time.sleep(2**attempt / 2)
    raise SystemExit(f"no answer for byte {first}")


class Stream:
    """The file from its first to its last byte, several pieces at a time, with the sum of all."""

    def __init__(self, url, size):
        self.sum, self.rest, self.at, self.size = hashlib.sha256(), b"", 0, size
        self.pool, self.coming = ThreadPoolExecutor(LINES), deque()
        self.todo = ((url, i, min(size, i + PIECE) - 1) for i in range(0, size, PIECE))
        for _ in range(LINES):
            self.more()

    def more(self):
        if one := next(self.todo, None):
            self.coming.append(self.pool.submit(piece, *one))

    def read(self, n):
        parts = []
        while n:
            if not self.rest:
                data = self.coming.popleft().result()
                self.more()
                self.sum.update(data)
                self.rest = memoryview(data)
            parts.append(self.rest[:n])
            self.rest, n, self.at = self.rest[n:], n - len(parts[-1]), self.at + len(parts[-1])
        return bytearray().join(parts)


def main():
    args = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ("repo", "revision", "path", "out"):
        args.add_argument(name)
    args.add_argument("--layers", default=r"blocks\.\d+\.(self_attn|cross_attn|ffn)\.\w+\.weight", help="the weights to compress; only tables are")
    args = args.parse_args()

    with ask(f"{SITE}/api/models/{args.repo}/tree/{args.revision}?recursive=true") as reply:
        file = next(f for f in json.load(reply) if f["path"] == args.path)
    stream = Stream(f"{SITE}/{args.repo}/resolve/{args.revision}/{args.path}", file["size"])
    contents = json.loads(stream.read(struct.unpack("<Q", stream.read(8))[0]))
    contents.pop("__metadata__", None)
    order = sorted(contents, key=lambda name: contents[name]["data_offsets"][0])
    listed, end, errors, began, last = {}, 0, {}, time.time(), 0
    start = stream.at

    with open(args.out, "wb") as out:
        out.seek(8 + ROOM)

        def put(name, tensor):
            nonlocal end
            data = tensor.contiguous().view(torch.uint8).numpy().tobytes() if tensor.dim() else tensor.numpy().tobytes()
            out.write(data)
            listed[name] = {"dtype": NAMES[tensor.dtype], "shape": list(tensor.shape), "data_offsets": [end, end + len(data)]}
            end += len(data)

        for name in order:
            about = contents[name]
            first, after = about["data_offsets"]
            assert start + first == stream.at, "a gap in the file"
            tensor = torch.frombuffer(stream.read(after - first), dtype=KINDS[about["dtype"]]).reshape(about["shape"])
            if tensor.dim() == 2 and re.fullmatch(args.layers, name):
                whole = tensor.float()
                codes, groups, rows, correction, book = quantize_w4a8_int8_weight(whole)
                assert correction is None
                back = dequantize_w4a8_int8_weight(codes, groups, rows, book, output_dtype=torch.float32)
                errors[name] = float((whole - back).norm() / whole.norm())
                put(name, codes)
                put(name + "_s_rel", groups)
                put(name + "_s_channel", rows)
                if book is not None:
                    put(name + "_codebook", book)
                put(name.removesuffix("weight") + "comfy_quant", torch.tensor(list(json.dumps(QUANT).encode()), dtype=torch.uint8))
            else:
                put(name, tensor.to(torch.bfloat16))
            if time.time() - last > 30:
                last = time.time()
                print(f"{stream.at / 1e9:.1f} of {stream.size / 1e9:.1f} GB, {stream.at / 1e6 / (last - began):.0f} MB/s, {len(errors)} compressed", flush=True)
        if stream.at != stream.size or stream.sum.hexdigest() != file["lfs"]["oid"]:
            sys.exit("What arrived is not the file that Hugging Face lists.")
        listed["__metadata__"] = {
            "made_from": f"{SITE}/{args.repo}/blob/{args.revision}/{args.path}", "made_from_sha256": file["lfs"]["oid"],
            "made_with": "https://github.com/amiriteorg/hexposure/blob/main/tools/w4a8.py",
        }
        table = json.dumps(listed, separators=(",", ":")).encode()
        assert len(table) <= ROOM, len(table)
        out.seek(0)
        out.write(struct.pack("<Q", ROOM) + table.ljust(ROOM))

    digest = hashlib.sha256()
    with open(args.out, "rb") as made:
        while data := made.read(PIECE):
            digest.update(data)
    worst = max(errors, key=errors.get)
    print(json.dumps({
        "file": args.out, "size": 8 + ROOM + end, "sha256": digest.hexdigest(), "compressed": len(errors), "others": len(contents) - len(errors),
        "error": round(sum(errors.values()) / len(errors), 4), "worst": [worst, round(errors[worst], 4)], "seconds": round(time.time() - began),
    }), flush=True)


if __name__ == "__main__":
    main()

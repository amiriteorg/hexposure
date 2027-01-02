"""Speaks like ComfyUI, but only makes a small test picture. The prompt says what should go wrong."""

import argparse
import asyncio
import io
import json
import os
from pathlib import Path

import av
from aiohttp import web
from PIL import Image

ask = argparse.ArgumentParser()
ask.add_argument("--port", type=int)
ask.add_argument("--base-directory", type=Path)
settings, _ = ask.parse_known_args()
lines, running, hiccups = {}, {}, []


async def line(request):
    socket = web.WebSocketResponse()
    await socket.prepare(request)
    lines[request.query["clientId"]] = socket
    async for _ in socket:
        pass
    return socket


async def prompt(request):
    body = await request.json()
    running[body["prompt_id"]] = asyncio.create_task(draw(lines[body["client_id"]], body["prompt_id"], body["prompt"]))
    return web.json_response({"prompt_id": body["prompt_id"], "node_errors": {}})


async def draw(socket, number, nodes):
    async def say(kind, **data):
        await socket.send_json({"type": kind, "data": {"prompt_id": number, **data}})

    image = Image.new("RGB", (64, 48), (200, 120, 40))
    text = next((n["inputs"]["text"] for n in nodes.values() if "text" in n["inputs"]), "")
    writer = next((n["inputs"] for n in nodes.values() if n["class_type"] == "TextGenerateV2"), None)
    if writer:
        wish = next(line[6:] for line in writer["prompt"].split("\n") if line.startswith("WISH: "))
        if "broken" in wish:
            return await say("execution_error", node_type="TextGenerateV2", exception_type="ValueError", exception_message="no")
        await say("executed", node="1", output={"text": [f"Here is the prompt: A photo of {wish}, seen by {len([k for k in writer if k.startswith('images')])} eyes, try {writer['sampling_mode.seed']}."]})
        return await say("execution_success")
    order = ["Loader", "Encode", "KSampler", "Decode", "Save", "Enlarge"]
    try:
        for mark in order:
            for name, node in nodes.items():
                if mark not in node["class_type"]:
                    continue
                await say("executing", node=name)
                if mark in ("KSampler", "Enlarge"):
                    if text == "die":
                        os._exit(3)
                    if text in ("full", "break"):
                        kind, said = ("torch.OutOfMemoryError", "CUDA out of memory") if text == "full" else ("ValueError", "no")
                        return await say("execution_error", node_type=node["class_type"], exception_type=kind, exception_message=said)
                    if text == "hiccup" and len(hiccups) < 2 or text == "hiccups":
                        hiccups.append(number)
                        return await say("execution_error", node_type=node["class_type"], exception_type="torch.AcceleratorError", exception_message="CUDA error: device not ready")
                    for step in range(1, 5):
                        await asyncio.sleep(0.25 if text != "slow" else 5)
                        await say("progress", node=name, value=step, max=4)
                        jpeg = io.BytesIO()
                        image.save(jpeg, "JPEG")
                        await socket.send_bytes(b"\0\0\0\1\0\0\0\1" + jpeg.getvalue())
                if mark in ("Save", "Enlarge"):
                    video = node["class_type"] != "SaveImage"
                    if mark == "Enlarge" and not (settings.base_directory / "input" / node["inputs"]["video"]).is_file():
                        return await say("execution_error", node_type=node["class_type"], exception_type="FileNotFoundError", exception_message=node["inputs"]["video"])
                    file = settings.base_directory / "output" / f"{node['inputs']['filename_prefix']}_00001_.{'mp4' if video else 'png'}"
                    if video:
                        with av.open(str(file), "w") as out:
                            stream = out.add_stream("h264", rate=8)
                            stream.width, stream.height, stream.pix_fmt = 64, 48, "yuv420p"
                            for _ in range(5):
                                out.mux(stream.encode(av.VideoFrame.from_image(image)))
                            out.mux(stream.encode())
                    else:
                        image.save(file)
                    await say("executed", node=name, output={"images": [{"filename": file.name, "subfolder": "", "type": "output"}]})
                await asyncio.sleep(0.25)
        await say("execution_success")
    except asyncio.CancelledError:
        await say("execution_interrupted")


async def cancel(request):
    running[request.match_info["id"]].cancel()
    return web.json_response({})


app = web.Application()
app.add_routes([
    web.get("/ws", line), web.post("/api/prompt", prompt), web.post("/api/jobs/{id}/cancel", cancel), web.get("/api/system_stats", lambda r: asyncio.sleep(0, web.Response(text=json.dumps({})))),
])
web.run_app(app, host="127.0.0.1", port=settings.port, print=None)

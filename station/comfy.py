"""ComfyUI, which does the drawing. It runs only while there is work, because it keeps the models in memory."""

import asyncio
import collections
import json
import os
import shutil
import subprocess
import sys
import time
import uuid
from pathlib import Path

import aiohttp
import psutil

from shelf import Trouble

NODES = "hexposure_nodes"  # our own, and the only ones that ComfyUI may load besides its own


class Stopped(Exception):
    """Somebody ended the drawing."""


QUIET = {"creationflags": subprocess.CREATE_NO_WINDOW} if sys.platform == "win32" else {}
FULL = ("outofmemory", "out of memory", "allocation on device")


class Comfy:
    def __init__(self, home, python, main, port, more=()):
        self.home, self.port, self.process = home, port, None
        self.log, self.mark = home / "comfy.log", home / "comfy.json"
        self.command = [
            str(python), str(main), "--listen", "127.0.0.1", "--port", str(port), "--base-directory", str(home), "--disable-all-custom-nodes",
            "--whitelist-custom-nodes", NODES, "--offline", "--disable-metadata", "--disable-auto-launch", "--vram-headroom", "1", "--preview-method", "latent2rgb", "--preview-size", "512", *more,
        ]
        for folder in ("input", "output", "temp"):
            (home / folder).mkdir(parents=True, exist_ok=True)

    @property
    def running(self):
        return self.process is not None and self.process.poll() is None

    def tidy(self):
        """Ends a ComfyUI that an earlier station left behind. Its number could belong to another program by now."""
        try:
            old = json.loads(self.mark.read_text())
            process = psutil.Process(old["number"])
            if process.create_time() == old["began"]:
                process.kill()
                process.wait(10)
        except (OSError, ValueError, KeyError, psutil.Error):
            pass

    async def ready(self):
        if self.running:
            return
        self.tidy()
        shutil.copytree(Path(__file__).resolve().parent / "nodes" / NODES, self.home / "custom_nodes" / NODES, dirs_exist_ok=True, ignore=shutil.ignore_patterns("__pycache__"))
        with open(self.log, "wb") as log:
            self.process = subprocess.Popen(
                self.command, stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT, cwd=self.home,
                env={**os.environ, "PYTHONUNBUFFERED": "1", "PYTHONIOENCODING": "utf-8", "HF_HUB_OFFLINE": "1", "DO_NOT_TRACK": "1"}, **QUIET,
            )
        self.mark.write_text(json.dumps({"number": self.process.pid, "began": psutil.Process(self.process.pid).create_time()}))
        end = time.monotonic() + 240
        async with aiohttp.ClientSession() as web:
            while time.monotonic() < end:
                if not self.running:
                    raise Trouble("ComfyUI did not start on the computer. The report in Settings says why.")
                try:
                    async with web.get(f"http://127.0.0.1:{self.port}/api/system_stats", timeout=aiohttp.ClientTimeout(total=5)) as reply:
                        if reply.status == 200:
                            return
                except (aiohttp.ClientError, asyncio.TimeoutError):
                    pass
                await asyncio.sleep(0.5)
        await self.stop()
        raise Trouble("ComfyUI takes too long to start on the computer.")

    async def stop(self):
        if self.running:
            self.process.terminate()
            try:
                await asyncio.get_running_loop().run_in_executor(None, self.process.wait, 15)
            except subprocess.TimeoutExpired:
                self.process.kill()
        self.process = None
        self.mark.unlink(missing_ok=True)

    async def draw(self, nodes, tell):
        """Runs one workflow. `tell(kind, data)` hears what goes on. Returns the files it made and the words it wrote."""
        number, files, words = str(uuid.uuid4()), [], []
        address = f"http://127.0.0.1:{self.port}"
        async with aiohttp.ClientSession() as web:
            async with web.ws_connect(f"{address}/ws?clientId=hexposure", max_msg_size=64 * 1024 * 1024) as line:
                async with web.post(f"{address}/api/prompt", json={"prompt": nodes, "client_id": "hexposure", "prompt_id": number}) as reply:
                    answer = await reply.json()
                    if reply.status != 200 or answer.get("node_errors"):
                        raise Trouble("ComfyUI doesn't accept this workflow: " + reason(answer))
                try:
                    while True:
                        try:
                            message = await asyncio.wait_for(line.receive(), 20)
                        except asyncio.TimeoutError:
                            if self.running:
                                continue
                            raise Trouble(self.why()) from None
                        if message.type == aiohttp.WSMsgType.BINARY:
                            if message.data[:4] == b"\0\0\0\1":
                                tell("preview", message.data[8:])
                            continue
                        if message.type != aiohttp.WSMsgType.TEXT:
                            await asyncio.sleep(1)
                            raise Trouble(self.why())
                        event = json.loads(message.data)
                        kind, data = event["type"], event.get("data") or {}
                        if data.get("prompt_id", number) != number:
                            continue
                        if kind == "executing" and data.get("node"):
                            tell("node", data["node"])
                        elif kind == "progress":
                            tell("step", (data.get("node"), data["value"], data["max"]))
                        elif kind == "executed":
                            for values in (data.get("output") or {}).values():
                                for value in values if isinstance(values, list) else []:
                                    if isinstance(value, dict) and value.get("type") == "output":
                                        files.append(self.home / "output" / value.get("subfolder", "") / value["filename"])
                                    elif isinstance(value, str):
                                        words.append(value)
                        elif kind == "execution_success":
                            return files, words
                        elif kind == "execution_interrupted":
                            raise Stopped
                        elif kind == "execution_error":
                            said = f"{data.get('exception_type')}: {data.get('exception_message')}"
                            if any(mark in said.lower() for mark in FULL):
                                raise Trouble("The graphics card ran out of memory. Choose a smaller size or fewer seconds.")
                            raise Trouble(f"ComfyUI stopped in {data.get('node_type')}: {said.strip()[:300]}")
                except asyncio.CancelledError:
                    await asyncio.shield(self.cancel(number))
                    raise

    async def cancel(self, number):
        try:
            async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=5)) as web:
                await web.post(f"http://127.0.0.1:{self.port}/api/jobs/{number}/cancel")
        except (aiohttp.ClientError, asyncio.TimeoutError):
            pass

    def why(self):
        code = self.process.poll() if self.process else None
        return f"ComfyUI ended unexpectedly{'' if code is None else f' ({code})'}. Most often the computer's memory was full. Close other programs, or choose a smaller size."

    def words(self, lines=300):
        try:
            with open(self.log, encoding="utf-8", errors="replace") as file:
                return "".join(collections.deque(file, lines))
        except OSError:
            return ""


def reason(answer):
    for node in (answer.get("node_errors") or {}).values():
        for error in node.get("errors", []):
            return f"{node.get('class_type')}, {error.get('message')}: {error.get('details')}"[:300]
    error = answer.get("error")
    return str(error.get("message") if isinstance(error, dict) else error)[:300]

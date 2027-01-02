"""Graven on a computer: lets the app on your phone use this computer's graphics card.

It listens only on this computer itself. `tailscale serve` brings your own phone to it, over an encrypted line, and says
who is asking. Nobody else can reach it.
"""

import argparse
import asyncio
import importlib.metadata
import json
import logging
import logging.handlers
import platform
import re
import secrets
import subprocess
import sys
from pathlib import Path

import psutil
from aiohttp import web

from comfy import QUIET, Comfy
from shelf import FOLDERS, SPARE_AT_WORK, Downloads, Shelf, Trouble, header, kept
from work import Work, fingerprint

VERSION = "0.3.4"
PORT = 4390
VIDEO = 4_000_000_000  # Bytes that somebody's own video may have.
HERE = Path(__file__).resolve().parent
log = logging.getLogger("hexposure")


class Station:
    def __init__(self, home, config):
        self.home, self.config = home, config
        self.catalogue = json.loads((HERE / "catalogue.json").read_text(encoding="utf-8"))
        self.news, self.card = asyncio.Event(), None
        self.shelf = Shelf(home, self.changed)
        # "trials" are models that are still being tried here. No app shows them.
        self.shelf.settle(self.catalogue["families"] + self.catalogue.get("tools", []) + self.catalogue.get("trials", []))
        self.downloads = Downloads(home, self.shelf, self.changed)
        self.comfy = Comfy(home, config["python"], config["comfy"], config.get("comfyPort", PORT + 1), config.get("more", []))
        self.work = Work(home, self.catalogue, self.shelf, self.comfy, self.changed, self.downloads.keys.get)
        self.downloads.busy = lambda: self.work.task is not None

    def changed(self):
        # Everybody who follows waits for this one; the next change gets a new one.
        self.news.set()
        self.news = asyncio.Event()

    def app(self):
        app = web.Application(middlewares=[self.guard], client_max_size=64 * 1024 * 1024)
        app.add_routes([
            web.get("/", self.page), web.get("/page.css", self.style), web.get("/v1/hello", self.hello), web.get("/v1/catalogue", self.models), web.get("/v1/library", self.library),
            web.delete("/v1/library", self.forget), web.get("/v1/follow", self.follow), web.post("/v1/jobs", self.add), web.post("/v1/words", self.write), web.put("/v1/pictures/{sha}", self.take),
            web.get("/v1/videos/{sha}", self.seen), web.put("/v1/videos/{sha}", self.watch),
            web.get("/v1/pictures/{sha}", self.have), web.post("/v1/jobs/{id}/stop", self.stop), web.get("/v1/preview", self.preview), web.get("/v1/made/{id}/{what}", self.result),
            web.post("/v1/made/{id}/got", self.got), web.post("/v1/downloads", self.fetch), web.post("/v1/downloads/{what}", self.change), web.post("/v1/rest", self.rest),
            web.get("/v1/log", self.words), web.post("/v1/update", self.update),
        ])
        app.on_startup.append(self.begin)
        app.on_cleanup.append(self.end)
        return app

    async def begin(self, app):
        self.comfy.tidy()
        self.card = card()
        self.tasks = [asyncio.create_task(self.work.work()), asyncio.create_task(self.downloads.work())]

    async def end(self, app):
        for task in self.tasks:
            task.cancel()
        await asyncio.gather(*self.tasks, return_exceptions=True)
        await self.comfy.stop()

    @web.middleware
    async def guard(self, request, handler):
        """Who may ask: the owner, as Tailscale says, and only from the app. A web page can't send the app's own header here."""
        host = request.host.rsplit(":", 1)[0].lower()
        try:
            if not (host in ("127.0.0.1", "localhost") or host.endswith(".ts.net")):
                return web.json_response({"error": "Wrong address."}, status=403)
            if request.headers.get("Tailscale-User-Login", "").lower() not in self.config["owners"]:
                return web.json_response({"error": "This computer doesn't know you. Sign in to Tailscale on the phone with the same account."}, status=403)
            if request.path.startswith("/v1/") and "X-Hexposure" not in request.headers:
                return web.json_response({"error": "Use the app for this."}, status=403)
            return await handler(request)
        except web.HTTPException:
            raise
        except Trouble as e:
            return web.json_response({"error": str(e)}, status=409)
        except (KeyError, TypeError, ValueError) as e:
            log.warning("%s %s: %r", request.method, request.path, e)
            return web.json_response({"error": "The computer didn't understand the app. Update Graven on both."}, status=400)

    async def page(self, request):
        """What the browser shows: one button, which tells the app on the phone about this computer."""
        text = (HERE / "page.html").read_text(encoding="utf-8").replace("{{at}}", f"https://{request.host}").replace("{{name}}", re.sub(r"[^\w .-]", "", self.config["name"]))
        return web.Response(text=text, content_type="text/html", headers={
            "Content-Security-Policy": "default-src 'none'; style-src 'self'; frame-ancestors 'none'; base-uri 'none'", "X-Content-Type-Options": "nosniff", "Referrer-Policy": "no-referrer",
        })

    async def style(self, request):
        return web.Response(text=(HERE / "page.css").read_text(encoding="utf-8"), content_type="text/css")

    async def hello(self, request):
        battery = psutil.sensors_battery() if hasattr(psutil, "sensors_battery") else None
        fresh = await asyncio.to_thread(card)
        self.card = fresh if fresh["driver"] else self.card  # While a driver is being installed there is no answer.
        return web.json_response({
            "name": self.config["name"], "version": VERSION, "card": self.card["name"], "vram": self.card["memory"], "ram": psutil.virtual_memory().total, "note": self.note(),
            "free": self.shelf.free(), "plugged": battery.power_plugged if battery else True,
        })

    def note(self):
        """What keeps this computer slow. ComfyUI's fast code for compressed models needs PyTorch for CUDA 13, and that needs a graphics driver from 580 on."""
        driver = self.card["driver"]
        if not driver or pytorch() != "cu128":
            return None
        if int(driver.split(".")[0]) < 580:
            return f"This computer could be much faster. Its graphics driver is {driver}. Install version 580 or newer with the NVIDIA app there. Graven does the rest."
        tried, now = self.home / "driver.txt", self.work.now
        if tried.exists() and tried.read_text() == driver:
            return "This computer has a new graphics driver. Update Graven there to use it."
        if now and now["stage"] not in ("DONE", "STOPPED", "FAILED") or self.work.waiting() or any(self.downloads.waits(d) for d in self.downloads.items):
            return "This computer has a new graphics driver. It gets the faster software for it when it has nothing else to do."
        tried.write_text(driver)
        self.install()
        return "This computer has a new graphics driver, and gets the faster software for it now. That takes a few minutes."

    async def models(self, request):
        return web.json_response(self.catalogue)

    async def library(self, request):
        return web.json_response(self.shelf.public())

    async def forget(self, request):
        now = self.work.now
        if now and now["stage"] not in ("DONE", "STOPPED", "FAILED"):
            raise Trouble("The computer is drawing. Wait until it is ready, then delete the model.")
        # Windows keeps a file that ComfyUI has open.
        await self.comfy.stop()
        self.shelf.remove(request.query["file"])
        return web.json_response({})

    async def follow(self, request):
        """One line for each change, for as long as the app listens, and an empty one from time to time to show that the line is open."""
        device = request.query["from"]
        reply = web.StreamResponse(headers={"Content-Type": "application/x-ndjson", "Cache-Control": "no-store"})
        await reply.prepare(request)
        last = None
        try:
            while True:
                news = self.news
                self.shelf.items()
                text = json.dumps({
                    "now": self.work.now, "waiting": self.work.waiting(), "preview": self.work.turn, "ready": self.work.ready(device), "library": self.shelf.turn,
                    "downloads": self.downloads.items, "free": self.shelf.free() // 50_000_000 * 50_000_000,
                }, ensure_ascii=False)
                await reply.write((text if text != last else "").encode() + b"\n")
                last = text
                try:
                    await asyncio.wait_for(news.wait(), 10)
                    await asyncio.sleep(0.2)
                except asyncio.TimeoutError:
                    pass
        except ConnectionError:
            pass
        return reply

    async def add(self, request):
        ask = await request.json()
        log.info("job %s, %s, %sx%s, %s pictures", ask["id"], ask["family"], ask["width"], ask["height"], ask["frames"])
        self.work.add(ask)
        return web.json_response({})

    async def write(self, request):
        ask = await request.json()
        return web.json_response({"words": await self.work.words(ask), "helper": self.shelf.part(self.work.writer) is not None})

    async def have(self, request):
        return web.json_response({"here": self.work.picture(request.match_info["sha"]).is_file()})

    async def seen(self, request):
        return web.json_response({"here": (await asyncio.to_thread(self.work.video, request.match_info["sha"])).is_file()})

    async def take(self, request):
        sha = fingerprint(request.match_info["sha"])
        data = await request.read()
        await asyncio.get_running_loop().run_in_executor(None, self.work.take, sha, data)
        return web.json_response({})

    async def watch(self, request):
        """A video can be large, so it goes to the disk as it comes."""
        sha, free = fingerprint(request.match_info["sha"]), self.shelf.free() - SPARE_AT_WORK
        size = request.content_length or 0
        if not 0 < size <= VIDEO:
            raise Trouble(f"This video is too large. The computer takes up to {VIDEO / 1e9:.0f} GB.")
        if size > free:
            raise Trouble("The computer's disk is too full for this video.")
        part = self.work.pictures / f"{sha}.{secrets.token_hex(4)}.part"
        try:
            with open(part, "wb") as file:
                async for block in request.content.iter_chunked(1024 * 1024):
                    await asyncio.to_thread(file.write, block)
            await asyncio.to_thread(self.work.watch, sha, part)
        finally:
            part.unlink(missing_ok=True)
        return web.json_response({})

    async def stop(self, request):
        self.work.stop(request.match_info["id"])
        return web.json_response({})

    async def preview(self, request):
        return web.Response(body=self.work.preview, content_type="image/jpeg") if self.work.preview else web.Response(status=404)

    async def result(self, request):
        made = next((m for m in self.work.results if m["id"] == request.match_info["id"]), None)
        name = {"file": made["file"], "small": made["id"] + ".jpg"}.get(request.match_info["what"]) if made else None
        return web.FileResponse(self.work.made / name) if name else web.Response(status=404)

    async def got(self, request):
        self.work.got(request.match_info["id"])
        return web.json_response({})

    async def fetch(self, request):
        ask = await request.json()
        self.downloads.add(ask["items"], ask.get("keys") or {})
        return web.json_response({})

    async def change(self, request):
        ask, what = await request.json(), request.match_info["what"]
        if what == "resume":
            self.downloads.resume(ask.get("file"), ask.get("keys") or {})
        elif what == "pause":
            self.downloads.pause(ask.get("file"))
        elif what == "drop":
            await self.downloads.drop(ask["file"])
        else:
            return web.Response(status=404)
        return web.json_response({})

    async def rest(self, request):
        now = self.work.now
        if not now or now["stage"] in ("DONE", "STOPPED", "FAILED"):
            await self.comfy.stop()
        return web.json_response({})

    async def update(self, request):
        """Runs the installer again. It gets the newest version of this program, and starts it in place of this one."""
        now = self.work.now
        if now and now["stage"] not in ("DONE", "STOPPED", "FAILED"):
            raise Trouble("The computer is drawing. Wait until it is ready, then update.")
        if sys.platform != "win32":
            raise Trouble("This works on Windows only.")
        self.install()
        return web.json_response({})

    def install(self):
        with open(self.home / "update.log", "wb") as out:
            subprocess.Popen(
                ["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", str(HERE / "install.ps1"), "-Folder", str(self.home.parent), "-Name", self.config["name"], "-Port", str(self.config.get("port", PORT))],
                stdin=subprocess.DEVNULL, stdout=out, stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW | subprocess.CREATE_NEW_PROCESS_GROUP,
            )

    async def words(self, request):
        """For the report in the app's settings. No key and no description is ever written to these logs."""
        def end(name):
            return (self.home / name).read_text(encoding="utf-8", errors="replace")[-10_000:] if (self.home / name).exists() else ""

        return web.Response(text=f"Graven {VERSION} on {platform.platform()}, {self.card}\n-- station --\n{end('station.log')}\n-- update --\n{end('update.log')}\n-- ComfyUI --\n{self.comfy.words()}")


def card():
    try:
        out = subprocess.run(
            ["nvidia-smi", "--query-gpu=name,memory.total,driver_version", "--format=csv,noheader,nounits"], capture_output=True, text=True, timeout=20, check=True, **QUIET,
        ).stdout.splitlines()[0].split(", ")
        return {"name": out[0].replace("NVIDIA ", "").replace("GeForce ", "").replace(" Laptop GPU", ""), "memory": int(out[1]) * 1024 * 1024, "driver": out[2]}
    except (OSError, subprocess.SubprocessError, IndexError, ValueError):
        return {"name": "no NVIDIA card", "memory": 0, "driver": None}


def pytorch():
    """For which CUDA the installed PyTorch is made, such as "cu128"."""
    try:
        return importlib.metadata.version("torch").partition("+")[2]
    except importlib.metadata.PackageNotFoundError:
        return None


def main():
    ask = argparse.ArgumentParser(description=__doc__)
    ask.add_argument("--home", type=Path, required=True, help="folder for models, results and settings")
    jobs = ask.add_subparsers(dest="job", required=True)
    jobs.add_parser("serve", help="start the station")
    take = jobs.add_parser("take", help="use a model file that is already on this computer, without a second copy")
    take.add_argument("file", type=Path)
    take.add_argument("--title", required=True)
    take.add_argument("--family", required=True)
    take.add_argument("--role", required=True, choices=sorted(FOLDERS))
    take = ask.parse_args()
    home = take.home.resolve()
    home.mkdir(parents=True, exist_ok=True)
    if take.job == "take":
        header(take.file)
        kind = "LORA" if take.role == "lora" else "MODEL"
        Shelf(home).add({"file": f"own/{take.file.name}", "title": take.title, "kind": kind, "role": take.role, "family": take.family}, take.file.resolve(), link=True)
        print(f"{take.title} is in the library.")
        return
    # Without a window there is nobody to read what a program prints, so it goes into a file.
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(message)s", handlers=[logging.handlers.RotatingFileHandler(home / "station.log", maxBytes=500_000, backupCount=1, encoding="utf-8")])
    logging.getLogger("aiohttp.access").setLevel(logging.WARNING)
    config = kept(home / "config.json", None)
    if not config:
        sys.exit("There is no config.json. Run install.ps1 first.")
    config["owners"] = [o.lower() for o in config["owners"]]
    log.info("Graven %s begins", VERSION)
    web.run_app(build(home, config), host="127.0.0.1", port=config.get("port", PORT), print=None, shutdown_timeout=3)


async def build(home, config):
    return Station(home, config).app()


if __name__ == "__main__":
    main()

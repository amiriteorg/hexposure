"""The model files on the computer and their downloads, in the same words as the app uses for the phone's own."""

import asyncio
import hashlib
import json
import os
import re
import shutil
import ssl
import struct
import time
from pathlib import Path
from urllib.parse import urljoin, urlsplit

import aiohttp
import certifi

# Where ComfyUI looks for each kind of file.
FOLDERS = {
    "model": "checkpoints", "diffusion": "diffusion_models", "high_noise": "diffusion_models", "llm": "text_encoders", "t5xxl": "text_encoders",
    "helper": "text_encoders", "vae": "vae", "audio_vae": "vae", "lora": "loras", "fast": "loras", "fast_high": "loras", "fast_low": "loras",
    "between": "frame_interpolation", "hires_model": "latent_upscale_models", "upscaler": "upscale_models",
}
KINDS = ("MODEL", "LORA", "PART", "UPSCALER", "OTHER")  # What the apps know. An older one can't read a list with another word in it.
SITES = {"huggingface.co": "huggingface", "civitai.com": "civitai", "civitai.red": "civitai"}
SPARE = 16_000_000_000  # On a computer with 32 GB of memory, Windows' swap file grew by up to 13.5 GB while LTX-2.5 worked.
PIECE = 64 * 1024 * 1024
LINES = 8
SPARE_AT_WORK = 2_500_000_000  # Meanwhile the swap file has grown already. This is for small files only.
SMALL = 1_500_000_000  # A file up to this size, such as a LoRA, doesn't wait for a large one.


class Trouble(Exception):
    """Something that the person with the phone should read."""


def keep(path, data):
    """Writes a list so that a power cut leaves either the old or the new one."""
    fresh = path.with_name(path.name + ".new")
    fresh.write_text(json.dumps(data, ensure_ascii=False, indent=1), encoding="utf-8")
    os.replace(fresh, path)


def kept(path, otherwise):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return otherwise


def header(path):
    """The table of contents of a safetensors file. Nothing in this format can run, which is why no other one is taken."""
    with open(path, "rb") as file:
        size = struct.unpack("<Q", file.read(8).ljust(8, b"\0"))[0]
        if not 2 <= size <= 200_000_000:
            raise ValueError("no safetensors file")
        return json.loads(file.read(size))


def own_name(file):
    """A short, flat and unique name on the disk. Windows has trouble with long paths."""
    stem = re.sub(r"[^A-Za-z0-9._-]", "_", file.split("/")[-1].rsplit(".", 1)[0]).strip("._")[:60] or "model"
    return f"{stem}-{hashlib.sha256(file.encode()).hexdigest()[:8]}.safetensors"


class Shelf:
    def __init__(self, home, changed=lambda: None):
        self.models, self.list, self.changed = home / "models", home / "library.json", changed
        self.turn, self.read, self.all = 0, None, []
        for folder in set(FOLDERS.values()):
            (self.models / folder).mkdir(parents=True, exist_ok=True)

    def items(self):
        """Only files that are really there count. The list is read again when `station.py take` has changed it."""
        stamp = self.list.stat().st_mtime_ns if self.list.exists() else 0
        if stamp != self.read:
            self.read, self.turn = stamp, self.turn + 1
            self.all = [i for i in kept(self.list, []) if (self.models / i["at"]).is_file()]
        return self.all

    def save(self, items):
        keep(self.list, items)
        self.read = None  # Two quick changes can have the same time on Windows.
        self.items()
        self.changed()

    def public(self):
        return [{k: v for k, v in i.items() if k != "at"} for i in self.items()]

    def get(self, file):
        return next((i for i in self.items() if i["file"] == file), None)

    def part(self, remote):
        """A file of the catalogue. Its checksum says that it is the right one, whatever it is called."""
        return next((i for i in self.items() if i.get("sha256") == remote["sha256"]), None)

    def add(self, item, source, link=False):
        """Puts a file where ComfyUI finds it. With `link` the original stays where it is and takes no space twice."""
        at = f"{FOLDERS[item['role']]}/{own_name(item['file'])}"
        to = self.models / at
        if link:
            try:
                os.link(source, to)
            except OSError:
                shutil.copyfile(source, to)
        else:
            os.replace(source, to)
        self.save([i for i in self.items() if i["file"] != item["file"]] + [{**item, "size": to.stat().st_size, "at": at}])

    def settle(self, families):
        """What somebody found on a site can turn out to be a model of our list, or become one later. Then it gets the place and the name that it has there."""
        known = {}
        for family in families:
            many = len(family.get("variants", [])) > 1
            for v in family.get("variants", []):
                known[v["file"]["sha256"]] = {
                    "role": v["role"], "kind": "UPSCALER" if family["makes"] == "larger" else "MODEL", "family": family["id"], "title": family["title"] + (", " + v["title"] if many else ""),
                }
            for part in family.get("parts", []):
                known.setdefault(part["file"]["sha256"], {"role": part["role"], "kind": "PART", "family": None, "title": f"{part['title']} · {family['title']}"})
        items, moved = [], False
        for item in self.items():
            if item.get("kind") not in KINDS:
                item, moved = {**item, "kind": "OTHER"}, True
            right = known.get(item.get("sha256"))
            if right and FOLDERS[right["role"]] != item["at"].split("/")[0]:
                at = f"{FOLDERS[right['role']]}/{item['at'].split('/')[1]}"
                os.replace(self.models / item["at"], self.models / at)
                item, moved = {**item, **right, "at": at}, True
            items.append(item)
        if moved:
            self.save(items)

    def remove(self, file):
        item = self.get(file)
        if item:
            (self.models / item["at"]).unlink(missing_ok=True)
            self.save([i for i in self.items() if i["file"] != file])

    def free(self):
        return shutil.disk_usage(self.models).free


class Downloads:
    """One large and one small file at a time, each over several connections. What is there already is kept, so a stopped download goes on."""

    def __init__(self, home, shelf, changed=lambda: None, sites=SITES, scheme="https"):
        self.list, self.folder, self.shelf, self.changed, self.sites, self.scheme = home / "downloads.json", home / "loading", shelf, changed, sites, scheme
        self.folder.mkdir(parents=True, exist_ok=True)
        # Keys are never written down. After a restart the app sends them again with the next tap.
        self.keys = {}
        self.items = [{**d, "progress": "WAITING", "speed": 0} if self.waits(d) else d for d in kept(self.list, []) if d["item"].get("kind") in KINDS]
        self.busy = lambda: False
        self.tasks, self.wakes = {}, [asyncio.Event(), asyncio.Event()]

    @staticmethod
    def waits(download):
        return download["progress"] in ("WAITING", "FETCHING", "CHECKING")

    def save(self):
        keep(self.list, self.items)
        self.changed()

    def find(self, file):
        return next((d for d in self.items if d["item"]["file"] == file), None)

    def add(self, asked, keys):
        self.keys.update({k: v for k, v in keys.items() if v})
        for one in asked:
            item = one["item"]
            if item["role"] not in FOLDERS or not isinstance(item["file"], str) or not item["file"].lower().endswith(".safetensors"):
                raise Trouble("The computer takes only safetensors files.")
            if item.get("kind") not in KINDS:
                raise Trouble("The computer doesn't know this kind of file.")
            self.check(one["url"])
            old = self.find(item["file"])
            if old and self.waits(old) or self.shelf.get(item["file"]):
                continue
            self.items = [d for d in self.items if d is not old] + [
                {"url": one["url"], "size": int(one.get("size") or 0), "sha256": one.get("sha256"), "site": one["site"], "item": item, "progress": "WAITING", "bytes": 0, "speed": 0},
            ]
        self.save()
        for wake in self.wakes:
            wake.set()

    def resume(self, file, keys):
        self.keys.update({k: v for k, v in keys.items() if v})
        for d in self.items:
            if not self.waits(d) and file in (None, d["item"]["file"]):
                d.update(progress="WAITING", error=None)
        self.save()
        for wake in self.wakes:
            wake.set()

    def pause(self, file):
        for d in self.items:
            if self.waits(d) and file in (None, d["item"]["file"]):
                if d["item"]["file"] in self.tasks:
                    self.tasks[d["item"]["file"]].cancel()
                d.update(progress="PAUSED", speed=0)
        self.save()

    async def drop(self, file):
        gone, task = self.find(file), self.tasks.get(file)
        if gone:
            self.pause(file)
            if task:
                await asyncio.wait([task])
            self.items.remove(gone)
            self.clean(gone)
            self.save()

    def paths(self, download):
        part = self.folder / (own_name(download["item"]["file"]) + ".part")
        return part, part.with_suffix(".marks")

    def clean(self, download):
        for path in self.paths(download):
            path.unlink(missing_ok=True)

    def check(self, url):
        where = urlsplit(url)
        if where.scheme != self.scheme or where.hostname not in self.sites:
            raise Trouble("The computer downloads only from Hugging Face and Civitai.")

    async def work(self):
        await asyncio.gather(self.lane(self.wakes[0], False), self.lane(self.wakes[1], True))

    async def lane(self, wake, small):
        while True:
            wake.clear()
            waiting = [d for d in self.items if d["progress"] == "WAITING" and (0 < d["size"] <= SMALL) == small and d["item"]["file"] not in self.tasks]
            if not waiting:
                await wake.wait()
                continue
            download = min(waiting, key=lambda d: d["size"]) if small else waiting[0]
            file = download["item"]["file"]
            task = self.tasks[file] = asyncio.create_task(self.one(download))
            try:
                await asyncio.wait([task])
            except asyncio.CancelledError:
                task.cancel()
                raise
            finally:
                del self.tasks[file]

    async def one(self, d):
        try:
            d.update(progress="FETCHING", error=None)
            part, marks = self.paths(d)
            # The certificates that come with Python, and those of Windows.
            safe = ssl.create_default_context()
            safe.load_verify_locations(certifi.where())
            time_out = aiohttp.ClientTimeout(total=None, connect=30, sock_read=60)
            async with aiohttp.ClientSession(timeout=time_out, connector=aiohttp.TCPConnector(ssl=safe, limit=LINES + 1), headers={"User-Agent": "hexposure"}) as web:
                await self.fetch(web, d, part, marks)
            d.update(progress="CHECKING", bytes=0, speed=0)
            self.changed()
            await asyncio.get_running_loop().run_in_executor(None, self.judge, d, part)
            self.shelf.add({**d["item"], "sha256": d["sha256"]}, part)
            self.clean(d)
            self.items.remove(d)
        except asyncio.CancelledError:
            pass
        except Trouble as e:
            d.update(progress="FAILED", error=str(e), speed=0)
        except (aiohttp.ClientError, asyncio.TimeoutError, OSError) as e:
            d.update(progress="FAILED", error=f"The download stopped ({type(e).__name__}). Tap Go on to continue where it ended.", speed=0)
        finally:
            self.save()

    async def where(self, web, url):
        """Follows the site to its storage by hand, so that the user's key goes to the site itself and nowhere else."""
        for _ in range(8):
            key = self.keys.get(self.sites.get(urlsplit(url).hostname))
            async with web.get(url, headers={"Range": "bytes=0-0", **({"Authorization": f"Bearer {key}"} if key else {})}, allow_redirects=False) as reply:
                if reply.status in (301, 302, 303, 307, 308):
                    url = urljoin(url, reply.headers["Location"])
                    if urlsplit(url).scheme != self.scheme:
                        raise Trouble("The site sent an unsafe address.")
                    continue
                if reply.status == 206:
                    return url, int(reply.headers["Content-Range"].rsplit("/", 1)[1])
                raise Trouble({
                    401: "The site wants your key for this. Add it in Settings.", 403: "The site doesn't give you this file. Open its page and agree to its terms first.",
                    404: "The site doesn't have this any more.", 429: "The site asks you to wait a few minutes.",
                }.get(reply.status, f"The site answered with error {reply.status}."))
        raise Trouble("The site sends from one address to the next without end.")

    async def one_of_several(self, web, d):
        """Civitai lists one address for several files of a version, and then sends the first. So ask for the one with this fingerprint by its number."""
        where = urlsplit(d["url"])
        version = re.fullmatch(r"/api/download/models/(\d+)", where.path)
        if not version or self.sites[where.hostname] != "civitai" or "fileId=" in where.query or not d["sha256"]:
            return
        try:
            async with web.get(urljoin(d["url"], f"/api/v1/model-versions/{version[1]}")) as reply:
                files = (await reply.json())["files"]
            file = next(f for f in files if (f.get("hashes") or {}).get("SHA256", "").lower() == d["sha256"].lower())
            # The site doesn't know the number of a part that it only borrows from another version, such as a decoder.
            if sum(f["type"] == file["type"] for f in files) > 1:
                d["url"] = urljoin(d["url"], f"{where.path}?fileId={int(file['id'])}")
        except (aiohttp.ClientError, asyncio.TimeoutError, ValueError, KeyError, StopIteration):
            pass  # The size and the fingerprint tell later whether it is the right file.

    async def fetch(self, web, d, part, marks):
        await self.one_of_several(web, d)
        address, size = await self.where(web, d["url"])
        if d["size"] and d["sha256"] and abs(size - d["size"]) > 2048:
            raise Trouble("The file on the site has another size than it should.")
        d["size"] = size
        known = kept(marks, {})
        done = set(known.get("done", [])) if known.get("size") == size and part.exists() else set()
        if not done:
            part.write_bytes(b"")
        # The file grows with what arrives. Giving it its full size first made Windows write all of it in zeros, and nothing else moved for a minute and a half.
        need, free = max(0, size - part.stat().st_size) + (SPARE_AT_WORK if size <= SMALL and self.busy() else SPARE), self.shelf.free()
        if free < need:
            raise Trouble(f"The computer's disk is too full. It has {free / 1e9:.1f} GB, and this needs {need / 1e9:.1f} GB.")
        todo = [i for i in range((size + PIECE - 1) // PIECE) if i not in done]
        got, mark = sum(min(PIECE, size - i * PIECE) for i in done), [time.monotonic(), None]
        mark[1] = d["bytes"] = got
        place = {"address": address, "turn": 0}
        renew = asyncio.Lock()

        def count(n):
            nonlocal got
            got += n
            now = time.monotonic()
            if now - mark[0] > 0.5:
                present = (got - mark[1]) / (now - mark[0])
                d.update(bytes=got, speed=int(d["speed"] * 0.7 + present * 0.3 if d["speed"] else present))
                mark[:] = [now, got]
                self.changed()

        def put(file, at, block):
            file.seek(at)
            file.write(block)

        async def piece(i, file):
            first, last = i * PIECE, min(size, (i + 1) * PIECE) - 1
            at = first
            for attempt in range(6):
                turn = place["turn"]
                try:
                    async with web.get(place["address"], headers={"Range": f"bytes={at}-{last}"}) as reply:
                        if reply.status != 206:
                            raise aiohttp.ClientPayloadError(str(reply.status))
                        async for block in reply.content.iter_chunked(1024 * 1024):
                            block = block[: last + 1 - at]
                            await asyncio.to_thread(put, file, at, block)
                            at += len(block)
                            count(len(block))
                    if at > last:
                        return
                except (aiohttp.ClientError, asyncio.TimeoutError):
                    pass
                if attempt == 5:
                    raise aiohttp.ClientPayloadError("no answer")
                await asyncio.sleep(2**attempt / 2)
                # Storage addresses are valid for a while only.
                async with renew:
                    if place["turn"] == turn:
                        place.update(address=(await self.where(web, d["url"]))[0], turn=turn + 1)

        async def line():
            with open(part, "r+b") as file:
                while todo:
                    i = todo.pop(0)
                    await piece(i, file)
                    await asyncio.to_thread(file.flush)
                    done.add(i)
                    keep(marks, {"size": size, "done": sorted(done)})

        lines = [asyncio.create_task(line()) for _ in range(min(LINES, len(todo)))]
        try:
            await asyncio.gather(*lines)
        finally:
            for one in lines:
                one.cancel()
            await asyncio.gather(*lines, return_exceptions=True)

    def judge(self, d, part):
        """The file has to be what the site promised, and a model file."""
        digest = hashlib.sha256()
        with open(part, "rb") as file:
            while block := file.read(8 * 1024 * 1024):
                digest.update(block)
                d["bytes"] += len(block)
        if d["sha256"] and digest.hexdigest() != d["sha256"].lower():
            self.clean(d)
            raise Trouble("The file arrived damaged. Try again.")
        d["sha256"] = digest.hexdigest()
        try:
            header(part)
        except (ValueError, OSError):
            self.clean(d)
            raise Trouble("This is not a model file.") from None

"""The queue of the computer: one job at a time, in the order in which they came, and what came out of them."""

import asyncio
import difflib
import hashlib
import io
import math
import os
import re
import shutil
import sys
import time
from pathlib import Path

import recipes
from comfy import Stopped
from shelf import Trouble, keep, kept

OVER = ("DONE", "STOPPED", "FAILED")
IDLE = 600  # Seconds without work after which ComfyUI gives the memory back.
DAY = 86400
SHA = re.compile("[0-9a-f]{64}")
ROOM = 1.15  # A video made twice as large looks better a little larger still than one made four times as large and then smaller.
SOUNDS = ("aac", "mp3", "ac3", "eac3", "alac", "opus")  # What an MP4 file takes as it is.


class Work:
    def __init__(self, home, catalogue, shelf, comfy, changed=lambda: None):
        self.home, self.shelf, self.comfy, self.changed = home, shelf, comfy, changed
        self.families = {f["id"]: f for f in catalogue["families"] + catalogue.get("tools", [])}
        self.made, self.pictures, self.list = home / "made", home / "input", home / "queue.json"
        self.made.mkdir(parents=True, exist_ok=True)
        self.queue, self.now, self.task = kept(self.list, []), None, None
        self.preview, self.turn = None, 0
        self.wake = asyncio.Event()
        self.results = sorted((kept(f, None) for f in self.made.glob("*.json")), key=lambda m: m["time"]) if any(self.made.glob("*.json")) else []
        for path in (home / "output").glob("*"):
            if path.is_file():
                path.unlink()

    # What the app asks

    def add(self, ask):
        self.check(ask)
        if all(a["id"] != ask["id"] for a in self.queue) and all(m["id"] != ask["id"] for m in self.results):
            self.queue.append(ask)
            self.save()
            self.wake.set()

    def check(self, ask):
        """Nothing that comes over the network is taken as it is."""
        family, wish = self.families.get(ask["family"]), ask.get("wish") or {}
        if not re.fullmatch(r"[A-Za-z0-9-]{1,60}", ask["id"]):
            raise Trouble("This job has a strange name.")
        if not family:
            raise Trouble("The computer doesn't know this model. Update Hexposure there.")
        tool = family["makes"] == "larger"
        side, pixels, frames = (8192, 9_000_000 if ask["video"] else 34_000_000, 20_000) if tool else (4096, 4_500_000, 1000)
        if not (64 <= ask["width"] <= side and 64 <= ask["height"] <= side and ask["width"] * ask["height"] <= pixels and 1 <= ask["frames"] <= frames and 1 <= ask["fps"] <= 240):
            raise Trouble("This size is too large for the computer.")
        if len(wish.get("prompt") or "") > 10_000 or len(wish.get("negative") or "") > 10_000 or not 1 <= (wish.get("steps") or 1) <= 150:
            raise Trouble("This description is too long.")
        for picture in ask["pictures"]:
            video = ask["video"] and picture["role"] == "source"
            if not SHA.fullmatch(picture["sha"]) or not (self.video if video else self.picture)(picture["sha"]).is_file():
                raise Trouble(f"{'The video' if video else 'A picture'} did not arrive on the computer. Try again.")
        self.prepare(ask)

    def prepare(self, ask):
        """Finds the files for a job, and builds its workflow."""
        if ask.get("graph"):
            try:
                return recipes.own(ask["graph"])
            except recipes.CantMake as e:
                raise Trouble(str(e)) from None
        family, wish = self.families[ask["family"]], ask.get("wish") or {}
        tool, times = family["makes"] == "larger", None
        if tool:
            main, times = self.enlarger(family, ask)
        else:
            main = self.shelf.get(wish["model"])
        if not main:
            raise Trouble("This model is no longer on the computer.")
        parts, ours = {}, any(variant["file"]["sha256"] == main.get("sha256") for variant in family.get("variants", []))
        for part in family["parts"]:
            if ours and "extra" in part and part["role"].startswith("fast_"):
                continue  # Our version has the four steps in it. This is for somebody's own.
            if part.get("times", times) != times:
                continue
            have = self.shelf.part(part["file"])
            if have:
                parts[part["role"]] = name(have)
            elif "extra" not in part:
                raise Trouble(f"{part['title']} is missing on the computer. Open Models and finish the download.")
        if "high_noise" in parts:
            low, high = self.halves(main)
            main, parts["high_noise"] = low, high or parts["high_noise"]
        loras = []
        for use in [] if tool else wish.get("loras") or []:
            item = self.shelf.get(use["file"])
            if not item:
                raise Trouble(f"The LoRA {use['title']} is no longer on the computer.")
            title = item["file"].split("/")[-1]
            loras.append((name(item), max(-4.0, min(4.0, float(use["weight"]))), title if recipes.half(title) else item["title"]))
        pictures = {"reference": [p["sha"] + ".png" for p in ask["pictures"] if p["role"] == "reference"]}
        for picture in ask["pictures"]:
            if picture["role"] in ("start", "end"):
                pictures[picture["role"]] = picture["sha"] + ".png"
            elif picture["role"] == "source":
                pictures["source"] = picture["sha"] + (".mp4" if ask["video"] else ".png")
        try:
            return recipes.build(family["id"], recipes.Job(ask, name(main), parts, loras, pictures, family, whole=main["role"] == "model"))
        except recipes.CantMake as e:
            raise Trouble(str(e)) from None

    def enlarger(self, family, ask):
        """The file that makes something larger, and how often. Each of those for videos does it only two or four times, so this takes the one that comes
        closest. The wish of the job names the model that drew the picture, which doesn't matter here."""
        here = {variant.get("times"): item for variant in family["variants"] if (item := self.shelf.part(variant["file"]))}
        if len(here) < 2:
            return next(((item, times) for times, item in here.items()), (None, None))
        source = next((p["sha"] for p in ask["pictures"] if p["role"] == "source"), None)
        much = math.sqrt(ask["width"] * ask["height"] / area(self.video(source)))
        times = min((t for t in here if t * ROOM >= much), default=max(here))
        return here[times], times

    def halves(self, main):
        """Wan 2.2 comes in two files. Of somebody's own version, the other half is the one from the same page."""
        half = recipes.half(main["file"].split("/")[-1])
        same = [i for i in self.shelf.items() if i is not main and i["file"].split("/")[0] == main["file"].split("/")[0] and i["role"] == "diffusion"]
        others = [i for i in same if recipes.half(i["file"].split("/")[-1]) == {"high": "low", "low": "high"}.get(half)]
        # A page can have several versions, whose two halves have almost the same name.
        other = max(others, key=lambda i: difflib.SequenceMatcher(None, i["file"], main["file"]).ratio(), default=None)
        if half == "high":
            if not other:
                raise Trouble("This is only the first half of a model. Get the file with \"low\" in its name from the same page too.")
            return other, name(main)
        return main, name(other) if other and half else None

    def picture(self, sha):
        return self.pictures / (fingerprint(sha) + ".png")

    def video(self, sha):
        """A given video. When this computer made it itself, it needs no way from the phone."""
        path = self.pictures / (fingerprint(sha) + ".mp4")
        made = next((m for m in self.results if m.get("sha256") == sha and m["video"]), None)
        if made and not path.exists():
            shutil.copyfile(self.made / made["file"], path)
        return path

    def watch(self, sha, path):
        """Looks at a video that arrived, before ComfyUI gets it."""
        import av

        try:
            if digest(path) != sha:
                raise Trouble("The video did not arrive whole. Try again.")
            with av.open(str(path)) as file:
                if not file.format.name.startswith(("mov", "matroska")) or not file.streams.video:
                    raise Trouble("The computer can't open this video.")
                # These marks say that it has the brightness of HDR, in numbers that other videos don't have.
                if file.streams.video[0].codec_context.color_trc in (16, 18):
                    raise Trouble("This is an HDR video. Hexposure can't keep its colours yet.")
                if any(s.codec_context.codec.canonical_name not in SOUNDS for s in file.streams.audio[:1]):
                    raise Trouble("Hexposure can't keep the kind of sound in this video.")
            os.replace(path, self.pictures / (sha + ".mp4"))
        except (av.error.FFmpegError, OSError):
            raise Trouble("The computer can't open this video.") from None
        finally:
            path.unlink(missing_ok=True)

    def take(self, sha, data):
        """A given picture. It is written again as PNG, so nothing but a picture can arrive this way."""
        from PIL import Image

        try:
            image = Image.open(io.BytesIO(data), formats=("PNG", "JPEG", "WEBP"))
            if image.width * image.height > 50_000_000:
                raise ValueError
            self.pictures.mkdir(exist_ok=True)
            image.convert("RGB").save(self.picture(sha), compress_level=1)
        except (OSError, ValueError, Image.DecompressionBombError):
            raise Trouble("The computer can't open this picture.") from None

    def stop(self, number):
        self.queue = [a for a in self.queue if a["id"] != number]
        if self.now and self.now["id"] == number and self.task:
            self.task.cancel()
        self.save()

    def got(self, number):
        """The phone has it. It stays here for a week, in case something happens to the phone."""
        for made in self.results:
            if made["id"] == number:
                made["got"] = time.time()
                keep(self.made / f"{number}.json", made)
        self.changed()

    def ready(self, device):
        return [{k: v for k, v in m.items() if k not in ("from", "got")} for m in self.results if m["from"] == device and not m.get("got")]

    def waiting(self):
        return [state(a, "WAITING") for a in self.queue if not self.now or a["id"] != self.now["id"]]

    def save(self):
        keep(self.list, self.queue)
        self.changed()

    def clean(self):
        """Old results that the phone has, and pictures that no job uses any more."""
        end = time.time() - 7 * DAY
        for made in [m for m in self.results if (m.get("got") or end) < end]:
            self.results.remove(made)
            for ending in (".json", ".jpg", Path(made["file"]).suffix):
                (self.made / (made["id"] + ending)).unlink(missing_ok=True)
        used = {p["sha"] for a in self.queue for p in a["pictures"]}
        for path in [*self.pictures.glob("*.png"), *self.pictures.glob("*.mp4")]:
            if path.stem not in used and path.stat().st_mtime < end:
                path.unlink()

    # What the computer does

    async def work(self):
        while True:
            self.wake.clear()
            if not self.queue:
                try:
                    await asyncio.wait_for(self.wake.wait(), IDLE)
                except asyncio.TimeoutError:
                    await self.comfy.stop()
                    self.clean()
                    self.changed()
                continue
            ask = self.queue[0]
            self.now, self.preview = state(ask, "LOADING"), None
            self.task = asyncio.create_task(self.one(ask))
            awake(True)
            self.changed()
            try:
                await asyncio.wait([self.task])
            except asyncio.CancelledError:
                self.task.cancel()
                raise
            finally:
                awake(False)
            self.task = None
            self.queue = [a for a in self.queue if a["id"] != ask["id"]]
            self.save()

    async def one(self, ask):
        began, now = time.monotonic(), self.now
        mark = {"step": None, "began": began}

        def set(**values):
            now.update(values, seconds=round(time.monotonic() - began, 1))
            self.changed()

        try:
            # After a crash it gets one more chance, but it must not keep the computer busy for ever.
            ask["tries"] = ask.get("tries", 0) + 1
            self.save()
            if ask["tries"] > 2:
                raise Trouble("The computer ended twice while it made this.")
            graph = self.prepare(ask)
            await self.comfy.ready()

            def tell(kind, data):
                if kind == "preview":
                    self.preview, self.turn = data, self.turn + 1
                    self.changed()
                elif kind == "node":
                    stage = graph.stages.get(data)
                    if stage and stage != now["stage"]:
                        mark.update(step=None, began=time.monotonic())
                        set(stage=stage, step=0, steps=0, stepSeconds=0.0)
                elif kind == "step" and graph.stages.get(data[0]) in ("DRAWING", "REFINING"):
                    _, step, steps = data
                    clock = time.monotonic()
                    # The first step of a stage also loads the model, so it says little about the others.
                    each = (clock - mark["began"]) / (step - mark["step"]) if mark["step"] is not None and step > mark["step"] else now["stepSeconds"]
                    mark.update(step=step, began=clock)
                    set(stage=graph.stages[data[0]], step=step, steps=steps, stepSeconds=round(each, 2))

            files, words = await self.comfy.draw(graph.nodes, tell)
            if not files:
                raise Trouble("ComfyUI finished, but made no file.")
            set(stage="SAVING", step=0, steps=0)
            made = await asyncio.get_running_loop().run_in_executor(None, self.put, ask, files[-1], words, time.monotonic() - began)
            self.results.append(made)
            set(stage="DONE", result=made["file"])
        except (Stopped, asyncio.CancelledError):
            set(stage="STOPPED")
        except Trouble as e:
            set(stage="FAILED", error=str(e))
        except Exception as e:
            set(stage="FAILED", error=f"The computer has a problem: {type(e).__name__}: {e}"[:400])

    def put(self, ask, file, words, seconds):
        """Moves a result to its place and looks at what it really is."""
        import av
        from PIL import Image

        if file.suffix.lower() != (".mp4" if ask["video"] else ".png"):
            raise Trouble(f"The workflow made a {file.suffix} file. The app takes PNG pictures and MP4 videos.")
        to = self.made / (ask["id"] + file.suffix.lower())
        file.replace(to)
        frames, fps, sound = 1, 0, False
        if ask["video"]:
            with av.open(str(to)) as video:
                stream = video.streams.video[0]
                frames, fps, sound = stream.frames, round(float(stream.average_rate)), bool(video.streams.audio)
                image = next(video.decode(video=0)).to_image()
        else:
            image = Image.open(to)
            image.load()
        width, height = image.size
        small = image.convert("RGB")
        small.thumbnail((512, 512))
        small.save(self.made / (ask["id"] + ".jpg"), quality=85)
        made = {
            "id": ask["id"], "file": to.name, "video": ask["video"], "width": width, "height": height, "frames": frames, "fps": fps, "sound": sound, "time": int(time.time() * 1000),
            "seconds": round(seconds, 1), "model": ask["model"], "family": ask["family"], "wish": ask.get("wish"), "seed": (ask.get("wish") or {}).get("seed", -1), "from": ask["from"],
            "bytes": to.stat().st_size, "sha256": digest(to), "words": words[-1] if words else None,
        }
        keep(self.made / f"{ask['id']}.json", made)
        return made


def fingerprint(sha):
    """Names of files come from it, so it has to be one."""
    if not SHA.fullmatch(sha):
        raise ValueError("no fingerprint")
    return sha


def digest(path):
    with open(path, "rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def area(path):
    """How many pixels each picture of a video has."""
    import av

    with av.open(str(path)) as file:
        coder = file.streams.video[0].codec_context
        return coder.width * coder.height


def name(item):
    return item["at"].split("/", 1)[1]


def state(ask, stage):
    return {
        "id": ask["id"], "title": ask["title"][:80], "video": ask["video"], "stage": stage, "step": 0, "steps": 0, "seconds": 0.0, "stepSeconds": 0.0,
        "family": ask["family"], "expected": ask.get("expected") or 0.0,
    }


def awake(on):
    """Windows must not fall asleep while it works. This asks for it in the same way as a film player, and changes no setting."""
    if sys.platform == "win32":
        import ctypes

        ctypes.windll.kernel32.SetThreadExecutionState(0x80000001 if on else 0x80000000)

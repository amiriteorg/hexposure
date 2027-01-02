"""The queue of the computer: one job at a time, in the order in which they came, and what came out of them."""

import asyncio
import difflib
import hashlib
import io
import os
import re
import shutil
import statistics
import sys
import time
from pathlib import Path

import recipes
import writer
from comfy import Stopped
from lore import Lore
from shelf import Trouble, keep, kept

sys.path.append(str(Path(__file__).resolve().parent / "nodes" / "hexposure_nodes"))
import film  # noqa: E402 - our nodes' way to read videos, which needs nothing of ComfyUI

OVER = ("DONE", "STOPPED", "FAILED")
IDLE = 600  # Seconds without work after which ComfyUI gives the memory back.
DAY = 86400
SHA = re.compile("[0-9a-f]{64}")
HICCUPS = ("device not ready", "Fault failed: 2")  # ComfyUI gives up by mistake when the graphics card is still busy with making room: Comfy-Org/comfy-aimdo#100.
SOUNDS = ("aac", "mp3", "ac3", "eac3", "alac", "opus")  # What an MP4 file takes as it is.


class Work:
    def __init__(self, home, catalogue, shelf, comfy, changed=lambda: None, keys=lambda site: None):
        self.home, self.shelf, self.comfy, self.changed = home, shelf, comfy, changed
        self.lore, self.writer, self.written, self.card = Lore(home, shelf, keys), catalogue["writer"]["file"], {}, asyncio.Lock()
        self.families = {f["id"]: f for f in catalogue["families"] + catalogue.get("tools", []) + catalogue.get("trials", [])}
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
            raise Trouble("The computer doesn't know this model. Update Graven there.")
        tool = family["makes"] == "larger"
        changes = family.get("takes") == "video" and not tool
        side, pixels, frames = (8192, 9_000_000 if ask["video"] else 34_000_000, 10_000) if tool else (4096, 9_000_000 if changes else 4_500_000, 1000)
        if tool and ask["frames"] > frames:
            raise Trouble("This video is too long. Up to 5 minutes work.")
        if not (64 <= ask["width"] <= side and 64 <= ask["height"] <= side and ask["width"] * ask["height"] <= pixels and 1 <= ask["frames"] <= frames and 1 <= ask["fps"] <= 240):
            raise Trouble("This size is too large for the computer.")
        cut = ask.get("cut")
        if cut and not all(type(cut.get(k)) is int and 64 <= cut[k] <= ask[k] and cut[k] % 2 == 0 for k in ("width", "height")):
            raise Trouble("This size doesn't work.")
        if any(len(wish.get(k) or "") > 10_000 for k in ("prompt", "negative", "words")) or not 1 <= (wish.get("steps") or 1) <= 150:
            raise Trouble("This description is too long.")
        for picture in ask["pictures"]:
            video = (ask["video"] or changes) and picture["role"] == "source"  # One picture can be tried out first, and it comes from a video too.
            if not SHA.fullmatch(picture["sha"]) or not (self.video if video else self.picture)(picture["sha"]).is_file():
                raise Trouble(f"{'The video' if video else 'A picture'} did not arrive on the computer. Try again.")
        if changes and not 0 <= (wish.get("begin") or 0) < 36_000:
            raise Trouble("This part of the video doesn't exist.")
        self.prepare(ask)

    def prepare(self, ask, text=None):
        """Finds the files for a job, and builds its workflow. `text` is the description that it draws from."""
        if ask.get("graph"):
            try:
                return recipes.own(ask["graph"])
            except recipes.CantMake as e:
                raise Trouble(str(e)) from None
        family, wish = self.families[ask["family"]], ask.get("wish") or {}
        # The wish of a finished picture names the model that drew it, and not the one that enlarges it.
        tool = family["makes"] == "larger"
        main = self.shelf.part(family["variants"][0]["file"]) if tool else self.shelf.get(wish["model"])
        if not main:
            raise Trouble("This model is no longer on the computer.")
        parts, ours = {}, any(variant["file"]["sha256"] == main.get("sha256") for variant in family.get("variants", []))
        for part in family["parts"]:
            if ours and "extra" in part and part["role"].startswith("fast_"):
                continue  # Our version has the four steps in it. This is for somebody's own.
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
            if picture["role"] in ("start", "end", "first"):
                pictures[picture["role"]] = picture["sha"] + ".png"
            elif picture["role"] == "source":
                pictures["source"] = picture["sha"] + (".mp4" if ask["video"] or family.get("takes") == "video" else ".png")
        try:
            avoid = writer.BAD.get(writer.guide(family, main), "") if helps(wish) else ""
            return recipes.build(family["id"], recipes.Job(ask, name(main), parts, loras, pictures, family, whole=main["role"] == "model", text=text, avoid=avoid))
        except recipes.CantMake as e:
            raise Trouble(str(e)) from None

    async def write(self, ask, begin=lambda: None):
        """The wish as its model wants to read it, with the words that start the LoRAs. Somebody's own text, or one that they read and approved, stays as it is."""
        family, wish = self.families[ask["family"]], ask.get("wish") or {}
        if ask.get("graph") or family["makes"] == "larger":
            return None
        if (wish.get("words") or "").strip() or not helps(wish):
            return (wish.get("words") or "").strip() or None
        plain, main = (wish.get("prompt") or "").strip(), self.shelf.get(wish["model"])
        given = {p["role"]: p["sha"] + ".png" for p in ask["pictures"] if p["role"] in ("start", "end")}
        kind = writer.guide(family, main, start="start" in given)
        uses = [(self.shelf.get(use["file"]), float(use["weight"])) for use in wish.get("loras") or []]
        # One that is nearly off would still fill the text with its own things.
        loras = [(await self.lore.of(item), weight) for item, weight in uses if item and abs(weight) >= writer.WEAK]
        if writer.long(plain, kind):
            return writer.start(plain, loras, kind)
        model = self.shelf.part(self.writer)
        if not model:
            return writer.finish("", plain, loras, kind)
        # Ours is described by the guide. Somebody's own version can want other words, and its page says which.
        ours = any(variant["file"]["sha256"] == main.get("sha256") for variant in family.get("variants", []))
        about = {"title": family["title"]} if ours else await self.lore.of(main)
        pictures, said = await asyncio.to_thread(self.look, ask, given)
        what = writer.user(
            plain or "Nothing was written. Look at the picture, and describe what would naturally happen.", loras, (ask["frames"] - 1) / ask["fps"] if ask["video"] else None,
            "wide" if ask["width"] > ask["height"] else "tall" if ask["width"] < ask["height"] else "square", said, about,
        )
        key = hashlib.sha256("\n".join([kind, what, *pictures, str(wish.get("again") or 0)]).encode()).hexdigest()
        if key not in self.written:
            begin()
            await self.comfy.ready()
            graph = recipes.write(name(model), writer.system(kind), what, pictures, int(wish.get("again") or 0))
            _, words = await self.comfy.draw(graph.nodes, lambda *_: None)
            self.written = dict([*self.written.items()][-50:])
            self.written[key] = writer.finish(words[-1] if words else "", plain, loras, kind)
        return self.written[key]

    def look(self, ask, given):
        """The pictures that the writer sees, and what they are."""
        references = [p["sha"] + ".png" for p in ask["pictures"] if p["role"] == "reference"][:3]
        source = next((p["sha"] for p in ask["pictures"] if p["role"] == "source"), None)
        if source and self.video(source).is_file():
            wish = ask.get("wish") or {}
            # Whoever tries one picture out wants to have the same words for the whole piece afterwards.
            some = self.moments(source, float(wish.get("begin") or 0), float(wish.get("length") or 0) if ask["frames"] == 1 else (ask["frames"] - 1) / ask["fps"])
            return some + references, f"{len(some)} pictures from the video in their order" + (
                ", and after them the reference image" if len(references) == 1 else f", and after them {len(references)} reference images" if references else ""
            )
        if ask["video"]:
            if "start" not in given:
                return [], ""
            return ([given["start"], given["end"]], "the first and the last picture of the video") if "end" in given else ([given["start"]], "the first picture of the video")
        if references:
            return references, "the picture to change" + "".join(f", and image {i}" for i in range(2, len(references) + 1))
        return ([given["start"]], "a picture that the new one is drawn over") if "start" in given else ([], "")

    def moments(self, sha, begin, seconds):
        """The beginning, the middle and the end of a part of a video, as small pictures."""
        import av
        from PIL import Image

        wanted, names = [begin, begin + seconds / 2, begin + max(0, seconds - 0.1)], []
        with av.open(str(self.video(sha))) as file:
            for frame, at in film.piece(file, begin):
                if len(names) < 3 and at >= wanted[len(names)] - 0.01:
                    name = f"{sha}-{len(names)}-{round(at * 1000)}.png"
                    image = Image.fromarray(film.upright(frame))
                    image.thumbnail((832, 832))
                    image.save(self.pictures / name, compress_level=1)
                    names.append(name)
                if len(names) == 3:
                    break
        return names

    async def words(self, ask):
        """Only the writing, for somebody who wants to read it first."""
        self.check(ask)
        if self.card.locked():
            raise Trouble("The computer is drawing. Your words are written out when it's their turn.")
        async with self.card:
            self.wake.set()  # The time until it rests begins again.
            return await self.write(ask)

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
                    raise Trouble("This is an HDR video. Graven can't keep its colours yet.")
                if any(s.codec_context.codec.canonical_name not in SOUNDS for s in file.streams.audio[:1]):
                    raise Trouble("Graven can't keep the kind of sound in this video.")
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
            self.task = asyncio.create_task(self.alone(ask))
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

    async def alone(self, ask):
        async with self.card:
            await self.one(ask)

    async def one(self, ask):
        began, now = time.monotonic(), self.now
        mark, last = {"step": None, "began": began}, []

        def set(**values):
            now.update(values, seconds=round(time.monotonic() - began, 1))
            self.changed()

        try:
            # After a crash it gets one more chance, but it must not keep the computer busy for ever.
            ask["tries"] = ask.get("tries", 0) + 1
            self.save()
            if ask["tries"] > 2:
                raise Trouble("The computer ended twice while it made this.")
            try:
                text = await self.write(ask, lambda: set(stage="READING"))
            except Trouble as e:
                # Help is good to have, and no reason to give up.
                print(f"The writer did not work: {e}", flush=True)
                text = None
            set(stage="LOADING", words=text)
            graph = self.prepare(ask, text)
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
                    before, steps = graph.steps.get(data[0], (0, steps))
                    step += before
                    clock = time.monotonic()
                    # The first step of a stage also loads the model, so it says little about the others. Nor does a single slow one.
                    if mark["step"] is None or step <= mark["step"]:
                        last.clear()
                    else:
                        last.append((clock - mark["began"]) / (step - mark["step"]))
                    mark.update(step=step, began=clock)
                    set(stage=graph.stages[data[0]], step=step, steps=steps, stepSeconds=round(statistics.median(last[-5:]), 2) if last else 0.0)

            for more in (2, 1, 0):
                try:
                    files, words = await self.comfy.draw(graph.nodes, tell)
                    break
                except Trouble as e:
                    if not more or not any(h in str(e) for h in HICCUPS):
                        raise
                    print("The graphics card was not ready. Trying again.", flush=True)
            if not files:
                raise Trouble("ComfyUI finished, but made no file.")
            set(stage="SAVING", step=0, steps=0)
            made = await asyncio.get_running_loop().run_in_executor(None, self.put, ask, files[-1], text or (words[-1] if words else None), time.monotonic() - began)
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
            "bytes": to.stat().st_size, "sha256": digest(to), "words": words,
        }
        keep(self.made / f"{ask['id']}.json", made)
        return made


def helps(wish):
    """Whether somebody wants the help. An app that doesn't know about it yet gets it."""
    return wish.get("improve") is not False


def fingerprint(sha):
    """Names of files come from it, so it has to be one."""
    if not SHA.fullmatch(sha):
        raise ValueError("no fingerprint")
    return sha


def digest(path):
    with open(path, "rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def name(item):
    return item["at"].split("/", 1)[1]


def state(ask, stage):
    return {
        "id": ask["id"], "title": ask["title"][:80], "video": ask["video"], "stage": stage, "step": 0, "steps": 0, "seconds": 0.0, "stepSeconds": 0.0,
        "family": ask["family"], "expected": ask.get("expected") or 0.0, "words": None,
    }


def awake(on):
    """Windows must not fall asleep while it works. This asks for it in the same way as a film player, and changes no setting."""
    if sys.platform == "win32":
        import ctypes

        ctypes.windll.kernel32.SetThreadExecutionState(0x80000001 if on else 0x80000000)

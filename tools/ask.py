#!/usr/bin/env python3
"""Talks to a station from a terminal, as the app does: to measure it, and to see what goes wrong.

    tools/ask.py https://name.something.ts.net:4390 now | hello | library | log | update | rest
    tools/ask.py ADDRESS get FAMILY [VARIANT] [--extra ROLE]      download a model of the station's list
    tools/ask.py ADDRESS lora FAMILY maker/name/file.safetensors  download a LoRA from Hugging Face
    tools/ask.py ADDRESS make FAMILY "words" [--quality good] [--seconds 5] [--shape 16:9] [--start a.png] [--out folder] [...]
    tools/ask.py ADDRESS make bernini "words" --video a.mp4 [--begin 2.5] [--seconds 5] [...]   changes a part of a video; needs ffprobe
    tools/ask.py ADDRESS larger photo.png [--quality 4k] [--out folder]   a picture or video in a larger size; needs ffprobe
"""

import argparse
import hashlib
import http.client
import json
import math
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SITE = "https://huggingface.co"


class Station:
    def __init__(self, address):
        self.address = address.rstrip("/")

    def ask(self, method, path, data=None, wait=60, kind="application/json"):
        body = data if data is None or isinstance(data, bytes) else json.dumps(data).encode()
        request = urllib.request.Request(self.address + path, body, {"X-Hexposure": "1", "Content-Type": kind}, method=method)
        try:
            return urllib.request.urlopen(request, timeout=wait)
        except urllib.error.HTTPError as e:
            sys.exit(f"{method} {path}: {e.code} {e.read().decode()[:500]}")

    def json(self, path):
        with self.ask("GET", path) as reply:
            return json.load(reply)

    def follow(self):
        """What the computer does, for as long as somebody listens. It goes on working when the line breaks, so this asks again."""
        lost = 0
        while True:
            try:
                with self.ask("GET", "/v1/follow?from=terminal") as reply:
                    for line in reply:
                        if line.strip():
                            lost = 0
                            yield json.loads(line)
            except (OSError, http.client.HTTPException):
                pass
            lost += 1
            if lost > 30:
                sys.exit("The computer doesn't answer.")
            time.sleep(5)


def part(family, file, title, kind, role):
    url = f"{SITE}/{file['repo']}/resolve/{file['rev']}/{urllib.parse.quote(file['path'])}"
    name = file["repo"].replace("/", "_") + "/" + file["path"].split("/")[-1]
    item = {"file": name, "title": title, "kind": kind, "role": role, "family": family["id"] if kind in ("MODEL", "UPSCALER") else None, "size": file["size"], "sha256": file["sha256"], "page": f"{SITE}/{file['repo']}"}
    return {"url": url, "size": file["size"], "sha256": file["sha256"], "site": "HUGGING_FACE", "item": item}


def get(station, family, args):
    variant = next((v for v in family["variants"] if args.variant in (None, v["id"])), None) or sys.exit("no such variant")
    if args.variant is None:
        memory = station.json("/v1/hello")["vram"] / 1e9
        variant = next((v for v in family["variants"] if memory >= v.get("ram", 0)), family["variants"][-1])
    here = {i.get("sha256") for i in station.json("/v1/library")}
    tool = family["makes"] == "larger"
    want = [part(family, variant["file"], family["title"] + (", " + variant["title"] if len(family["variants"]) > 1 else ""), "UPSCALER" if tool else "MODEL", "diffusion")]
    want += [part(family, p["file"], f"{p['title']} · {family['title']}", "PART", p["role"]) for p in family["parts"] if "extra" not in p or p["role"] in args.extra]
    want = [w for w in want if w["sha256"] not in here]
    print(f"{len(want)} files, {sum(w['size'] for w in want) / 1e9:.1f} GB")
    fetch(station, want)


def lora(station, family, args):
    maker, name, path = args.address_of_file.split("/", 2)
    repo = f"{maker}/{name}"
    with urllib.request.urlopen(urllib.request.Request(f"{SITE}/api/models/{repo}?blobs=true", headers={"User-Agent": "hexposure"})) as reply:
        about = json.load(reply)
    file = next((f for f in about["siblings"] if f["rfilename"] == path), None) or sys.exit("no such file there")
    want = part(family, {"repo": repo, "rev": about["sha"], "path": path, "size": file["size"], "sha256": file["lfs"]["sha256"]}, Path(path).name, "LORA", "lora")
    want["item"]["family"] = family["id"]
    fetch(station, [want])


def fetch(station, want):
    if want:
        station.ask("POST", "/v1/downloads", {"items": want, "keys": {}}).close()
    last, mine = 0, {w["item"]["file"] for w in want}
    for state in station.follow():
        loads = [d for d in state["downloads"] if d["item"]["file"] in mine]
        if not loads:
            return print("all here,", round(state["free"] / 1e9), "GB free")
        if all(d["progress"] in ("FAILED", "PAUSED") for d in loads):
            sys.exit("\n".join(f"{d['item']['title']}: {d.get('error')}" for d in loads))
        if time.time() - last > 15:
            last = time.time()
            print(f"{sum(d['size'] - d['bytes'] for d in loads) / 1e9:.1f} GB left, {sum(d['speed'] for d in loads) / 1e6:.0f} MB/s, {loads[0]['progress']} {loads[0]['item']['title']}", flush=True)


def now(station):
    state = next(station.follow())
    job = state["now"]
    print(f"{job['stage']} {job['family']}, {job['seconds']:.0f} s" if job else "nothing to do", f"· {len(state['waiting'])} waiting · {state['free'] / 1e9:.1f} GB free")
    for d in state["downloads"]:
        print(f"{d['progress']} {d['item']['title']}, {d['bytes'] / 1e9:.2f} of {d['size'] / 1e9:.2f} GB, {d['speed'] / 1e6:.0f} MB/s {d.get('error') or ''}")


def make(station, family, args):
    library = station.json("/v1/library")
    models = [i for i in library if i.get("family") == family["id"] and i["kind"] == "MODEL"]
    model = next((i for i in models if args.model in (None, i["title"], i["file"])), None) or sys.exit("this model is not on the computer")
    quality = next(q for q in family["qualities"] if q["id"] == args.quality)
    wide, high = map(int, args.shape.split(":"))
    step, ratio = family["recipe"]["sizeStep"], wide / high
    width, height = (max(step, round(v / step) * step) for v in (math.sqrt(quality["pixels"] * ratio), math.sqrt(quality["pixels"] / ratio)))
    cut = None
    if args.size:
        cut = dict(zip(("width", "height"), map(int, args.size.split("x"))))
        width, height = (math.ceil(side / step) * step for side in cut.values())
    fps, video = family["recipe"].get("fps", 24), family["makes"] == "video"
    frames = round(args.seconds * fps / family["recipe"]["frameStep"]) * family["recipe"]["frameStep"] + 1 if video else 1
    wish_more = {}
    if args.video:
        about = look(args.video)
        width, height, fps, video = about["width"], about["height"], about["fps"], True
        frames, wish_more = min(round(args.seconds * fps), about["frames"] - round(args.begin * fps)), {"begin": args.begin}
    pictures = [give(station, "source", args.video, "videos")] if args.video else []
    pictures += [give(station, role, path) for role, path in [("start", args.start), ("end", args.end), *(("reference", r) for r in args.reference)] if path]
    loras = []
    for one in args.lora:
        name, _, weight = one.partition("=")
        item = next(i for i in library if i["kind"] == "LORA" and name.lower() in (i["title"] + i["file"]).lower())
        loras.append({"file": item["file"], "title": item["title"], "weight": float(weight or 1)})
    graph = json.loads(Path(args.graph).read_text()) if args.graph else None
    wish = {"family": family["id"], "model": model["file"], "prompt": args.words, "negative": args.negative, "quality": quality["id"], "seed": args.seed, "steps": args.steps, "loras": loras, "improve": args.improve, **wish_more}
    job = {
        "title": args.words[:60], "video": video, "width": width, "height": height, "frames": frames, "fps": fps, "family": family["id"], "model": model["title"],
        "pictures": pictures, "wish": wish, **({"graph": graph} if graph else {}), **({"cut": cut} if cut else {}),
    }
    if args.only_words:
        with station.ask("POST", "/v1/words", {"id": "words", "from": "terminal", "expected": 0, **job}, wait=180) as reply:
            return print(json.load(reply)["words"])
    send(station, args, job)


def look(path):
    said = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=width,height,nb_frames,avg_frame_rate", "-of", "json", path], capture_output=True, text=True, check=True).stdout
    about = json.loads(said)["streams"][0]
    up, down = map(int, about["avg_frame_rate"].split("/"))
    return {"width": about["width"], "height": about["height"], "frames": int(about.get("nb_frames") or 1), "fps": round(up / down) if down else 24}


def larger(station, catalogue, args):
    about, video = look(args.source), Path(args.source).suffix.lower() not in (".png", ".jpg", ".jpeg", ".webp")
    family = next(t for t in catalogue["tools"] if t["takes"] == ("video" if video else "picture"))
    quality = next(q for q in family["qualities"] if q["id"] == args.quality)
    much = math.sqrt(quality["pixels"] / (about["width"] * about["height"]))
    width, height = (round(about[side] * much / 2) * 2 for side in ("width", "height"))
    send(station, args, {
        "title": Path(args.source).name, "video": video, "width": width, "height": height, "frames": about["frames"] if video else 1, "fps": about["fps"] if video else 24,
        "family": family["id"], "model": family["title"], "pictures": [give(station, "source", args.source, "videos" if video else "pictures")], "wish": None,
    })


def give(station, role, path, kind="pictures"):
    data = Path(path).read_bytes()
    sha = hashlib.sha256(data).hexdigest()
    if not station.json(f"/v1/{kind}/{sha}")["here"]:
        station.ask("PUT", f"/v1/{kind}/{sha}", data, kind="application/octet-stream", wait=600).close()
    return {"role": role, "sha": sha}


def send(station, args, job):
    """Sends a job, tells how it goes on, and brings the result."""
    number, began, stage = time.strftime("%Y%m%d-%H%M%S-000"), time.time(), None
    station.ask("POST", "/v1/jobs", {"id": number, "from": "terminal", "expected": 0, **job}).close()
    print(f"{job['model']}, {job['width']} x {job['height']}, {job['frames']} pictures", flush=True)
    for state in station.follow():
        now = state["now"]
        # When another job waits, it takes the place of this one at once.
        if any(m["id"] == number for m in state["ready"]):
            break
        if not now or now["id"] != number:
            continue
        here = (now["stage"], now["step"] if args.steps_too else None)
        if here != stage:
            stage = here
            print(f"{now['seconds']:7.1f} s  {now['stage']} {now['step'] or ''}{'/' + str(now['steps']) if now['steps'] else ''} {now['stepSeconds'] or ''}", flush=True)
        if now["stage"] in ("FAILED", "STOPPED"):
            sys.exit(now.get("error") or "stopped")
    made = next(m for m in state["ready"] if m["id"] == number)
    folder = Path(args.out)
    folder.mkdir(parents=True, exist_ok=True)
    with station.ask("GET", f"/v1/made/{number}/file", wait=300) as reply:
        (folder / made["file"]).write_bytes(reply.read())
    station.ask("POST", f"/v1/made/{number}/got", {}).close()
    print(json.dumps({k: made[k] for k in ("width", "height", "frames", "fps", "sound", "seconds", "bytes", "words")}, ensure_ascii=False))
    print(f"{folder / made['file']}, {time.time() - began:.1f} s with the way back")


def main():
    ask = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ask.add_argument("address")
    what = ask.add_subparsers(dest="what", required=True)
    for name in ("now", "hello", "library", "log", "update", "rest"):
        what.add_parser(name)
    one = what.add_parser("get")
    one.add_argument("family")
    one.add_argument("variant", nargs="?")
    one.add_argument("--extra", action="append", default=[])
    one = what.add_parser("lora")
    one.add_argument("family")
    one.add_argument("address_of_file")
    one = what.add_parser("make")
    one.add_argument("family")
    one.add_argument("words")
    for name, value in (("quality", "good"), ("shape", "16:9"), ("negative", ""), ("out", "out/station"), ("model", None), ("start", None), ("end", None), ("graph", None), ("video", None), ("size", None)):
        one.add_argument("--" + name, default=value)
    for name, value in (("seconds", 5), ("seed", 7), ("steps", None)):
        one.add_argument("--" + name, type=int, default=value)
    one.add_argument("--begin", type=float, default=0.0, help="from which second of the video on")
    one.add_argument("--reference", action="append", default=[])
    one.add_argument("--lora", action="append", default=[], metavar="NAME=WEIGHT")
    one.add_argument("--only-words", action="store_true", help="show what the model would read, and draw nothing")
    one.add_argument("--plain", dest="improve", action="store_false", help="draw from exactly these words")
    one.add_argument("--steps-too", action="store_true", help="a line for each step")
    one = what.add_parser("larger")
    one.add_argument("source")
    for name, value in (("quality", "4k"), ("out", "out/station")):
        one.add_argument("--" + name, default=value)
    one.add_argument("--steps-too", action="store_true", help="a line for each step")
    args = ask.parse_args()
    station = Station(args.address)
    if args.what in ("hello", "library"):
        print(json.dumps(station.json("/v1/" + args.what), indent=1, ensure_ascii=False))
    elif args.what == "now":
        now(station)
    elif args.what == "log":
        print(station.ask("GET", "/v1/log").read().decode())
    elif args.what in ("update", "rest"):
        print(station.ask("POST", "/v1/" + args.what, {}).status)
    else:
        catalogue = station.json("/v1/catalogue")
        if args.what == "larger":
            return larger(station, catalogue, args)
        family = next((f for f in catalogue["families"] + catalogue.get("tools", []) + catalogue.get("trials", []) if f["id"] == args.family), None) or sys.exit("the station doesn't know this family")
        {"get": get, "lora": lora, "make": make}[args.what](station, family, args)


if __name__ == "__main__":
    main()

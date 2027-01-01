#!/usr/bin/env python3
"""Fills in the version, size and SHA-256 of every file in catalogue.json from Hugging Face.

    python3 tools/catalogue.py          check, and say what changed
    python3 tools/catalogue.py --write  write the answers into the file

The version pins a file: when somebody replaces it later, the app still gets the one that was checked."""
import json, pathlib, sys, urllib.request

PATH = pathlib.Path(__file__).parent.parent / "core/src/main/resources/catalogue.json"


def get(url):
    request = urllib.request.Request(url, headers={"User-Agent": "hexposure"})
    return json.load(urllib.request.urlopen(request, timeout=60))


def files(data):
    for family in data["families"]:
        for entry in family.get("variants", []) + family.get("parts", []):
            yield entry["file"]
    for entry in data["upscalers"]:
        yield entry["file"]


def main():
    data = json.loads(PATH.read_text())
    seen, bad = {}, 0
    for file in files(data):
        repo = file["repo"]
        if repo not in seen:
            info = get(f"https://huggingface.co/api/models/{repo}")
            tree = get(f"https://huggingface.co/api/models/{repo}/tree/{info['sha']}?recursive=true")
            seen[repo] = info, {x["path"]: x for x in tree if x["type"] == "file"}
        info, tree = seen[repo]
        found = tree.get(file["path"])
        if not found:
            print("MISSING", repo, file["path"]); bad += 1
            continue
        new = {"rev": info["sha"], "size": found["size"], "sha256": found["lfs"]["oid"], "gated": bool(info.get("gated"))}
        if file.get("sha256") not in (None, new["sha256"]):
            print("CHANGED", repo, file["path"]); bad += 1
        file.update(new)
        print(f"{new['size'] / 1e9:6.2f} GB  {'gated ' if new['gated'] else ''}{repo} {file['path']}")
    if "--write" in sys.argv:
        PATH.write_text(compact(data) + "\n")
    return 1 if bad else 0


def compact(value, depth=0):
    """JSON with one line for every small object, so that a change is easy to read."""
    line = json.dumps(value, ensure_ascii=False)
    if not isinstance(value, (dict, list)) or len(line) < 150 and depth > 2:
        return line
    pad, end = " " * (depth + 1), " " * depth
    if isinstance(value, list):
        return "[\n" + ",\n".join(pad + compact(v, depth + 1) for v in value) + "\n" + end + "]"
    return "{\n" + ",\n".join(f"{pad}{json.dumps(k)}: {compact(v, depth + 1)}" for k, v in value.items()) + "\n" + end + "}"


sys.exit(main())

"""Writes core/src/test/resources/writing.json: what writer.py makes of these examples. The app's own version has to make the same of them."""

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import writer  # noqa: E402

FILE = Path(__file__).resolve().parents[2] / "core/src/test/resources/writing.json"
INK = {"title": "Ink", "words": ["inkdraw", "ink wash, grey"], "tags": ["style", "ink"], "about": "Use it at 0.7.", "examples": ["a dog, inkdraw", "b", "c"]}
FILM = {"title": "Film grain", "words": ["35mm film grain"]}
TOLD = [
    {"wish": " a cat ", "loras": [[INK, 0.7], [FILM, 1.0]], "seconds": 5.0, "shape": "3:4", "pictures": "the first picture", "model": {"title": "My Mix", "about": "Short sentences.", "words": ["x", "y"]}},
    {"wish": "a cat", "loras": [], "seconds": None, "shape": None, "pictures": "", "model": None},
    {"wish": "en kat på et tag", "loras": [[FILM, -0.25]], "seconds": 2.04, "shape": "16:9", "pictures": "", "model": {"title": "LTX"}},
]
SAID = [
    ("A red bus waits.", "bus", "picture", []), ('"A red bus waits."', "bus", "picture", []), ("**Prompt:** A red bus waits.", "bus", "picture", []), ("<think>a bus?</think>\nA red bus waits.", "bus", "picture", []),
    ("```text\nA red bus waits.\n```", "bus", "picture", []), ("", "a red bus in the rain", "picture", []), ("I'm sorry, I can't help with that.", "a red bus in the rain", "picture", []),
    ("A small shop with a sign above the door.", 'a shop with a sign "OPEN"', "picture", []), ("shop, sign, street", 'a shop with a sign "OPEN"', "sdxl", []), ("A tram in the snow.", "tram", "picture", [[FILM, 0.8]]),
    ("A tram in the snow, 35MM Film grain.", "tram", "picture", [[FILM, 0.8], [INK, 1.0]]), ("tram, snow, night, daylight, tram", "tram", "tags", [[FILM, 0.8]]), ("A red fox asleep\nfox, sleeping,\nsnow", "fox", "tags", []),
    ("fox, outdoors, white background", "a fox on a white background", "pony", []), (" ".join(f"A tram waits at stop {n}." for n in range(200)), "tram", "edit-picture", []), (" ".join(f"stop {n}" for n in range(300)), "tram", "sdxl", []),
    ("A fox sleeps in the snow. Around it are glowing" + " mushrooms, glowing" * 40, "a fox", "picture", []), ("fox, snow, " + "night, tree, " * 30, "a fox", "sdxl", []), ("very " * 50, "a fox in the snow", "picture", []),
    ("A tram <lora:film:0.8> in the snow.", "tram", "picture", [[FILM, 0.0]]), ("Eine rote Füchsin schläft im Schnee, müde.", "Füchsin", "tags", [[{"title": "Müde", "words": ["müde"]}, 1.0]]),
]


def made():
    return {
        "told": [{**case, "text": writer.user(case["wish"], [tuple(l) for l in case["loras"]], case["seconds"], case["shape"], case["pictures"], case["model"])} for case in TOLD],
        "said": [{"said": said, "wish": wish, "guide": guide, "loras": loras, "text": writer.finish(said, wish, [tuple(l) for l in loras], guide)} for said, wish, guide, loras in SAID],
    }


if __name__ == "__main__":
    FILE.write_text(json.dumps(made(), ensure_ascii=False, indent=1) + "\n", encoding="utf-8")

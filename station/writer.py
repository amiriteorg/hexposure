"""Turns a short wish into the description that a model understands best.

Each model was trained on texts of its own kind: LTX-2.5 on long paragraphs, Illustrious on lists of tags, Bernini on
"change this, keep the rest". The folder `guides` has a page for each kind, made from what the models' makers say. A language
model on this computer gets that page, the wish, the pictures and what is known about the LoRAs in use. What it writes is
checked here, because a small model forgets things: the words that start a LoRA, or a text in quotation marks.
"""

import json
import re
from pathlib import Path

GUIDES = Path(__file__).resolve().parent / "guides"
LISTS = ("tags", "pony", "sdxl")  # These read short parts with commas between them.
# What a list may not hold as well when it holds the first. Small models write both.
AGAINST = {"outdoors": ("simple background", "white background", "grey background", "black background"), "night": ("day", "daylight", "sunlight")}
WEAK = 0.2  # A LoRA below this changes too little to be written about.
MOST = {"tags": 700, "pony": 800, "sdxl": 500, "edit-video": 1600, "edit-picture": 900, "ltx": 2400, "ltx-picture": 2400}
# Letters after which a wish says everything itself. Somebody took care with it, or copied it from the page of a LoRA, and it stays as it is.
LONG = {"tags": 180, "pony": 200, "sdxl": 220, "edit-picture": 220, "edit-video": 400, "picture": 420, "wan": 420, "wan-picture": 360, "ltx": 650, "ltx-picture": 500}
# The words for good drawings that these models know from their training, and what to keep away from when nobody says so.
GOOD = {"tags": "masterpiece, best quality", "pony": "score_9, score_8_up, score_7_up, score_6_up, score_5_up, score_4_up"}
BAD = {
    "tags": "worst quality, bad quality, low quality, lowres, bad anatomy, bad hands, extra digits, signature, watermark, username",
    "pony": "score_6, score_5, score_4, signature, watermark", "sdxl": "low quality, blurry, deformed hands, extra fingers, text, watermark",
}
# What tells that it talks about the task instead of doing it.
TALK = re.compile(r"^(i('m| am) (sorry|unable|not able)|i (can('|no)t|won't)|as an ai|sorry|unfortunately)", re.I)
LABEL = re.compile(r"^\W*(here('s| is)[^:\n]{0,80}|(final |rewritten |enhanced |video |image |edit(ing)? )*(prompt|description|caption|instruction|output))\W*:\W*", re.I)
STUCK = re.compile(r"(?<!\w)((?:[\w'’-]+[\s,.;]+){1,12}?)\1{3}", re.I)
QUOTED = re.compile(r'"([^"\n]{1,200})"|“([^”\n]{1,200})”')


def guide(family, model=None, start=False):
    """Which page fits. SDXL has children that read very different things, and their names say whose they are."""
    name = family.get("guide", "picture")
    if name == "sdxl" and model:
        known = " ".join(str(model.get(k) or "") for k in ("base", "title", "file")).lower()
        name = "pony" if "pony" in known else "tags" if re.search("illustri|noob|anim|wai", known) else "sdxl"
    return f"{name}-picture" if start and (GUIDES / f"{name}-picture.md").exists() else name


def system(name):
    """The page for this kind, and what is true for all of them."""
    return "\n\n".join((GUIDES / f"{page}.md").read_text(encoding="utf-8").strip() for page in (name, "all"))


def long(wish, name):
    return len(wish) >= LONG.get(name, 420)


def user(wish, loras=(), seconds=None, shape=None, pictures="", model=None):
    """What the person wants, and with what. `loras` are pairs of what is known about a LoRA and its weight, and `model` is the same about the model."""
    lines = []
    if model:
        lines.append(f"MODEL: {model['title']}")
        if model.get("words"):
            lines.append("  Words it knows: " + " | ".join(model["words"][:6]))
        if model.get("about"):
            lines.append("  Its page says: " + model["about"])
    lines.append(f"WISH: {wish.strip()}")
    if seconds:
        lines.append(f"LENGTH: {seconds:g} seconds")
    if shape:
        lines.append(f"SHAPE: {shape}")
    if pictures:
        lines.append(f"PICTURES: {pictures}")
    for number, (know, weight) in enumerate(loras, 1):
        lines.append(f"ADD-ON {number}: {know['title']}, strength {weight:g}")
        if know.get("words"):
            lines.append("  Words that start it: " + " | ".join(know["words"][:12]))
        if know.get("tags"):
            lines.append("  It is about: " + ", ".join(know["tags"][:8]))
        if know.get("about"):
            lines.append("  Its page says: " + know["about"])
        for example in know.get("examples", [])[:2]:
            lines.append("  Somebody wrote for it: " + example)
    if loras:  # After pages of other things, a small model has forgotten what it was about.
        lines.append(f"Now write for this, and for nothing else: {wish.strip()}")
    return "\n".join(lines)


def finish(text, wish, loras=(), name="picture"):
    """What may go to the drawing model, whatever the language model wrote. Without a usable text it is the wish itself."""
    text, wish = whole(clean(text, name in LISTS)), wish.strip()
    if len(text) < min(12, len(wish)) or TALK.match(text):
        text = wish
    if name in LISTS:
        text = agree(text, wish)
    lost = [a or b for a, b in QUOTED.findall(wish) if (a or b).lower() not in text.lower()]
    if lost:  # Letters that shall stand in the picture have to be right.
        text = f"{wish.rstrip('.')}{', ' if name in LISTS else '. '}{text}"
    text = start(cut(text, MOST.get(name, 1800)), loras, name)
    return f"{GOOD[name]}, {text}" if name in GOOD and not has(text, GOOD[name].split(", ")[0]) else text


def clean(text, listed=False):
    text = re.sub(r"<think>.*?</think>", "", text or "", flags=re.S).strip()
    if fenced := re.search(r"```\w*\n(.*?)```", text, re.S):
        text = fenced[1].strip()
    if text.startswith("{"):
        try:
            text = next(v for v in json.loads(text).values() if isinstance(v, str))
        except (ValueError, StopIteration):
            pass
    text = LABEL.sub("", text, count=1)
    text = re.sub(r"<lora:[^>]*>", "", text)
    text = re.sub(r"[*_#`]{2,}", "", text)
    if listed:
        text = re.sub(r"(?<=[^\s,])[ \t]*\n\s*", ", ", text.strip())
    text = re.sub(r"\s+", " ", text).strip()
    if len(text) > 1 and (text[0], text[-1]) in (('"', '"'), ("“", "”"), ("'", "'")) and text.count(text[0]) <= 2:
        text = text[1:-1].strip()
    return text


def whole(text):
    """Small models can get stuck and say the same few words without end. What stands before that is kept, to the end of its last sentence or tag."""
    stuck = STUCK.search(text)
    if not stuck:
        return text
    before = text[: stuck.start()]
    return before[: max(before.rfind(". ") + 1, before.rfind(", "), 0)].rstrip(" ,")


def agree(text, wish):
    """A list without doubles, and without parts that say the opposite of another one. What the wish itself says always stays."""
    parts = list(dict.fromkeys(p.strip() for p in text.split(",") if p.strip()))
    low = {p.lower() for p in parts}
    out = {no for yes, nos in AGAINST.items() if yes in low for no in nos if not has(wish, no)}
    return ", ".join(p for p in parts if p.lower() not in out)


def cut(text, most):
    """At the end of a sentence or a tag, because half of one says something else."""
    if len(text) <= most:
        return text
    short = text[:most]
    end = max(short.rfind(". ") + 1, short.rfind(", "))
    return short[: end if end > most // 2 else short.rfind(" ")].rstrip(" ,")


def start(text, loras, name="picture"):
    """Each LoRA with words that start it needs one of them. They often name different looks, so one is enough, and it is the first."""
    # Some makers list a whole description as one "word". Its first part is the one that counts.
    missing = [know["words"][0].split(",")[0].strip() for know, weight in loras if weight > 0 and know.get("words") and not any(has(text, w.split(",")[0]) for w in know["words"])]
    if not missing:
        return text
    words = ", ".join(missing)
    return f"{words}, {text}" if name in LISTS else f"{words}. {text}"


def has(text, words):
    """Whether the words are there, whatever the case and the spaces."""
    flat = [" ".join(re.findall(r"\w+", t.lower())) for t in (text, words)]
    return bool(flat[1]) and f" {flat[1]} " in f" {flat[0]} "

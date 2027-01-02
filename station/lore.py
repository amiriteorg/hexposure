"""What is known about a LoRA: the words that start it, what its maker writes about it, and how others describe pictures for it.

Civitai knows a file by its fingerprint, and Hugging Face has the maker's page. Only the site that a file came from is asked.
Many files also say inside how they were trained. All of it is text from strangers: it is shown to the writing model as
information, cut short, and never run.
"""

import asyncio
import html
import json
import re
import time
from collections import Counter
from urllib.parse import urlsplit

import aiohttp

from shelf import SITES, header, kept, keep

AGAIN = 7 * 86400  # Seconds until a site is asked again that had no answer.
WAY = 2  # Goes up when a page is read in another way. What was written down before is asked for again then.
ABOUT, EXAMPLE = 1000, 400
# Makers write <sks> and mean exactly that. Only these are parts of a web page.
PARTS = "a|abbr|b|big|blockquote|br|button|center|code|dd|details|div|dl|dt|em|figcaption|figure|font|footer|gallery|h[1-6]|head|header|hr|html|i|iframe|img|input|ins|kbd|label|li|link|lora|main|mark|meta|nav|ol|p|picture|pre|s|section|small|source|span|strike|strong|style|sub|summary|sup|svg|path|table|tbody|td|tfoot|th|thead|tr|u|ul|video"
PART = re.compile(rf"</?({PARTS})(\s[^>]*|:[^>]*)?/?>", re.I)
# The part of a page that says how to write for it, and what in a page is a program and not a text.
HOW = re.compile(r"^(?!.*(negative|enhance)).{0,40}(prompt|trigger|how to (use|write)|usage|instruction).{0,60}$", re.I | re.M)
# "Trigger word: `inkdraw`", and a made-up word between angle brackets that the examples repeat.
CALLED = re.compile(r"trigger(?:ed|ing|s)?\b[^\n`\"“]{0,60}[`\"“]([^`\"”\n]{2,80})[`\"”]|[`\"“]([^`\"”\n]{2,80})[`\"”][^\n`\"“.]{0,40}\btrigger", re.I)
TOKEN = re.compile(r"<(?!/)[a-z]{2,12}>", re.I)
PROGRAM = re.compile(r"\b(import|pip|def|class|return|git|wget|curl|huggingface-cli|hf download|python|torch|npm)\b|[{};=]|\\$", re.M)


class Lore:
    def __init__(self, home, shelf, keys=lambda site: None, sites=SITES, scheme="https"):
        self.list, self.shelf, self.keys, self.sites, self.scheme = home / "lore.json", shelf, keys, sites, scheme
        self.all = kept(self.list, {})

    async def of(self, item, wait=12):
        """What is known, and asks for it when nothing is there yet. A site that doesn't answer never stops a drawing."""
        know = self.all.get(item.get("sha256") or item["file"])
        if know is None or know.get("way") != WAY or not know["asked"] and time.time() - know["time"] > AGAIN:
            try:
                know = await asyncio.wait_for(self.ask(item), wait)
            except (aiohttp.ClientError, asyncio.TimeoutError, OSError, ValueError, KeyError, TypeError, AttributeError):
                know = {**(know or self.inside(item)), "asked": False, "time": time.time()}
            know["way"] = WAY
            self.all[item.get("sha256") or item["file"]] = know
            keep(self.list, self.all)
        words = [w for w in item.get("triggers") or [] if w.strip()] or know.get("words") or []
        more = {} if item.get("adult") or know.get("adult") else {k: know[k] for k in ("about", "tags", "examples") if know.get(k)}
        return {"title": item["title"], "words": tidy(words), **more}

    async def ask(self, item):
        page = urlsplit(item.get("page") or "")
        site = self.sites.get(page.hostname)
        found = {}
        async with aiohttp.ClientSession(headers={"User-Agent": "graven"}, timeout=aiohttp.ClientTimeout(total=10)) as web:
            if site == "civitai" and item.get("sha256"):
                found = await self.civitai(web, page.netloc, item["sha256"])
            elif site == "huggingface":
                found = await self.hugging_face(web, page.netloc, "/".join(page.path.strip("/").split("/")[:2]), item["file"].split("/")[-1])
        inside = self.inside(item)
        return {"asked": True, "time": time.time(), **inside, **{k: v for k, v in found.items() if v}}

    async def get(self, web, host, path, kind="json"):
        key = self.keys(self.sites[host.split(":")[0]])
        async with web.get(f"{self.scheme}://{host}{path}", headers={"Authorization": f"Bearer {key}"} if key else {}) as reply:
            if reply.status == 404:
                return {} if kind == "json" else ""
            reply.raise_for_status()
            return await reply.json(content_type=None) if kind == "json" else await reply.text()

    async def civitai(self, web, host, sha):
        version = await self.get(web, host, f"/api/v1/model-versions/by-hash/{sha}")
        if not version:
            return {}
        model = await self.get(web, host, f"/api/v1/models/{int(version['modelId'])}")
        # Only from pictures that the site marks as fit for everybody.
        examples = [(i.get("meta") or {}).get("prompt") for i in version.get("images") or [] if i.get("nsfwLevel") == 1 and not i.get("minor") and not i.get("poi")]
        return {
            "words": [w for w in version.get("trainedWords") or [] if isinstance(w, str)],
            "about": plain(f"{version.get('description') or ''} {model.get('description') or ''}", ABOUT), "adult": bool(model.get("nsfw")),
            "tags": [t for t in model.get("tags") or [] if isinstance(t, str)][:8],
            "examples": [plain(e, EXAMPLE) for e in examples if e][:3],
        }

    async def hugging_face(self, web, host, repo, name):
        about = await self.get(web, host, f"/api/models/{repo}")
        card = about.get("cardData") or {}
        text = await self.get(web, host, f"/{repo}/raw/main/README.md", "text")
        text = re.sub(r"\A---\n.*?\n---\n", "", text, flags=re.S)
        # A page can hold many LoRAs. What stands around the file's own name is about this one.
        at = text.find(name.rsplit(".", 1)[0])
        text = text[max(0, at - 300):] if at > 1500 else text
        shown = [w.get("text") for w in card.get("widget") or [] if isinstance(w, dict)]
        return {
            "words": [card["instance_prompt"]] if isinstance(card.get("instance_prompt"), str) else called(text), "about": plain(text, ABOUT),
            "tags": [t for t in card.get("tags") or [] if isinstance(t, str) and len(t) < 30][:8] if isinstance(card.get("tags"), list) else [],
            "adult": "not-for-all-audiences" in (about.get("tags") or []), "examples": [plain(e, EXAMPLE) for e in shown if isinstance(e, str)][:3],
        }

    def inside(self, item):
        """What the training program wrote into the file."""
        try:
            notes = header(self.shelf.models / item["at"]).get("__metadata__") or {}
        except (OSError, ValueError, KeyError):
            return {}
        said = notes.get("modelspec.trigger_phrase") or notes.get("trigger_phrase")
        if said:
            return {"words": [str(said)]}
        try:
            folders = json.loads(notes["ss_tag_frequency"]).values()
        except (KeyError, ValueError, AttributeError):
            return {}
        count = Counter()
        for tags in folders:
            count.update({k.strip(): v for k, v in tags.items() if k.strip()} if isinstance(tags, dict) else {})
        # The word that starts it stands with every picture. Words that everybody uses don't start anything.
        most = max(count.values(), default=0)
        return {"words": [w for w, n in count.most_common(3) if n >= most * 0.95 and len(w) < 60 and not re.fullmatch(r"(1|2)?(girl|boy|man|woman)s?|solo|photo|video", w, re.I)][:1]} if most > 4 else {}


def plain(text, most):
    """A page without its marks, pictures and addresses. What it says about writing for it comes first when there isn't room for everything."""
    text = re.sub(r"<(script|style)\b.*?</\1>|<!--.*?-->|!\[[^\]]*\]\([^)]*\)", " ", text, flags=re.S | re.I)
    # A form for the text often stands in such a block, and so do programs.
    text = re.sub(r"```\w*\n?(.*?)```", lambda m: " " if PROGRAM.search(m[1]) else f"\n{m[1][:400]}\n", text, flags=re.S)
    how, short = HOW.search(text), lambda part: " ".join(bare(part).split())
    whole = short(text)
    if len(whole) <= most or not how:
        return ended(whole, most)
    return f"{ended(short(text[:how.start()]), most * 2 // 5)} … {ended(short(text[how.start():]), most * 3 // 5)}".strip(" …")


def called(text):
    """The words that start it, from a page that only says so in a sentence."""
    tokens = Counter(t for t in TOKEN.findall(text) if not PART.fullmatch(t))
    found = [next(filter(None, pair)).strip() for pair in CALLED.findall(text)][:3]
    return [t for t, n in tokens.most_common(1) if n > 1] + [w for w in found if not TOKEN.search(w)]


def bare(text):
    text = re.sub(r"\[([^\]]*)\]\([^)]*\)", r"\1", text)
    text = html.unescape(PART.sub(" ", text))
    return re.sub(r"https?://\S+|^[\s|:-]+$|[#*|`\u2500-\u257f\u25a0-\u25ff]+|^\s*>+", " ", text, flags=re.M)


def ended(text, most):
    return text if len(text) <= most else text[:most].rsplit(" ", 1)[0]


def tidy(words):
    """Sites list words in many ways: each alone, all in one line, or with a weight and the name of the file."""
    out = []
    for one in words:
        one = re.sub(r"<lora:[^>]*>|[()]|:\d+(\.\d+)?", "", str(one))
        one = PART.sub("", one).strip(" ,.")
        if one and one.lower() not in (o.lower() for o in out):
            out.append(one[:160])
    return out[:12]

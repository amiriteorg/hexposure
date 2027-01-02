"""The whole station with a stand-in for ComfyUI and one for the sites with models. Nothing here uses the network."""

import asyncio
import hashlib
import io
import json
import struct
import sys
import tempfile
import unittest
from unittest.mock import patch
from pathlib import Path

import aiohttp
from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer, unused_port

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))

import recipes  # noqa: E402
import shelf  # noqa: E402
import station as program  # noqa: E402

OWNER = {"Tailscale-User-Login": "Owner@example.com", "X-Hexposure": "1"}
FAKE = HERE / "fake_comfy.py"


def safetensors(size=1000, name="a.weight"):
    table = json.dumps({name: {"dtype": "U8", "shape": [size], "data_offsets": [0, size]}}).encode()
    return struct.pack("<Q", len(table)) + table + bytes(i * 7 % 251 for i in range(size))


def png():
    from PIL import Image

    out = io.BytesIO()
    Image.new("RGB", (64, 48), (200, 120, 40)).save(out, "PNG")
    return out.getvalue()


def film(sound="aac", mark=None):
    """A short video as a phone would send it."""
    import av
    import numpy as np

    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / ("a.mp4" if sound == "aac" else "a.mkv")
        with av.open(str(path), "w") as file:
            stream, voice = file.add_stream("libx264", rate=10), file.add_stream(sound, rate=48000, layout="mono")
            coder = stream.codec_context
            coder.width, coder.height, coder.pix_fmt = 64, 48, "yuv420p"
            if mark:
                coder.color_trc = mark
            for _ in range(5):
                file.mux(stream.encode(av.VideoFrame.from_ndarray(np.full((48, 64, 3), 90, np.uint8), format="rgb24")))
            quiet = av.AudioFrame.from_ndarray(np.zeros((1, 4800), np.float32 if sound == "aac" else np.int16), format="fltp" if sound == "aac" else "s16", layout="mono")
            quiet.sample_rate = 48000
            for one in (stream.encode(None), voice.encode(quiet), voice.encode(None)):
                file.mux(one)
        return path.read_bytes()


class Base(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.home = Path(self.folder.name)
        await self.open()

    async def open(self):
        self.station = program.Station(self.home, {"owners": ["owner@example.com"], "name": "WMD", "python": sys.executable, "comfy": str(FAKE), "comfyPort": unused_port()})
        self.client = TestClient(TestServer(self.station.app()), headers=OWNER)
        await self.client.start_server()

    async def asyncTearDown(self):
        await self.client.close()
        self.folder.cleanup()

    def own(self, file, role, family=None, sha=None, **more):
        source = self.home / "source"
        source.write_bytes(safetensors())
        kind = "LORA" if role == "lora" else "MODEL" if role in ("model", "diffusion") else "PART"
        self.station.shelf.add({"file": file, "title": file, "kind": kind, "role": role, "family": family, "sha256": sha, **more}, source)

    def family(self, name):
        """All files of a family, as if they had been downloaded."""
        family = self.station.work.families[name]
        for variant in family.get("variants", []):
            self.own("cat/" + variant["id"] + ".safetensors", "diffusion", name, variant["file"]["sha256"])
        for part in family["parts"]:
            self.own(f"cat/{name}-{part['role']}.safetensors", part["role"], None, part["file"]["sha256"])
        return "cat/" + family["variants"][0]["id"] + ".safetensors"

    def ask(self, number, family, model, video=False, **wish):
        return {
            "id": number, "from": "phone", "title": "A cat", "video": video, "width": 512, "height": 512, "frames": 17 if video else 1, "fps": 16, "family": family, "model": "Model",
            "expected": 12.0, "pictures": wish.pop("given", []), "wish": {"family": family, "model": model, "prompt": "a cat", "quality": "good", "seed": 7, **wish},
        }

    async def send(self, ask, status=200):
        reply = await self.client.post("/v1/jobs", json=ask)
        self.assertEqual(reply.status, status, await reply.text())
        return await reply.json()

    async def until(self, test, device="phone"):
        """Follows the station as the app does."""
        seen = []
        async with asyncio.timeout(30):
            async with self.client.get(f"/v1/follow?from={device}") as reply:
                async for line in reply.content:
                    if line.strip():
                        seen.append(json.loads(line))
                        if test(seen[-1]):
                            return seen
        self.fail("the line ended")


def over(number, stage="DONE"):
    return lambda s: s["now"] and s["now"]["id"] == number and s["now"]["stage"] == stage


class Doors(Base):
    async def test_only_the_owner_comes_in(self):
        for headers, path in (
            ({"Tailscale-User-Login": "else@example.com", "X-Hexposure": "1"}, "/v1/hello"), ({"Tailscale-User-Login": "", "X-Hexposure": "1"}, "/v1/hello"),
            ({**OWNER, "Host": "evil.example"}, "/v1/hello"), ({"Tailscale-User-Login": "else@example.com"}, "/"),
        ):
            with self.subTest(headers=headers):
                self.assertEqual((await self.client.get(path, headers=headers)).status, 403)
        async with aiohttp.ClientSession() as plain:
            # What a page in the owner's browser could send.
            self.assertEqual((await plain.get(self.client.make_url("/v1/hello"), headers={"Tailscale-User-Login": "owner@example.com"})).status, 403)
        hello = await (await self.client.get("/v1/hello")).json()
        self.assertEqual(hello["name"], "WMD")
        self.assertIsNone(hello["note"])
        page = await self.client.get("/", headers={"Host": "wmd.example.ts.net:4390"})
        self.assertIn('href="hexposure://computer?at=https://wmd.example.ts.net:4390"', await page.text())
        self.assertNotIn("Access-Control-Allow-Origin", page.headers)

    async def test_a_new_graphics_driver_gets_the_faster_pytorch_by_itself(self):
        card, kind = {"name": "RTX 5070 Ti", "memory": 12 * 2**30, "driver": "576.65"}, "cu128"
        with patch.object(program, "card", lambda: dict(card)), patch.object(program, "pytorch", lambda: kind), patch.object(self.station, "install") as install:
            async def note():
                return (await (await self.client.get("/v1/hello")).json())["note"]

            self.assertIn("Install version 580", await note())
            card["driver"] = "595.10"
            d = {"item": {"file": "a/b.safetensors"}, "progress": "FETCHING"}
            self.station.downloads.items.append(d)
            self.assertIn("when it has nothing else to do", await note())
            install.assert_not_called()
            self.station.downloads.items.remove(d)
            self.assertIn("a few minutes", await note())
            # When it goes wrong, it doesn't begin again each time the app looks.
            self.assertIn("Update Graven", await note())
            install.assert_called_once()
            kind = "cu130"
            self.assertIsNone(await note())

    async def test_nonsense_is_refused(self):
        self.family("zimage")
        good = self.ask("1", "zimage", "cat/zimage-8bit.safetensors")
        for change, status in (
            ({"id": "../../x"}, 409), ({"id": 5}, 400), ({"width": 100000}, 409), ({"width": None}, 400), ({"family": "nothing"}, 409), ({"pictures": [{"role": "start", "sha": "../x"}]}, 409),
            ({"pictures": [{"role": "start", "sha": "a" * 64}]}, 409), ({"wish": {**good["wish"], "model": "cat/nothing.safetensors"}}, 409), ({"wish": {**good["wish"], "steps": 10**6}}, 409),
        ):
            with self.subTest(change=change):
                self.assertIn("error", await self.send({**good, **change}, status))
        self.assertEqual((await self.client.put("/v1/pictures/abc", data=png())).status, 400)
        self.assertEqual((await self.client.put("/v1/pictures/" + "a" * 64, data=b"GIF89a nothing")).status, 409)
        self.assertEqual((await self.client.get("/v1/made/..%2Fconfig/file")).status, 404)


class Jobs(Base):
    async def test_a_picture_from_start_to_phone(self):
        model = self.family("zimage")
        self.own("civitai_1/style.safetensors", "lora", "zimage")
        sha = hashlib.sha256(png()).hexdigest()
        self.assertFalse((await (await self.client.get(f"/v1/pictures/{sha}")).json())["here"])
        self.assertEqual((await self.client.put(f"/v1/pictures/{sha}", data=png())).status, 200)
        await self.send(self.ask("j1", "zimage", model, given=[{"role": "start", "sha": sha}], loras=[{"file": "civitai_1/style.safetensors", "title": "Style", "weight": 0.7}]))
        seen = await self.until(over("j1"))
        stages = [s["now"]["stage"] for s in seen if s["now"]]
        self.assertEqual(sorted(set(stages), key=stages.index), ["LOADING", "READING", "DRAWING", "DECODING", "SAVING", "DONE"])
        drawing = [s["now"] for s in seen if s["now"] and s["now"]["stage"] == "DRAWING" and s["now"]["step"]]
        self.assertEqual(drawing[-1]["steps"], 4)
        made = seen[-1]["ready"][0]
        self.assertEqual((made["id"], made["width"], made["height"], made["video"], made["wish"]["prompt"]), ("j1", 64, 48, False, "a cat"))
        self.assertEqual(len(await (await self.client.get("/v1/made/j1/file")).read()), made["bytes"])
        self.assertEqual((await (await self.client.get("/v1/made/j1/small")).read())[:3], b"\xff\xd8\xff")
        self.assertEqual((await (await self.client.get("/v1/preview")).read())[:3], b"\xff\xd8\xff")
        self.assertEqual((await self.until(over("j1"), "tablet"))[-1]["ready"], [])
        await self.client.post("/v1/made/j1/got")
        self.assertEqual((await self.until(over("j1")))[-1]["ready"], [])
        # Another request for the same job, after an answer that got lost on the way, must not draw it again.
        await self.send(self.ask("j1", "zimage", model))
        self.assertEqual(self.station.work.queue, [])
        self.assertTrue((self.home / "custom_nodes/hexposure_nodes/__init__.py").exists(), "ComfyUI finds our own nodes there")

    async def test_somebodys_own_workflow(self):
        model = self.family("zimage")
        own = {**self.ask("o1", "zimage", "gone/model.safetensors", prompt="not used"), "graph": recipes.build("zimage", recipes.Job(
            self.ask("o1", "zimage", model, prompt="a cat"), "m.safetensors", {"llm": "l.safetensors", "vae": "v.safetensors"}, [], {}, self.station.work.families["zimage"],
        )).nodes}
        await self.send(own)
        seen = await self.until(over("o1"))
        self.assertLessEqual({"DRAWING", "DECODING", "DONE"}, {s["now"]["stage"] for s in seen if s["now"]})
        for nonsense in ([], {"1": "x"}, {"1": {"inputs": {}}}):
            reply = await self.client.post("/v1/jobs", json={**own, "id": "o2", "graph": nonsense or "x"})
            self.assertEqual(reply.status, 409, await reply.text())

    async def test_a_video_with_its_facts(self):
        model = self.family("wan14b_words")
        await self.send(self.ask("v1", "wan14b_words", model, True))
        made = (await self.until(over("v1")))[-1]["ready"][0]
        self.assertEqual((made["file"], made["width"], made["height"], made["frames"], made["fps"], made["sound"]), ("v1.mp4", 64, 48, 5, 8, False))

    async def test_a_picture_and_a_video_become_larger(self):
        drawer = self.family("wan14b_words")
        for tool in ("enlarge", "enlarge_video"):
            self.family(tool)

        def larger(number, sha, video=False, **more):
            return {**self.ask(number, "enlarge_video" if video else "enlarge", drawer, video, given=[{"role": "source", "sha": sha}]), "width": 3840, "height": 2160, **more}

        # A photo that somebody took has no wish.
        sha = hashlib.sha256(png()).hexdigest()
        self.assertIn("did not arrive", (await self.send(larger("p1", sha), 409))["error"])
        await self.client.put(f"/v1/pictures/{sha}", data=png())
        self.assertIn("too large", (await self.send(larger("p1", sha, height=8192, width=8192), 409))["error"])
        await self.send(larger("p1", sha, wish=None))
        made = (await self.until(over("p1")))[-1]["ready"][0]
        self.assertEqual((made["wish"], made["seed"], made["family"]), (None, -1, "enlarge"))

        # This computer made the video itself, so the phone doesn't send it. The result remembers how it was drawn.
        await self.send(self.ask("v1", "wan14b_words", drawer, True))
        await self.until(over("v1"))
        data = await (await self.client.get("/v1/made/v1/file")).read()
        sha = hashlib.sha256(data).hexdigest()
        self.assertTrue((await (await self.client.get(f"/v1/videos/{sha}")).json())["here"])
        await self.send(larger("v2", sha, True))
        made = next(m for m in (await self.until(over("v2")))[-1]["ready"] if m["id"] == "v2")
        self.assertEqual((made["video"], made["wish"]["prompt"], made["wish"]["model"]), (True, "a cat", drawer))

        # Somebody's own video comes over the line.
        data = film()
        sha = hashlib.sha256(data).hexdigest()
        self.assertFalse((await (await self.client.get(f"/v1/videos/{sha}")).json())["here"])
        self.assertIn("The video did not arrive", (await self.send(larger("v3", sha, True), 409))["error"])
        self.assertEqual((await self.client.put(f"/v1/videos/{sha}", data=data)).status, 200)
        self.assertIn("too long", (await self.send(larger("v3", sha, True, frames=10_001), 409))["error"])
        await self.send(larger("v3", sha, True, wish=None))
        await self.until(over("v3"))
        self.assertEqual([f.name for f in (self.home / "input").glob("*.part")], [])

    async def test_videos_that_do_not_work_are_refused_at_once(self):
        for data, said in (
            (b"GIF89a nothing", "can't open"), (film("pcm_s16le"), "kind of sound"), (film(mark=16), "HDR"), (film()[:400], "can't open"),
        ):
            with self.subTest(said=said):
                reply = await self.client.put("/v1/videos/" + hashlib.sha256(data).hexdigest(), data=data)
                self.assertEqual(reply.status, 409)
                self.assertIn(said, (await reply.json())["error"])
        reply = await self.client.put("/v1/videos/" + "a" * 64, data=film())
        self.assertIn("did not arrive whole", (await reply.json())["error"])
        with patch.object(program, "VIDEO", 1000):
            self.assertIn("too large", (await (await self.client.put("/v1/videos/" + "a" * 64, data=film())).json())["error"])
        self.assertEqual(list((self.home / "input").iterdir()), [])

    async def test_stop_and_the_next_one_goes_on(self):
        model = self.family("zimage")
        for number, prompt in (("a", "slow"), ("b", "slow"), ("c", "a cat")):
            await self.send(self.ask(number, "zimage", model, prompt=prompt))
        seen = await self.until(over("a", "DRAWING"))
        self.assertEqual([w["id"] for w in seen[-1]["waiting"]], ["b", "c"])
        await self.client.post("/v1/jobs/b/stop")
        await self.client.post("/v1/jobs/a/stop")
        seen = await self.until(over("c"))
        self.assertNotIn("b", [s["now"]["id"] for s in seen if s["now"]])

    async def test_troubles_are_told_in_words(self):
        model = self.family("zimage")
        for prompt, said in (("full", "ran out of memory"), ("break", "ValueError: no"), ("die", "ended unexpectedly")):
            await self.send(self.ask(prompt, "zimage", model, prompt=prompt))
            self.assertIn(said, (await self.until(over(prompt, "FAILED")))[-1]["now"]["error"])
        await self.send(self.ask("after", "zimage", model))
        await self.until(over("after"))

    async def test_a_known_hiccup_of_comfyui_is_tried_again(self):
        model = self.family("zimage")
        await self.send(self.ask("a", "zimage", model, prompt="hiccup"))
        await self.until(over("a"))
        await self.send(self.ask("b", "zimage", model, prompt="hiccups"))
        self.assertIn("device not ready", (await self.until(over("b", "FAILED")))[-1]["now"]["error"])

    async def test_missing_parts_and_halves(self):
        self.assertIn("no longer on the computer", (await self.send(self.ask("1", "ltx25", "cat/x.safetensors", True), 409))["error"])
        main = self.station.work.families["wan14b_words"]["variants"][0]
        self.own("cat/main.safetensors", "diffusion", "wan14b_words", main["file"]["sha256"])
        self.assertIn("is missing on the computer", (await self.send(self.ask("1", "wan14b_words", "cat/main.safetensors", True), 409))["error"])
        self.family("wan14b_words")
        for file in ("civitai_9/smooth_v1_high.safetensors", "civitai_9/smooth_v1_low.safetensors", "civitai_9/smooth_v2_high.safetensors", "civitai_9/smooth_v2_low.safetensors", "civitai_8/lonely_high.safetensors"):
            self.own(file, "diffusion", "wan14b_words")

        def loaded(file):
            graph = self.station.work.prepare(self.ask("1", "wan14b_words", file, True))
            return [n["inputs"]["unet_name"].rsplit("-", 1)[0] for n in graph.nodes.values() if n["class_type"] == "UNETLoader"]

        self.assertEqual(loaded("civitai_9/smooth_v2_low.safetensors"), ["smooth_v2_high", "smooth_v2_low"])
        self.assertEqual(loaded("civitai_9/smooth_v1_high.safetensors"), ["smooth_v1_high", "smooth_v1_low"])
        self.assertEqual(loaded("cat/main.safetensors"), ["wan14b_words-high_noise", "main"])
        with self.assertRaisesRegex(shelf.Trouble, "first half"):
            loaded("civitai_8/lonely_high.safetensors")

    async def test_the_four_steps_are_added_only_to_somebodys_own_wan(self):
        ours = self.family("wan14b")
        for half in ("high", "low"):
            self.own(f"civitai_9/mine_{half}.safetensors", "diffusion", "wan14b")
        sha = "a" * 64

        def beside(file):
            graph = self.station.work.prepare(self.ask("1", "wan14b", file, True, given=[{"role": "start", "sha": sha}]))
            return [json.loads(n["inputs"]["loras"]) for n in graph.nodes.values() if n["class_type"] == "HexposureLoras"]

        self.assertEqual(beside(ours), [])
        self.assertEqual([[file.rsplit("-", 1)[0] for file, _ in some] for some in beside("civitai_9/mine_low.safetensors")], [["wan14b-fast_high"], ["wan14b-fast_low"]])

    async def test_the_queue_survives_a_restart_but_not_for_ever(self):
        model = self.family("zimage")
        await self.send(self.ask("s", "zimage", model, prompt="slow"))
        await self.until(over("s", "DRAWING"))
        for _ in range(2):
            self.assertEqual([a["id"] for a in shelf.kept(self.home / "queue.json", [])], ["s"])
            queue = (self.home / "queue.json").read_bytes()
            await self.client.close()
            (self.home / "queue.json").write_bytes(queue)
            await self.open()
            seen = await self.until(lambda s: s["now"] and s["now"]["stage"] in ("DRAWING", "FAILED"))
        self.assertIn("ended twice", seen[-1]["now"]["error"])


class Words(Base):
    """A short wish becomes the text that its model wants to read."""

    async def asyncSetUp(self):
        await super().asyncSetUp()
        self.model = self.family("zimage")
        self.pages, self.asked = {}, []
        site = web.Application()
        site.router.add_get("/{path:.*}", self.page)
        self.site = TestServer(site, host="127.0.0.1")
        await self.site.start_server()
        self.station.work.lore.sites, self.station.work.lore.scheme = {"127.0.0.1": "civitai"}, "http"

    async def asyncTearDown(self):
        await super().asyncTearDown()
        await self.site.close()

    async def page(self, request):
        self.asked.append(request.path)
        return web.json_response(self.pages[request.path]) if request.path in self.pages else web.Response(status=404)

    def helper(self):
        self.own("cat/writer.safetensors", "helper", None, self.station.work.writer["sha256"])

    def lora(self, name="ink", adult=False, **about):
        sha = hashlib.sha256(name.encode()).hexdigest()
        self.own(f"civitai_9/{name}.safetensors", "lora", "zimage", sha, page=f"http://127.0.0.1:{self.site.port}/models/9")
        self.pages[f"/api/v1/model-versions/by-hash/{sha}"] = {
            "modelId": 9, "trainedWords": ["inkdraw"], "description": "<p>Ink <b>drawings</b></p>", "images": [{"nsfwLevel": 1, "meta": {"prompt": "a dog, inkdraw"}}, {"nsfwLevel": 8, "meta": {"prompt": "not for all"}}], **about,
        }
        self.pages["/api/v1/models/9"] = {"nsfw": adult, "tags": ["style"], "description": "Use it at 0.7."}
        return {"file": f"civitai_9/{name}.safetensors", "title": name, "weight": 0.7}

    async def words(self, status=200, **wish):
        reply = await self.client.post("/v1/words", json=self.ask("w1", "zimage", self.model, **wish))
        self.assertEqual(reply.status, status, await reply.text())
        return await reply.json()

    async def test_a_wish_is_written_out_and_drawn_from(self):
        self.helper()
        await self.send(self.ask("j1", "zimage", self.model))
        made = (await self.until(over("j1")))[-1]["ready"][0]
        self.assertEqual(made["words"], "A photo of a cat, seen by 0 eyes, try 0.")
        self.assertEqual(made["wish"]["prompt"], "a cat")

    async def test_somebody_reads_it_first(self):
        self.helper()
        self.assertEqual(await self.words(), {"words": "A photo of a cat, seen by 0 eyes, try 0.", "helper": True})
        self.assertEqual((await self.words(again=3))["words"], "A photo of a cat, seen by 0 eyes, try 3.")
        await self.send(self.ask("j1", "zimage", self.model, words="A black cat on a wall."))
        self.assertEqual((await self.until(over("j1")))[-1]["ready"][0]["words"], "A black cat on a wall.")

    async def test_of_a_video_it_sees_three_moments(self):
        self.helper()
        model, data = self.family("bernini"), film()
        sha, shown = hashlib.sha256(data).hexdigest(), hashlib.sha256(png()).hexdigest()
        await self.client.put(f"/v1/videos/{sha}", data=data)
        await self.client.put(f"/v1/pictures/{shown}", data=png())
        given = [{"role": "source", "sha": sha}, {"role": "reference", "sha": shown}]
        with patch.object(recipes, "write", wraps=recipes.write) as write:
            reply = await self.client.post("/v1/words", json={**self.ask("w1", "bernini", model, True, given=given), "frames": 4})
            self.assertEqual(reply.status, 200, await reply.text())
        _, system, told, pictures, _ = write.call_args.args
        self.assertIn("instructions for Bernini", system)
        self.assertIn("pictures from the video in their order, and after them the reference image", told)
        self.assertEqual(pictures[-1], shown + ".png")
        self.assertGreater(len(pictures), 1)
        for name in pictures:
            self.assertTrue((self.home / "input" / name).exists(), name)
        self.assertEqual((await self.send({**self.ask("v1", "bernini", model, True, given=given, begin=-3)}, 409))["error"], "This part of the video doesn't exist.")
        self.assertIn("needs a video", (await self.send(self.ask("v1", "bernini", model, True), 409))["error"])
        # One picture is tried out first. Its words are for the whole piece, so the helper sees that.
        one = {**self.ask("t1", "bernini", model, False, given=given[:1], length=0.3), "frames": 1}
        with patch.object(recipes, "write", wraps=recipes.write) as write:
            self.assertEqual((await self.client.post("/v1/words", json=one)).status, 200)
        self.assertGreater(len(write.call_args.args[3]), 1)
        await self.send(one)

    async def test_what_the_page_of_a_lora_says_is_used(self):
        self.helper()
        use = self.lora()
        with patch.object(recipes, "write", wraps=recipes.write) as write:
            words = (await self.words(loras=[use]))["words"]
        self.assertEqual(words, "inkdraw. A photo of a cat, seen by 0 eyes, try 0.")
        told = write.call_args.args[2]
        for line in ("Words that start it: inkdraw", "It is about: style", "Its page says: Ink drawings Use it at 0.7.", "Somebody wrote for it: a dog, inkdraw"):
            self.assertIn(line, told)
        self.assertNotIn("not for all", told)
        before = len(self.asked)
        await self.words(loras=[use], again=1)
        self.assertEqual(len(self.asked), before, "a page is read once")
        with patch.object(recipes, "write", wraps=recipes.write) as write:
            self.assertFalse((await self.words(loras=[{**use, "weight": 0.1}]))["words"].startswith("inkdraw"))
        self.assertNotIn("ADD-ON", write.call_args.args[2], "one that is nearly off says nothing")

    async def test_a_page_that_was_read_in_an_older_way_is_read_again(self):
        use, lore = self.lora(), self.station.work.lore
        await self.words(loras=[use])
        for know in lore.all.values():
            know["way"] = 1
        before, answers = len(self.asked), dict(self.pages)
        self.pages.clear()
        await self.words(loras=[use])
        self.assertGreater(len(self.asked), before)
        for know in lore.all.values():
            know["way"] = 1
        self.pages.update(answers)
        self.assertEqual((await self.words(loras=[use], again=2))["words"], "inkdraw. a cat")
        for know in lore.all.values():
            know["way"] = 1
        with patch.object(lore, "ask", side_effect=ValueError):
            self.assertEqual((await self.words(loras=[use], again=3))["words"], "inkdraw. a cat", "what was known stays when the site doesn't answer")

    async def test_pages_for_grown_ups_give_only_their_words(self):
        self.helper()
        with patch.object(recipes, "write", wraps=recipes.write) as write:
            self.assertTrue((await self.words(loras=[self.lora(adult=True)]))["words"].startswith("inkdraw"))
        self.assertNotIn("Its page says: Ink", write.call_args.args[2])
        self.assertNotIn("a dog", write.call_args.args[2])

    async def test_it_also_goes_without_the_helper(self):
        self.assertEqual((await self.words(loras=[self.lora()]))["words"], "inkdraw. a cat")
        self.pages.clear()
        self.assertEqual((await self.words(loras=[{**self.lora("other"), "weight": 1.0}]))["words"], "inkdraw. a cat")

    async def test_own_texts_stay(self):
        self.helper()
        text = "A cat sits on a wall. " * 30
        self.assertEqual((await self.words(prompt=text))["words"], text.strip())
        self.assertEqual(await self.words(improve=False), {"words": None, "helper": True})

    async def test_trouble_with_the_helper_never_stops_a_picture(self):
        self.helper()
        await self.send(self.ask("j1", "zimage", self.model, prompt="a broken cup"))
        self.assertIsNone((await self.until(over("j1")))[-1]["ready"][0]["words"])


class Loads(Base):
    """Downloads from a site that sends on to another machine for the file itself."""

    async def asyncSetUp(self):
        await super().asyncSetUp()
        self.files, self.asked, self.broken, self.gate, self.slow = {}, [], 0, None, set()
        storage, site = web.Application(), web.Application()
        storage.router.add_get("/{name}", self.store)
        site.router.add_get("/{name}", self.forward)
        self.storage, self.site = TestServer(storage, host="localhost"), TestServer(site, host="127.0.0.1")
        await self.storage.start_server()
        await self.site.start_server()
        self.station.downloads.sites, self.station.downloads.scheme = {"127.0.0.1": "huggingface"}, "http"
        self.piece, shelf.PIECE, self.spare, shelf.SPARE = shelf.PIECE, 300, shelf.SPARE, 0

    async def asyncTearDown(self):
        shelf.PIECE, shelf.SPARE = self.piece, self.spare
        await super().asyncTearDown()
        await self.storage.close()
        await self.site.close()

    async def forward(self, request):
        self.asked.append(("site", request.headers.get("Authorization")))
        if request.match_info["name"] == "closed.safetensors":
            return web.Response(status=403)
        raise web.HTTPFound(f"http://localhost:{self.storage.port}/{request.match_info['name']}")

    async def store(self, request):
        self.asked.append(("storage", request.headers.get("Authorization")))
        first, last = map(int, request.headers["Range"][6:].split("-"))
        data = self.files[request.match_info["name"]]
        if self.gate and last and request.match_info["name"] in (self.slow or self.files):
            await self.gate.wait()
        if self.broken and last:
            self.broken -= 1
            return web.Response(status=403)
        return web.Response(status=206, body=data[first:last + 1], headers={"Content-Range": f"bytes {first}-{last}/{len(data)}"})

    def download(self, name, data=None, **more):
        self.files[name] = data if data is not None else safetensors(2000)
        return {
            "url": f"http://127.0.0.1:{self.site.port}/{name}", "size": len(self.files[name]), "sha256": hashlib.sha256(self.files[name]).hexdigest(), "site": "HUGGING_FACE",
            "item": {"file": f"some_repo/{name}", "title": name, "kind": "LORA", "role": "lora", "family": "zimage"}, **more,
        }

    async def fetch(self, *items, status=200):
        reply = await self.client.post("/v1/downloads", json={"items": items, "keys": {"huggingface": "secret"}})
        self.assertEqual(reply.status, status, await reply.text())
        return await reply.json()

    async def test_a_file_arrives_whole_and_the_key_stays_with_its_site(self):
        self.broken = 2
        await self.fetch(self.download("style.safetensors"))
        await self.until(lambda s: not s["downloads"])
        item = self.station.shelf.get("some_repo/style.safetensors")
        self.assertEqual((self.station.shelf.models / item["at"]).read_bytes(), self.files["style.safetensors"])
        self.assertTrue(item["at"].startswith("loras/style-"))
        self.assertEqual({k for w, k in self.asked if w == "site"}, {"Bearer secret"})
        self.assertEqual({k for w, k in self.asked if w == "storage"}, {None})
        self.assertNotIn("secret", "".join(p.read_text() for p in self.home.glob("*.json")))
        self.assertEqual(list((self.home / "loading").iterdir()), [])
        listed = await (await self.client.get("/v1/library")).json()
        self.assertEqual([(i["file"], "at" in i) for i in listed], [("some_repo/style.safetensors", False)])
        await self.client.delete("/v1/library", params={"file": "some_repo/style.safetensors"})
        self.assertFalse((self.station.shelf.models / item["at"]).exists())

    async def test_bad_files_are_refused(self):
        for d, said in (
            (self.download("closed.safetensors"), "agree to its terms"), (self.download("changed.safetensors", sha256="0" * 64), "damaged"),
            (self.download("text.safetensors", b"<html>" * 100), "not a model file"), (self.download("other.safetensors", size=10**6), "another size"),
        ):
            await self.fetch(d)
            seen = await self.until(lambda s: s["downloads"] and s["downloads"][-1]["progress"] == "FAILED")
            self.assertIn(said, seen[-1]["downloads"][-1]["error"])
            await self.client.post("/v1/downloads/drop", json={"file": d["item"]["file"]})
        self.assertEqual(self.station.shelf.items(), [])
        for change in ({"url": "http://localhost/x.safetensors"}, {"url": "file:///etc/passwd"}, {"item": {"file": "a/b.ckpt", "role": "lora"}}):
            await self.fetch(self.download("x.safetensors", **change), status=409)

    async def test_one_file_among_several_of_a_version(self):
        """Civitai gives several files of one version the same address, and sends the first."""
        self.files = {"large.safetensors": safetensors(3000), "small.safetensors": safetensors(2000)}
        listed = [{"id": i + 1, "type": "Model", "hashes": {"SHA256": hashlib.sha256(data).hexdigest().upper()}} for i, data in enumerate(self.files.values())]

        async def version(request):
            return web.json_response({"files": listed})

        async def send(request):
            name = list(self.files)[int(request.query.get("fileId", 1)) - 1]
            raise web.HTTPFound(f"http://localhost:{self.storage.port}/{name}")

        app = web.Application()
        app.router.add_get("/api/v1/model-versions/77", version)
        app.router.add_get("/api/download/models/77", send)
        site = TestServer(app, host="127.0.0.1")
        await site.start_server()
        self.station.downloads.sites = {"127.0.0.1": "civitai"}
        address = f"http://127.0.0.1:{site.port}/api/download/models/77?type=Model&format=SafeTensor"
        for name, data in self.files.items():
            await self.fetch(self.download(name, data, url=address))
            await self.until(lambda s: not s["downloads"] or s["downloads"][0]["progress"] == "FAILED")
            self.assertEqual(self.station.downloads.items, [])
            self.assertEqual((self.station.shelf.models / self.station.shelf.get(f"some_repo/{name}")["at"]).read_bytes(), data)
        await site.close()

    async def test_it_goes_on_where_it_stopped(self):
        d = self.download("large.safetensors", safetensors(20_000))
        part, marks = self.station.downloads.paths(d)
        size, half = d["size"], 30
        part.write_bytes(self.files["large.safetensors"][:half * 300] + b"\0" * (size - half * 300))
        shelf.keep(marks, {"size": size, "done": list(range(half))})
        await self.fetch(d)
        await self.until(lambda s: not s["downloads"])
        self.assertEqual(sum(w == "storage" for w, _ in self.asked), 1 + (size + 299) // 300 - half)

    async def test_pause_resume_and_drop(self):
        self.gate = asyncio.Event()
        d = self.download("slow.safetensors")
        await self.fetch(d)
        await self.until(lambda s: s["downloads"] and s["downloads"][0]["progress"] == "FETCHING")
        async with asyncio.timeout(5):
            while sum(w == "storage" for w, _ in self.asked) < 2:
                await asyncio.sleep(0.01)
        # The disk is filled by what arrives, not by a whole file of zeros before the first byte.
        self.assertEqual(self.station.downloads.paths(d)[0].stat().st_size, 0)
        await self.client.post("/v1/downloads/pause", json={"file": None})
        self.assertEqual((await self.until(lambda s: s["downloads"]))[-1]["downloads"][0]["progress"], "PAUSED")
        self.gate.set()
        await self.client.post("/v1/downloads/resume", json={"file": d["item"]["file"]})
        await self.until(lambda s: not s["downloads"])
        self.assertIsNotNone(self.station.shelf.get(d["item"]["file"]))

    async def test_a_full_disk(self):
        """Work fills most of what has to stay free, so a LoRA may come meanwhile. A model may not."""
        small, free, shelf.SMALL, shelf.SPARE = shelf.SMALL, self.station.shelf.free, 3000, 12_000_000_000
        self.station.shelf.free = lambda: 10_000_000_000
        try:
            model = self.family("zimage")
            lora, large = self.download("style.safetensors"), self.download("large.safetensors", safetensors(20_000))
            await self.fetch(lora)
            seen = await self.until(lambda s: s["downloads"] and s["downloads"][0]["progress"] == "FAILED")
            self.assertEqual(seen[-1]["downloads"][0]["error"], "The computer's disk is too full. It has 10.0 GB, and this needs 12.0 GB.")
            await self.send(self.ask("s", "zimage", model, prompt="slow"))
            await self.until(over("s", "DRAWING"))
            await self.client.post("/v1/downloads/resume", json={"file": lora["item"]["file"]})
            await self.until(lambda s: not s["downloads"])
            await self.fetch(large)
            await self.until(lambda s: s["downloads"] and s["downloads"][0]["progress"] == "FAILED")
        finally:
            shelf.SMALL, self.station.shelf.free = small, free

    async def test_a_small_file_does_not_wait_for_a_large_one(self):
        small, shelf.SMALL = shelf.SMALL, 3000
        try:
            self.gate = asyncio.Event()
            large, late = self.download("large.safetensors", safetensors(20_000)), self.download("late.safetensors")
            self.slow = {"large.safetensors"}
            await self.fetch(large)
            await self.fetch(late)
            seen = await self.until(lambda s: len(s["downloads"]) == 1)
            self.assertEqual((seen[-1]["downloads"][0]["item"]["title"], seen[-1]["downloads"][0]["progress"]), ("large.safetensors", "FETCHING"))
            self.gate.set()
            await self.until(lambda s: not s["downloads"])
        finally:
            shelf.SMALL = small


class Lists(Base):
    async def test_quick_changes_lose_nothing(self):
        real = shelf.os.replace

        def still(a, b):
            """Windows' clock for files is coarse, so here it stands still."""
            real(a, b)
            shelf.os.utime(b, (1, 1))

        shelf.os.replace = still
        try:
            for i in range(20):
                self.own(f"x/{i}.safetensors", "lora", "zimage")
        finally:
            shelf.os.replace = real
        self.assertEqual(len(self.station.shelf.items()), 20)


    async def test_a_file_with_the_wrong_role_finds_its_place(self):
        sha, here = "ab" * 32, self.station.shelf
        self.own("somebody/found.safetensors", "model", None, sha)
        family = {"id": "new", "title": "New", "makes": "video", "variants": [{"title": "4-bit", "role": "diffusion", "file": {"sha256": sha}}], "parts": []}
        here.settle([family])
        item = here.get("somebody/found.safetensors")
        self.assertEqual((item["role"], item["kind"], item["family"], item["title"], item["at"].split("/")[0]), ("diffusion", "MODEL", "new", "New", "diffusion_models"))
        self.assertTrue((here.models / item["at"]).is_file())
        before = here.turn
        here.settle([family])
        self.assertEqual(here.turn, before)

    async def test_apps_only_hear_of_kinds_that_they_know(self):
        # One word that the app doesn't know, and it can't read the whole list any more.
        self.own("x/strange.safetensors", "diffusion", None)
        here = self.station.shelf
        here.save([{**i, "kind": "CHECKPOINT"} for i in here.items()])
        here.settle([])
        self.assertEqual([i["kind"] for i in here.items()], ["OTHER"])
        item = {"file": "x/more.safetensors", "title": "More", "kind": "CHECKPOINT", "role": "diffusion", "family": None}
        reply = await self.client.post("/v1/downloads", json={"items": [{"url": "https://huggingface.co/a/b/resolve/main/more.safetensors", "size": 1, "sha256": None, "site": "HUGGING_FACE", "item": item}], "keys": {}})
        self.assertEqual((reply.status, (await reply.json())["error"]), (409, "The computer doesn't know this kind of file."))


class Take(Base):
    async def test_a_file_that_is_here_already_is_used_without_a_copy(self):
        file = self.home / "mine" / "Illustrious.safetensors"
        file.parent.mkdir()
        file.write_bytes(safetensors())
        process = await asyncio.create_subprocess_exec(sys.executable, str(HERE.parent / "station.py"), "--home", str(self.home), "take", str(file), "--title", "Illustrious", "--family", "sdxl", "--role", "model")
        self.assertEqual(await process.wait(), 0)
        item = self.station.shelf.get("own/Illustrious.safetensors")
        self.assertTrue((self.station.shelf.models / item["at"]).samefile(file))
        await self.client.delete("/v1/library", params={"file": item["file"]})
        self.assertTrue(file.exists())


if __name__ == "__main__":
    unittest.main()

"""Checks each workflow against ComfyUI's own description of its nodes, which `data/nodes.json` holds for the version we use."""

import json
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))

import recipes  # noqa: E402

NODES = json.loads((HERE / "data/nodes.json").read_text())
CATALOGUE = json.loads((HERE.parent / "catalogue.json").read_text(encoding="utf-8"))
PLAIN = {"INT": int, "FLOAT": (int, float), "STRING": str, "BOOLEAN": bool}


def ask(family, quality="good", **wish):
    video = family["makes"] == "video"
    return {
        "id": "20270101-120000-000", "video": video, "width": 768, "height": 512, "frames": 49 if video else 1, "fps": family["recipe"].get("fps", 24),
        "wish": {"prompt": " a cat ", "seed": 5, "quality": quality, **wish},
    }


def build(family, quality="good", loras=(), **more):
    pictures = {"reference": more.pop("reference", []), **{k: more.pop(k) for k in ("start", "end") if k in more}}
    if family["recipe"].get("needs") == "source":
        pictures["source"] = "x.mp4"
    parts = {p["role"]: p["role"] + ".safetensors" for p in family["parts"] if p["role"] not in more.pop("without", ())}
    return recipes.build(family["id"], recipes.Job(ask(family, quality, **more), "main.safetensors", parts, list(loras), pictures, family, whole=not family.get("variants")))


def faults(graph):
    """What ComfyUI would refuse: unknown nodes and inputs, missing ones, wrong links, wrong values and unused work."""
    used, found = set(), []
    for name, node in graph.nodes.items():
        known = NODES.get(node["class_type"])
        if not known:
            found.append(f"no node {node['class_type']}")
            continue
        for key, value in node["inputs"].items():
            what = known["inputs"].get(key.split(".")[0])
            # A dot leads into a choice that has settings of its own.
            if what and what["type"] == "COMFY_AUTOGROW_V3":
                used.add(value[0])  # As many as somebody gives.
            elif "." in key or what is None:
                if what is None and not (node["class_type"] == "TextEncodeQwenImageEditPlus" and key.startswith("image")):
                    found.append(f"{node['class_type']} has no input {key}")
            elif isinstance(value, list):
                used.add(value[0])
                given = NODES[graph.nodes[value[0]]["class_type"]]["outputs"][value[1]]
                if "*" not in (given, what["type"]) and given not in what["type"].split(","):
                    found.append(f"{node['class_type']}.{key} wants {what['type']}, gets {given}")
            elif what["type"] == "COMBO":
                if "options" in what and value not in what["options"]:
                    found.append(f"{node['class_type']}.{key} has no choice {value}")
            elif what["type"] in PLAIN and not isinstance(value, PLAIN[what["type"]]):
                found.append(f"{node['class_type']}.{key} gets {value!r}")
        found += [f"{node['class_type']} needs {key}" for key, what in known["inputs"].items() if what["must"] and key not in node["inputs"]]
    found += [f"nobody uses {n['class_type']}" for k, n in graph.nodes.items() if k not in used and not NODES.get(n["class_type"], {}).get("end")]
    return found


def of(graph, kind):
    return [n["inputs"] for n in graph.nodes.values() if n["class_type"] == kind]


class Recipes(unittest.TestCase):
    def setUp(self):
        self.family = {f["id"]: f for f in CATALOGUE["families"]}

    def test_comfyui_takes_every_workflow(self):
        for family in CATALOGUE["families"]:
            can = family["abilities"]
            for quality in family["qualities"]:
                for start in (None, "s.png") if "start" in can else (None,):
                    for end in (None, "e.png") if "end" in can else (None,):
                        if family["recipe"].get("needs") == "start" and not start:
                            continue
                        graph = build(
                            family, quality["id"], [("x.safetensors", 0.8, "x")], start=start, end=end, reference=["r.png"] if "reference" in can else [], improve=True,
                        )
                        with self.subTest(family=family["id"], quality=quality["id"], start=start, end=end):
                            self.assertEqual(faults(graph), [])
                            self.assertEqual(len(of(graph, "SaveVideo") + of(graph, "SaveImage") + of(graph, "HexposurePutBack")), 1)

    def test_every_family_has_a_recipe_and_its_files_are_fixed(self):
        for family in CATALOGUE["families"] + CATALOGUE["tools"]:
            self.assertIn(family["id"], recipes.RECIPES)
            for file in [v["file"] for v in family.get("variants", [])] + [p["file"] for p in family["parts"]]:
                self.assertRegex(file["sha256"], "^[0-9a-f]{64}$")
                self.assertRegex(file["rev"], "^[0-9a-f]{40}$")
                self.assertTrue(file["path"].endswith(".safetensors"))

    def test_comfyui_enlarges_pictures_and_videos(self):
        for tool in CATALOGUE["tools"]:
            video = tool["takes"] == "video"
            one = {"id": "1", "video": video, "width": 3840, "height": 2160, "frames": 121 if video else 1, "fps": 24}  # A photo has no wish.
            graph = recipes.build(tool["id"], recipes.Job(one, "main.safetensors", {"vae": "vae.safetensors"}, [], {"source": "x.mp4" if video else "x.png"}, tool))
            with self.subTest(tool=tool["id"]):
                self.assertEqual(faults(graph), [])
                self.assertEqual(len(of(graph, "HexposureEnlarge")), video)
                self.assertEqual({"LOADING", "DRAWING"} - set(graph.stages.values()), set())

    def test_bernini_changes_a_part_of_a_video(self):
        family = self.family["bernini"]

        def change(frames, fps, width=1920, height=1080, quality="good", **wish):
            one = {"id": "1", "video": True, "width": width, "height": height, "frames": frames, "fps": fps, "wish": {"prompt": "No dog.", "seed": 1, "quality": quality, **wish}}
            parts = {p["role"]: p["role"] + ".safetensors" for p in family["parts"]}
            graph = recipes.build("bernini", recipes.Job(one, "main.safetensors", parts, [], {"source": "x.mp4", "reference": wish.pop("reference", []), "first": wish.pop("first", None)}, family))
            self.assertEqual(faults(graph), [])
            return graph

        def task(node, graph):
            return graph.nodes[node["positive"][0]]["inputs"]["text"].split("specialized in ")[1].split(".")[0]

        graph = change(150, 30, begin=2.5)
        clip, back, given = (of(graph, k)[0] for k in ("HexposureClip", "HexposurePutBack", "BerniniConditioning"))
        self.assertEqual((clip["start"], clip["every"], clip["length"], clip["width"], clip["height"]), (2.5, 2, 77, 848, 480))
        self.assertEqual((back["start"], back["every"], given["length"]), (2.5, 2, 77))
        self.assertEqual(of(graph, "FrameInterpolate")[0]["multiplier"], 2)
        self.assertEqual(task(given, graph), "video editing")
        self.assertEqual([graph.steps[k] for k, n in graph.nodes.items() if n["class_type"] == "SamplerCustom"], [(0, 4), (2, 4)])
        self.assertEqual([json.loads(n["loras"]) for n in of(graph, "HexposureLoras")], [[["fast.safetensors", 1.5]], [["fast.safetensors", 3.0]]])
        self.assertEqual(of(graph, "BasicScheduler")[0]["steps"], 4)
        # Between each two pictures of the model there are as many as the video has, and never more pictures than the model can remember.
        for frames, fps, want in ((49, 24, (2, 25)), (61, 12, (1, 61)), (300, 60, (4, 77)), (321, 60, (4, 81)), (3, 30, (2, 5)), (1, 30, (2, 1))):
            clip = of(change(frames, fps), "HexposureClip")[0]
            self.assertEqual((clip["every"], clip["length"]), want, f"{frames} at {fps}")
        self.assertEqual(of(change(61, 16), "FrameInterpolate"), [])
        clip = of(change(61, 16, 1080, 1920), "HexposureClip")[0]
        self.assertEqual((clip["width"], clip["height"]), (480, 848))
        # A longer one is changed in pieces. Each follows the first of the five pictures that it shares with the one before.
        graph = change(600, 30)
        clip, given = of(graph, "HexposureClip")[0], of(graph, "BerniniConditioning")
        self.assertEqual((clip["length"], [n["length"] for n in given], [task(n, graph) for n in given]), (309, [81] * 4, ["video editing"] + ["video editing on content propagation"] * 3))
        self.assertEqual([(n["batch_index"], n["length"]) for n in of(graph, "ImageFromBatch")], [(0, 81), (76, 1), (76, 81), (76, 1), (152, 81), (76, 1), (228, 81)])
        self.assertEqual([graph.steps[k] for k, n in graph.nodes.items() if n["class_type"] == "SamplerCustom"], [(n, 16) for n in range(0, 16, 2)])
        self.assertEqual([len(of(graph, k)) for k in ("UNETLoader", "HexposureJoin", "FrameInterpolate", "HexposurePutBack")], [2, 3, 1, 1])
        self.assertEqual(of(change(170, 30), "HexposureClip")[0]["length"], 93)
        with self.assertRaises(recipes.CantMake):
            change(620, 30)
        # One picture is tried out first, and the video follows it.
        graph = change(1, 30)
        self.assertEqual((task(of(graph, "BerniniConditioning")[0], graph), of(graph, "FrameInterpolate"), of(graph, "HexposurePutBack")[0]["count"]), ("image editing", [], 1))
        graph = change(100, 30, first="f.png", reference=["a.png"])
        self.assertEqual(task(of(graph, "BerniniConditioning")[0], graph), "video editing on content propagation")
        self.assertEqual([graph.nodes[of(graph, "BerniniConditioning")[0][f"reference_images.reference_image_{i}"][0]]["inputs"]["image"] for i in (0, 1)], ["f.png", "a.png"])
        graph = change(61, 16, reference=["a.png", "b.png"])
        self.assertEqual(task(of(graph, "BerniniConditioning")[0], graph), "video editing with reference")
        self.assertLessEqual({"reference_images.reference_image_0", "reference_images.reference_image_1"}, set(of(graph, "BerniniConditioning")[0]))

    def test_older_apps_can_show_every_model(self):
        # Until 0.3.0 the app read the second length of every video model, without looking whether there is one.
        self.assertEqual([f["id"] for f in CATALOGUE["families"] if f["makes"] == "video" and len(f["seconds"]) < 2], [])

    def test_halves_of_wan(self):
        names = {
            "style_high_noise.safetensors": "high", "Style-HN-v2.safetensors": "high", "wan22-style-H-e8.safetensors": "high", "WAN22LowNoise_x.safetensors": "low", "low_poly.safetensors": None,
            "lowpoly_high.safetensors": "high", "style.safetensors": None, "highlights.safetensors": None, "slow_motion_LN.safetensors": "low", "glow.safetensors": None, "high_quality_low.safetensors": "low",
            "Morphi2vHigh.safetensors": "high", "finger(hight)wan22.safetensors": "high", "V2_high_Camera Tilt-down_e48.safetensors": "high", "SlowPan.safetensors": None, "XLR_look.safetensors": None,
        }
        self.assertEqual({n: recipes.half(n) for n in names}, names)

    def test_loras_work_beside_the_compressed_model(self):
        graph = build(self.family["ltx25"], loras=[("1.safetensors", 1.0, "pan.safetensors"), ("2.safetensors", 0.5, "grain.safetensors")])
        node, = of(graph, "HexposureLoras")
        self.assertEqual(json.loads(node["loras"]), [["1.safetensors", 1.0], ["2.safetensors", 0.5]])
        self.assertEqual(graph.nodes[node["model"][0]]["class_type"], "UNETLoader")
        self.assertEqual(of(build(self.family["ltx25"]), "HexposureLoras"), [])

    def test_a_lora_goes_to_its_half_of_wan(self):
        loras = [("1.safetensors", 1.0, "pan_high.safetensors"), ("2.safetensors", 1.0, "pan_low.safetensors"), ("3.safetensors", 0.5, "grain.safetensors")]
        for family, fast in (("wan14b", True), ("wan14b_words", True)):
            graph = build(self.family[family], loras=loras, start="s.png" if family == "wan14b" else None)
            drawn = []
            for sampler in of(graph, "KSamplerAdvanced"):
                node = graph.nodes[graph.nodes[sampler["model"][0]]["inputs"]["model"][0]]
                drawn.append((graph.nodes[node["inputs"]["model"][0]]["inputs"]["unet_name"], [file for file, _ in json.loads(node["inputs"]["loras"])]))
            self.assertEqual(drawn, [
                ("high_noise.safetensors", ["1.safetensors", "3.safetensors"] + ["fast_high.safetensors"] * fast),
                ("main.safetensors", ["2.safetensors", "3.safetensors"] + ["fast_low.safetensors"] * fast),
            ])

    def test_the_four_steps_of_qwen_work_beside_it_too(self):
        graph = build(self.family["qwenedit"], loras=[("1.safetensors", 0.7, "paint.safetensors")], reference=["r.png"])
        node, = of(graph, "HexposureLoras")
        self.assertEqual(json.loads(node["loras"]), [["1.safetensors", 0.7], ["fast.safetensors", 1.0]])

    def test_a_photo_that_changes_keeps_its_shape(self):
        graph = build(self.family["qwenedit"], reference=["r.png", "s.png"])
        scaled, = of(graph, "ImageScale")
        self.assertEqual((graph.nodes[scaled["image"][0]]["inputs"]["image"], scaled["width"], scaled["height"]), ("r.png", 768, 512))
        start = graph.nodes[of(graph, "KSampler")[0]["latent_image"][0]]["inputs"]["pixels"][0]
        self.assertEqual(graph.nodes[start]["class_type"], "ImageScale")
        self.assertEqual(len(of(graph, "FluxKontextImageScale")), 1)

    def test_ltx_draws_small_first_and_then_in_full_size(self):
        self.assertEqual([(v["width"], v["height"]) for v in of(build(self.family["ltx25"], "good"), "EmptyLTXVLatentVideo")], [(384, 256)])
        # Every quality starts small: one drawing in the full size of "quick" took as long as both of "good".
        self.assertEqual([(v["width"], v["height"]) for v in of(build(self.family["ltx25"], "quick"), "EmptyLTXVLatentVideo")], [(384, 256)])
        self.assertEqual(len(of(build(self.family["ltx25"], "good"), "SamplerCustomAdvanced")), 2)

    def test_full_hd_has_1080_lines(self):
        """The model works in steps of 32, so it draws 1088, and its first two lines are often wrong."""
        for size, cut in (((1920, 1088), {"x": 0, "y": 4, "width": 1920, "height": 1080}), ((1088, 1920), {"x": 4, "y": 0, "width": 1080, "height": 1920})):
            one = ask(self.family["ltx25"], "most") | dict(zip(("width", "height"), size))
            parts = {p["role"]: p["role"] + ".safetensors" for p in self.family["ltx25"]["parts"]}
            graph = recipes.build("ltx25", recipes.Job(one, "main.safetensors", parts, [], {}, self.family["ltx25"]))
            self.assertEqual(faults(graph), [])
            self.assertEqual([c["crop_region"] for c in of(graph, "ImageCropV2")], [cut])
        self.assertEqual(of(build(self.family["ltx25"], "best"), "ImageCropV2"), [])

    def test_what_was_only_drawn_for_the_steps_is_cut_off(self):
        for name, quality in (("ltx25", "best"), ("wan14b_words", "best"), ("zimage", "good"), ("krea2", "good"), ("sdxl", "good")):
            family = self.family[name]
            for cut, kept in (({"width": 750, "height": 512}, [{"x": 9, "y": 0, "width": 750, "height": 512}]), ({"width": 768, "height": 512}, []), (None, [])):
                parts = {p["role"]: p["role"] + ".safetensors" for p in family["parts"]}
                graph = recipes.build(name, recipes.Job(ask(family, quality) | {"cut": cut}, "main.safetensors", parts, [], {}, family, whole=not family.get("variants")))
                self.assertEqual(faults(graph), [])
                self.assertEqual([c["crop_region"] for c in of(graph, "ImageCropV2")], kept, name)

    def test_what_is_missing_is_said(self):
        with self.assertRaisesRegex(recipes.CantMake, "start picture"):
            build(self.family["wan14b"])
        with self.assertRaisesRegex(recipes.CantMake, "picture to change"):
            build(self.family["qwenedit"])


if __name__ == "__main__":
    unittest.main()

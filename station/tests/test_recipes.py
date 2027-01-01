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
            if "." in key or what is None:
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

    def test_the_decoder_stays_within_the_card(self):
        """On a 12 GB card, pieces that should have needed 12 GB took 340 seconds, and those of 7 GB took 48."""
        for card in (8e9, 12.8e9, 25.7e9):
            for width, height in ((768, 448), (1024, 576), (576, 1024), (1280, 704), (1920, 1088), (512, 512)):
                for frames in (9, 73, 121, 193, 241):
                    with self.subTest(card=card, width=width, height=height, frames=frames):
                        cut = recipes.ltx_tiles(width, height, frames, card)
                        tile = cut["tile_size"] // 32
                        long = min(cut["temporal_size"] // 8, (frames - 1) // 8 + 1)
                        self.assertLess(1700 * 2 * 512 * long * min(tile, -(-width // 32)) * min(tile, -(-height // 32)), card * 0.66)
                        self.assertGreaterEqual(tile, 8)
        self.assertEqual(recipes.ltx_tiles(1024, 576, 121, 12.8e9)["temporal_size"], 128)
        self.assertEqual(recipes.ltx_tiles(1024, 576, 121, 25.7e9)["tile_size"], 1024)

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
                            self.assertEqual(len(of(graph, "SaveVideo") + of(graph, "SaveImage")), 1)

    def test_every_family_has_a_recipe_and_its_files_are_fixed(self):
        for family in CATALOGUE["families"]:
            self.assertIn(family["id"], recipes.RECIPES)
            for file in [v["file"] for v in family.get("variants", [])] + [p["file"] for p in family["parts"]]:
                self.assertRegex(file["sha256"], "^[0-9a-f]{64}$")
                self.assertRegex(file["rev"], "^[0-9a-f]{40}$")
                self.assertTrue(file["path"].endswith(".safetensors"))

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
        graph = build(self.family["wan14b"], loras=loras, start="s.png")

        def chain(node):
            found = []
            while True:
                now = graph.nodes[node]
                if now["class_type"] == "UNETLoader":
                    return now["inputs"]["unet_name"], found
                if "lora_name" in now["inputs"]:
                    found.append(now["inputs"]["lora_name"])
                node = now["inputs"]["model"][0]

        first, second = of(graph, "KSamplerAdvanced")
        self.assertEqual(chain(first["model"][0]), ("high_noise.safetensors", ["fast_high.safetensors", "3.safetensors", "1.safetensors"]))
        self.assertEqual(chain(second["model"][0]), ("main.safetensors", ["fast_low.safetensors", "3.safetensors", "2.safetensors"]))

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

    def test_what_is_missing_is_said(self):
        with self.assertRaisesRegex(recipes.CantMake, "start picture"):
            build(self.family["wan14b"])
        with self.assertRaisesRegex(recipes.CantMake, "picture to change"):
            build(self.family["qwenedit"])


if __name__ == "__main__":
    unittest.main()

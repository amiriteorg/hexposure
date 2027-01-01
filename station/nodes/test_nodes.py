"""Our own nodes, with the real ComfyUI but without a graphics card: COMFY=path/to/ComfyUI python nodes/test_nodes.py

Not in tests/, because the station's comfy.py would hide ComfyUI's own "comfy"."""

import json
import os
import sys
import tempfile
import types
import unittest
from pathlib import Path

COMFY = os.environ.get("COMFY")


@unittest.skipUnless(COMFY, "COMFY says where ComfyUI is")
class Nodes(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        sys.argv = [sys.argv[0], "--cpu"]  # ComfyUI reads its own options from here
        sys.path[:0] = [COMFY, str(Path(__file__).resolve().parent)]
        import comfy.options
        comfy.options.enable_args_parsing()
        import folder_paths
        import hexposure_nodes
        cls.node, cls.folder = hexposure_nodes.Loras(), tempfile.TemporaryDirectory()
        folder_paths.folder_names_and_paths["loras"] = ([cls.folder.name], {".safetensors"})

    @classmethod
    def tearDownClass(cls):
        cls.folder.cleanup()

    def setUp(self):
        import comfy.model_patcher
        import torch
        torch.manual_seed(1)
        torch.set_default_dtype(torch.float64)  # with 32 bits, rounding alone makes a difference of 0.00002 here
        self.addCleanup(torch.set_default_dtype, torch.float32)
        net = torch.nn.Module()
        net.diffusion_model = torch.nn.Sequential(torch.nn.Linear(6, 8), torch.nn.Linear(8, 5))
        net.model_config = types.SimpleNamespace(unet_config={})
        self.net, self.before = net, [layer.weight.clone() for layer in net.diffusion_model]
        self.model = comfy.model_patcher.ModelPatcher(net, torch.device("cpu"), torch.device("cpu"))

    def lora(self, name, *layers, alpha=None, extra=None):
        """Writes a LoRA and gives back what it adds to each layer."""
        import safetensors.torch
        import torch
        file, adds = {}, {}
        for i in layers:
            high, wide = self.before[i].shape
            up, down = torch.randn(high, 2), torch.randn(2, wide)
            file |= {f"diffusion_model.{i}.lora_B.weight": up, f"diffusion_model.{i}.lora_A.weight": down}
            if alpha:
                file[f"diffusion_model.{i}.alpha"] = torch.tensor(alpha)
            adds[i] = up @ down * (alpha / 2 if alpha else 1)
        safetensors.torch.save_file(file | (extra or {}), Path(self.folder.name) / name)
        return adds

    def shows(self, model, changes):
        """Draws with the model, and compares with a model that has the changes in its numbers."""
        import torch
        self.enterContext(torch.inference_mode())  # as ComfyUI does it
        x = torch.randn(2, 1500, 6)  # more than goes through in one piece
        bias = [layer.bias for layer in self.net.diffusion_model]
        want = x
        for i, weight in enumerate(self.before):
            want = torch.nn.functional.linear(want, weight + changes.get(i, 0), bias[i])
        model.patch_model(load_weights=False)
        model.inject_model()
        got = self.net.diffusion_model(x)
        model.eject_model()
        self.assertLess((got - want).abs().max().item(), 1e-12)
        plain = self.net.diffusion_model(x)
        self.assertTrue(torch.equal(plain, torch.nn.functional.linear(torch.nn.functional.linear(x, self.before[0], bias[0]), self.before[1], bias[1])), "the model is as before")

    def test_several_loras_work_together(self):
        a, b = self.lora("a.safetensors", 0, 1), self.lora("b.safetensors", 1, alpha=4.0)
        for _ in range(2):
            model, = self.node.add(self.model, json.dumps([["a.safetensors", 0.5], ["b.safetensors", 2.0]]))
            self.shows(model, {0: a[0] * 0.5, 1: a[1] * 0.5 + b[1] * 2})
        model, = self.node.add(self.model, json.dumps([["b.safetensors", 1.0], ["a.safetensors", 0]]))
        self.shows(model, {1: b[1]})

    def test_what_is_no_plain_lora_goes_into_the_model(self):
        import torch
        self.lora("dora.safetensors", 1, extra={"diffusion_model.1.dora_scale": torch.ones(5, 1), "diffusion_model.0.diff_b": torch.ones(8)})
        model, = self.node.add(self.model, json.dumps([["dora.safetensors", 1.0]]))
        self.assertEqual(model.injections, {})
        self.assertEqual(set(model.patches), {"diffusion_model.1.weight", "diffusion_model.0.bias"})

    def test_a_lora_for_another_model_is_refused(self):
        import safetensors.torch
        import torch
        safetensors.torch.save_file({"lora_unet_other.lora_up.weight": torch.ones(2, 2)}, Path(self.folder.name) / "other.safetensors")
        with self.assertRaisesRegex(ValueError, "made for another model"):
            self.node.add(self.model, json.dumps([["other.safetensors", 1.0]]))


if __name__ == "__main__":
    unittest.main()

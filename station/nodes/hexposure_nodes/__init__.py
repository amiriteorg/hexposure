"""Graven's own nodes for ComfyUI. The station copies them into the folder that ComfyUI reads."""

import json
import logging

import comfy.lora
import comfy.lora_convert
import comfy.model_management
import comfy.utils
import comfy.weight_adapter
import folder_paths
import torch
from comfy.patcher_extension import PatcherInjection

from .edit import Clip, Join, PutBack
from .enlarge import Enlarge

PIECE = 1024  # So many of the picture's parts at a time. LTX's widest layer has 1.1 GB of results in Full HD, and all at once would need that again.


class Loras:
    """LoRAs beside a compressed model instead of in it.

    Usually a LoRA is added to the model's numbers. A 4-bit model has to be unpacked for that and packed again, each time a part of it goes to
    the graphics card, and on a card with 12 GB that is in every step. Here the LoRA calculates next to the model, and the results are added.

    ComfyUI has this too (LoraLoaderBypass), and there it is as fast. But that node keeps only the last of several LoRAs, and this one keeps all.
    """

    @classmethod
    def INPUT_TYPES(cls):
        return {"required": {"model": ("MODEL",), "loras": ("STRING", {"tooltip": 'A list as JSON: [["file.safetensors", 1.0], ...]'})}}

    RETURN_TYPES = ("MODEL",)
    FUNCTION = "add"
    CATEGORY = "hexposure"

    def add(self, model, loras):
        new, beside = model.clone(), {}
        names = comfy.lora.model_lora_keys_unet(new.model, {})
        for file, strength in json.loads(loras):
            if not strength:
                continue
            path = folder_paths.get_full_path_or_raise("loras", file)
            found = comfy.lora.load_lora(comfy.lora_convert.convert_lora(comfy.utils.load_torch_file(path, safe_load=True)), names)
            if not found:
                raise ValueError(f"The LoRA {file} is made for another model.")
            inside = {}
            for key, patch in found.items():
                layer = linear(new.model, key) if plain(patch) else None
                if layer is None:
                    inside[key] = patch
                else:
                    up, down, alpha = patch.weights[:3]
                    beside.setdefault(key, Beside(layer)).add(up, down, strength * (1.0 if alpha is None else alpha / down.shape[0]))
            if inside:
                new.add_patches(inside, strength)
            logging.info(f"Graven: {file} at {strength}, {len(found) - len(inside)} parts beside the model and {len(inside)} in it")

        def inject(_):
            if torch.cuda.is_available():
                torch.cuda.reset_peak_memory_stats()
            for one in beside.values():
                one.begin(comfy.model_management.get_torch_device())

        def eject(_):
            for one in beside.values():
                one.end()
            if torch.cuda.is_available():
                free, whole = torch.cuda.mem_get_info()
                logging.info(f"Graven: at most {torch.cuda.max_memory_allocated() / 1e9:.1f} GB used and {torch.cuda.max_memory_reserved() / 1e9:.1f} GB taken of {whole / 1e9:.1f} GB, now {free / 1e9:.1f} GB free")

        if beside:
            new.set_injections("hexposure", [PatcherInjection(inject=inject, eject=eject)])
        return (new,)


class Beside:
    """One layer of the model with all LoRAs for it."""

    def __init__(self, layer):
        self.layer, self.loras, self.here, self.before, self.was = layer, [], [], None, {}

    def add(self, up, down, scale):
        self.loras.append((down, up, scale))

    def begin(self, device):
        if self.before is not None:
            return
        kind = getattr(self.layer.weight, "dtype", None)
        kind = kind if kind in (torch.float16, torch.bfloat16, torch.float32, torch.float64) else None
        self.here = [(down.to(device=device, dtype=kind), up.to(device=device, dtype=kind), scale) for down, up, scale in self.loras]
        self.before, self.was = self.layer.forward, {name: self.layer.__dict__[name] for name in ("forward", "comfy_force_forward") if name in self.layer.__dict__}
        # ComfyUI joins some layers into one faster step. This tells it not to, because it would pass us by.
        self.layer.forward, self.layer.comfy_force_forward = self.forward, True

    def end(self):
        if self.before is None:
            return
        del self.layer.forward, self.layer.comfy_force_forward
        for name, value in self.was.items():
            setattr(self.layer, name, value)
        self.here, self.before = [], None

    def forward(self, x, *more, **named):
        out = self.before(x, *more, **named)
        parts, results = x.reshape(-1, x.shape[-1]), out.view(-1, out.shape[-1])
        for down, up, scale in self.here:
            for some, result in zip(parts.split(PIECE), results.split(PIECE)):
                half = torch.nn.functional.linear(some.to(down.dtype), down)
                result.add_(torch.nn.functional.linear(half, up).to(result.dtype), alpha=scale)
        return out


def plain(patch):
    """An ordinary LoRA. Those with more to them, such as DoRA, need the model's own numbers."""
    return isinstance(patch, comfy.weight_adapter.LoRAAdapter) and patch.weights[3] is None and patch.weights[4] is None and patch.weights[5] is None


def linear(model, key):
    """The layer that a LoRA changes, if it is one that only multiplies."""
    if not isinstance(key, str) or not key.endswith(".weight"):
        return None
    try:
        layer = model.get_submodule(key[: -len(".weight")])
    except AttributeError:
        return None
    # ComfyUI's layer for compressed numbers is no torch.nn.Linear, but it has the same fields.
    return layer if hasattr(layer, "in_features") and hasattr(layer, "out_features") else None


NODE_CLASS_MAPPINGS = {"HexposureLoras": Loras, "HexposureEnlarge": Enlarge, "HexposureClip": Clip, "HexposureJoin": Join, "HexposurePutBack": PutBack}
NODE_DISPLAY_NAME_MAPPINGS = {
    "HexposureLoras": "LoRAs beside the model (Graven)", "HexposureEnlarge": "Enlarge a video (Graven)",
    "HexposureClip": "A piece of a video (Graven)", "HexposureJoin": "Join two pieces of a video (Graven)", "HexposurePutBack": "Put the changes back into the video (Graven)",
}

"""Hexposure's own nodes for ComfyUI. The station copies them into the folder that ComfyUI reads."""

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


class Loras:
    """LoRAs beside a compressed model instead of in it.

    Usually a LoRA is added to the model's numbers. A 4-bit model has to be unpacked for that and packed again, each time a part of it goes to
    the graphics card, and on a card with 12 GB that is in every step. Here the LoRA calculates next to the model, and the results are added.
    The idea and the calculation are ComfyUI's own (LoraLoaderBypass). That node keeps only the last of several LoRAs, and this one keeps all.
    """

    @classmethod
    def INPUT_TYPES(cls):
        return {"required": {"model": ("MODEL",), "loras": ("STRING", {"tooltip": 'A list as JSON: [["file.safetensors", 1.0], ...]'})}}

    RETURN_TYPES = ("MODEL",)
    FUNCTION = "add"
    CATEGORY = "hexposure"

    def add(self, model, loras):
        new, hooks = model.clone(), []
        names = comfy.lora.model_lora_keys_unet(new.model, {})
        weights = set(new.model.state_dict().keys())
        for file, strength in json.loads(loras):
            if not strength:
                continue
            path = folder_paths.get_full_path_or_raise("loras", file)
            found = comfy.lora.load_lora(comfy.lora_convert.convert_lora(comfy.utils.load_torch_file(path, safe_load=True)), names)
            if not found:
                raise ValueError(f"The LoRA {file} is made for another model.")
            beside, inside = comfy.weight_adapter.BypassInjectionManager(), {}
            for key, patch in found.items():
                if plain(patch) and key in weights:
                    beside.add_adapter(key, patch, strength)
                else:
                    inside[key] = patch
            if inside:
                new.add_patches(inside, strength)
            beside.create_injections(new.model)
            hooks += beside.hooks
            logging.info(f"Hexposure: {file} at {strength}, {len(beside.hooks)} parts beside the model and {len(inside)} in it")

        def inject(_):
            for hook in hooks:
                hook.inject()

        def eject(_):
            # Two LoRAs can change the same part. The last one that came has to go first.
            for hook in reversed(hooks):
                hook.eject()
                hook._move_adapter_weights_to_device(torch.device("cpu"))

        if hooks:
            new.set_injections("hexposure", [PatcherInjection(inject=inject, eject=eject)])
        return (new,)


def plain(patch):
    """An ordinary LoRA. Those with more to them, such as DoRA, need the model's own numbers."""
    return isinstance(patch, comfy.weight_adapter.LoRAAdapter) and patch.weights[4] is None and patch.weights[5] is None


NODE_CLASS_MAPPINGS = {"HexposureLoras": Loras}
NODE_DISPLAY_NAME_MAPPINGS = {"HexposureLoras": "LoRAs beside the model (Hexposure)"}

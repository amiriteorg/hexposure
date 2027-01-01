#!/usr/bin/env python3
"""Numbers from the reference (Hugging Face diffusers) to check our Kandinsky 6 against.

  kandinsky6_reference.py transformer <model folder> <out folder> [--start] [--dtype bf16]   inputs, and the result of one step
  kandinsky6_reference.py sound <model folder> <out folder> --wav <file>                     a real sound as latents, and back
  kandinsky6_reference.py compare <out folder> [names]                                       our results next to them
"""
import argparse, struct, sys
from pathlib import Path

import numpy as np


def save(path, a):
    a = np.ascontiguousarray(np.asarray(a, dtype=np.float32))
    with open(path, "wb") as f:
        f.write(struct.pack("<q", a.ndim) + struct.pack(f"<{a.ndim}q", *a.shape[::-1]) + a.tobytes())


def load(path):
    raw = Path(path).read_bytes()
    rank = struct.unpack_from("<q", raw)[0]
    shape = struct.unpack_from(f"<{rank}q", raw, 8)[::-1]
    return np.frombuffer(raw, np.float32, offset=8 + 8 * rank).reshape(shape)


def transformer(a):
    import torch
    from diffusers import Kandinsky6Transformer3DModel, PiflowScheduler

    torch.manual_seed(1)
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    dtype = torch.bfloat16 if a.dtype == "bf16" else torch.float32
    model = Kandinsky6Transformer3DModel.from_pretrained(f"{a.model}/transformer", torch_dtype=dtype).to(a.device).eval()
    frames, height, width, tokens = a.frames, a.height, a.width, 23
    length = int(np.ceil(((frames - 1) * 4 + 1) / 24 * 44100 / 1024))
    x = torch.randn(1, frames, height, width, 16)
    audio = torch.randn(1, length, 40)
    text = torch.randn(1, tokens, 3584) * 3
    pooled = torch.randn(1, 768)
    start = torch.randn(1, 1, height, width, 16)
    scheduler = PiflowScheduler.from_pretrained(f"{a.model}/scheduler")
    scheduler.set_timesteps(10)
    t = scheduler.timesteps[a.step]
    scheduler.set_begin_index(a.step)
    other = PiflowScheduler.from_pretrained(f"{a.model}/scheduler")
    other.set_timesteps(10)
    other.set_begin_index(a.step)
    video, kinds, places = x, None, None
    (out / "start.bin").unlink(missing_ok=True)
    if a.start:
        video = torch.cat([x, start], 1)
        kinds = torch.zeros(1, frames + 1, dtype=torch.long, device=a.device)
        kinds[:, -1] = 1
        places = (torch.tensor([*range(frames), 0], device=a.device), torch.arange(height // 2, device=a.device), torch.arange(width // 2, device=a.device))
        save(out / "start.bin", start[0].permute(3, 0, 1, 2))
    mask = torch.zeros(1, video.shape[1], height, width, 1)
    if a.start:
        mask[:, -1] = 1
    put = lambda v: v.to(a.device, dtype)
    with torch.no_grad():
        v, s = model(hidden_states=put(torch.cat([video, torch.zeros_like(video), mask], -1)), audio_hidden_states=put(audio), encoder_hidden_states=put(text),
                     pooled_projections=put(pooled), timestep=t.expand(1).to(a.device), visual_rope_pos=places, visual_token_type_ids=kinds, return_dict=False)
    v, s = v.float().cpu(), s.float().cpu()
    sigma, sigma_next = float(scheduler.sigmas[a.step]), float(scheduler.sigmas[a.step + 1])
    after, sound = scheduler.step(v, t, video, return_dict=False)[0][:, :frames], other.step(s, t, audio, return_dict=False)[0]
    save(out / "sigma.bin", [sigma, sigma_next])
    save(out / "x.bin", x[0].permute(3, 0, 1, 2))
    save(out / "audio.bin", audio[0])
    save(out / "text.bin", text[0])
    save(out / "pooled.bin", pooled[0])
    save(out / "video_want.bin", ((x - after) / (sigma - sigma_next))[0].permute(3, 0, 1, 2))
    save(out / "audio_want.bin", ((audio - sound) / (sigma - sigma_next))[0])
    print("sigmas", sigma, sigma_next, "video", tuple(x.shape), "sound", tuple(audio.shape))


def sound(a):
    import torch, wave
    from diffusers.models.autoencoders.autoencoder_mmaudio import MMAudioVAE
    from diffusers.models.autoencoders.mmaudio_vocoder import MMAudioVocoder

    torch.backends.mkldnn.enabled = False  # its grouped convolution fails on Apple processors
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    with wave.open(a.wav) as f:
        assert f.getframerate() == 44100 and f.getsampwidth() == 2 and f.getnchannels() == 1, "44.1 kHz, 16 bits, one channel"
        samples = np.frombuffer(f.readframes(f.getnframes()), np.int16).astype(np.float32) / 32768
    samples = torch.from_numpy(samples[: len(samples) // 1024 * 1024].copy())[None]
    vae = MMAudioVAE.from_pretrained(f"{a.model}/audio_vae", torch_dtype=torch.float32).eval()
    vocoder = MMAudioVocoder.from_pretrained(f"{a.model}/vocoder", torch_dtype=torch.float32).eval()
    with torch.no_grad():
        z = vae.encode(samples).latent_dist.mode()
        mel = vae.decode(z, return_dict=False)[0]
        back = vocoder(mel, return_dict=False)[0]
    save(out / "latents.bin", z[0].T * 0.417)
    save(out / "mel_want.bin", mel[0])
    save(out / "sound_want.bin", back[0, 0])
    print("latents", tuple(z.shape), "mel", tuple(mel.shape), "samples", tuple(back.shape))


def compare(folder, names):
    worst = 0
    for name in names:
        want, got = load(Path(folder) / f"{name}_want.bin"), load(Path(folder) / f"{name}_out.bin")
        if want.size != got.size:
            print(name, "sizes differ", want.shape, got.shape)
            worst = 1
            continue
        got = got.reshape(want.shape)
        error = float(np.sqrt(((want - got) ** 2).mean() / (want**2).mean()))
        worst = max(worst, error)
        print(f"{name}: relative error {error:.2e}, largest {np.abs(want - got).max():.3e}, typical value {np.sqrt((want ** 2).mean()):.3f}")
    return worst


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("part")
    p.add_argument("model")
    p.add_argument("out", nargs="*")
    p.add_argument("--start", action="store_true")
    p.add_argument("--dtype", default="f32")
    p.add_argument("--wav")
    p.add_argument("--device", default="cpu")
    p.add_argument("--step", type=int, default=0)
    p.add_argument("--frames", type=int, default=5)
    p.add_argument("--height", type=int, default=16)
    p.add_argument("--width", type=int, default=24)
    a = p.parse_args()
    if a.part == "compare":
        sys.exit(compare(a.model, a.out or ["video", "audio"]) > 0.05)
    a.out = a.out[0]
    {"transformer": transformer, "sound": sound}[a.part](a)

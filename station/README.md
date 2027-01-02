# Your computer's graphics card, from the app

The app can send its work to a Windows computer with an NVIDIA card. You write, choose and add LoRAs on the phone. The
computer draws, and the result comes into the app's gallery. It works from everywhere, not only at home.

## Set it up

You need, on the computer:

- Windows 11 and an NVIDIA card. So far it has been tried on one computer: a laptop with an RTX 5070 Ti (12 GB) and 32 GB
  of ordinary memory. Smaller cards are untried.
- [Tailscale](https://tailscale.com/download), signed in. It is a private line between your own devices, free for people.
- [git](https://git-scm.com/downloads/win) and [uv](https://docs.astral.sh/uv/getting-started/installation/).
- The graphics driver 580 or newer. Older ones from 570 on work too, but take two to three times as long: ComfyUI's fast code for compressed
  models needs the newer one. Install it later if you like. The station notices it, and gets the PyTorch that goes with it.
- 15 GB for the programs, and room for the models: 12 to 37 GB each.

On the phone you need Tailscale with the **same account**, switched on.

Then run this in PowerShell, not as an administrator. It downloads the script, and you can read it before you start it:

```powershell
curl.exe -fsSLo install.ps1 https://raw.githubusercontent.com/amiriteorg/graven/main/station/install.ps1
powershell -ExecutionPolicy Bypass -File install.ps1
```

At the end it prints an address, `https://your-computer.your-network.ts.net:4390`. Open that address on the phone and tap
**Use … in Graven**. You can also type it in the app, under Settings, *Your computers*.

## What it can do

| | For | Download |
| --- | --- | --- |
| LTX-2.5 | Video with sound, from words or from a first and last picture | 26 GB |
| Wan 2.2 14B | Video from a picture, with the most LoRAs on Civitai | 37 GB |
| Wan 2.2 14B | Video from words | 37 GB |
| Krea 2 Turbo | Photographic pictures | 19 GB |
| Z-Image Turbo | Fast pictures with readable words in them | 12 GB |
| Qwen Image Edit 2511 | Changes a picture by a sentence | 31 GB |
| Bernini-R | Changes a video by a sentence, up to 20 seconds of it | 23 GB |
| Writer (Qwen3.5 9B) | Writes your sentence out for the chosen model and LoRAs | 7.3 GB |
| SeedVR2 | Draws a finished picture or a photo again, up to 8K | 8.8 GB |
| RelayVSR | Draws a finished or your own video again, up to 4K and about five minutes long | 5.3 GB |
| SDXL | Illustrious, Pony, NoobAI and the rest, from Civitai or Hugging Face | about 7 GB each |

You download all of it from the phone, and the computer fetches it itself. LoRAs come from Hugging Face, civitai.com and
civitai.red. A LoRA for Wan 2.2 has two halves. The app finds the second one, and gives each half to the right model.

## How it works

`station.py` is a small server. It keeps the models, the downloads and the queue. For the drawing it starts
[ComfyUI](https://github.com/Comfy-Org/ComfyUI) with the workflows in `recipes.py`, and ends it after ten idle minutes, so
that the card is free for games again. The only custom nodes it loads are its own, [nodes/hexposure_nodes](nodes/hexposure_nodes/__init__.py).

- The server listens only on the computer itself, at 127.0.0.1:4390. Tailscale makes it reachable for your own devices.
- It lets in only the Tailscale account that set it up. Other people in the same Tailscale network are turned away.
- Your keys for Hugging Face and Civitai stay on the phone. They travel with a download, the computer keeps them in its
  memory only, and it sends each key only to its own site.
- Your own photos and videos that you change or make larger go to the computer as well, and are deleted there after a week.
- Results stay on the computer for a week after the phone has them.
- The computer doesn't fall asleep while it works. It can't be woken from far away, so leave it on and plugged in.

Everything is in `%LOCALAPPDATA%\Graven`, with the models in `data\models`. Computers that were set up before January 2027 keep their
folder `Hexposure` there. Two things are outside: a shortcut in the start-up
folder, and one line in Tailscale's list of served programs.

## Update and remove

The app says when the computer has a version that is too old for it, and updates it with one tap. That gets the newest
`station` folder from this repository. You can also run `install.ps1` again.

```powershell
powershell -ExecutionPolicy Bypass -File install.ps1 -Remove
```

That stops it and takes away the two things outside. Then delete the folder, if you don't want the models any more.

## Troubles

| The app says | Try |
| --- | --- |
| It can't be found | Switch on Tailscale on the phone |
| It doesn't answer | Wake the computer and sign in to Windows once. It starts with your desktop |
| The computer ran out of memory | Close games and other programs that use the graphics card, or choose *Quick* |
| The disk is too full | 12 GB always stay free, because Windows needs them while a large model works. Delete models in the app under *Yours* |

In the app, *Settings, Your computers, Copy its report* has what a bug report needs. From a terminal, `tools/ask.py` asks the
same things as the app, and measures.

Tests: `python -m unittest discover -s tests` in this folder, with the Python in `%LOCALAPPDATA%\Graven\python`.
Our own node has its own test, because it needs ComfyUI: `COMFY=path/to/ComfyUI python nodes/test_nodes.py`. It needs no graphics card.

<picture><source media="(prefers-color-scheme: dark)" srcset="brand/Horizontal-Bone.svg"><img src="brand/Horizontal.svg" alt="Graven" width="320"></picture>

# Graven

Makes pictures and videos on an Android phone, on the AI processor of its Snapdragon chip or on the graphics card of your own
computer. Nothing you write or make goes to anybody else.

![Four screens of the app: a changed picture, the text that the model reads, a picture being drawn, and a video being changed](docs/pictures/app.jpg)

- **Video with sound** from words or from a photo, with LTX-2.5 and Kandinsky 6 Lite, which also speaks. Without sound: Wan 2.2
  5B and 14B.
- **Pictures** with FLUX.2 Klein, Z-Image, FLUX.3 Image Klein, Qwen Image 2.1 and Krea 2, and with SDXL and Stable
  Diffusion 1.5 models from Civitai.
- **Changing pictures and videos**: say what should be different. Take something away, swap it, add somebody, or show a second picture of what it should
  look like. The app can change one picture of a video first, and the whole video then follows it. Only what you asked for is new, the rest stays as it was
  filmed. Videos need the computer, and can be up to 20 seconds long.
- **Your words, written out for each model.** Every model learned from another kind of text. Write one sentence, and a language model on your computer turns it into
  what the chosen model and LoRAs understand best. You can read it, change it, or switch it off.
- **Exact sizes**: ten shapes from 9:16 to 21:9, each with the size that comes out, or a width and height of your own. What begins with your photo keeps its shape, and nothing of it is cut off.
- **Larger and sharper**: a finished picture becomes up to 8K, a video up to 4K, and so do your own photos and videos. This needs
  the computer. Smaller pictures also work on the phone alone.
- **Models and LoRAs** straight from Hugging Face, Civitai and Civitai Red. The app reads the start of each file before
  it downloads it, and says if the phone can use it.
- **Your computer's graphics card, from the app.** A Windows computer with an NVIDIA card does the same work faster, larger and
  with more LoRAs, also when you aren't at home. [How to set it up](station/README.md).

![Three videos before and after: a dog becomes a red panda, a hat from another picture, a bottle becomes a vase of tulips](docs/pictures/edits.jpg)

One moment from each of three videos, before and after, changed on a laptop. The people don't exist. [Watch them](https://huggingface.co/Apostate-Research/Bernini-R-w4a8-ComfyUI).

**Status, 2 January 2027: early.** There is a [test build](https://github.com/amiriteorg/graven/releases) for people who don't mind problems.

- **On a computer** it works well. That is a laptop with an RTX 5070 Ti (12 GB), the only one it has been tried on. Z-Image draws in six seconds, and Qwen Image Edit changes a picture in 17.
  LTX-2.5 makes five seconds of video with sound in 30 to 60 seconds, and in Full HD in under three minutes. Wan 2.2 14B makes a picture move in one to two minutes. Five seconds of a video are changed
  in two and a half to six minutes.
- **On the phone alone** it is an experiment. The first video on a phone's AI processor was made on 1 January, on a OnePlus 15: five seconds at 544 × 736 with Wan 2.2 5B, in less than three and a half
  minutes. It had lines through the middle, and two such videos in a row made the phone very hot. The causes that we found are repaired, and the same video is now about a third of the work, but nobody
  has tried that on a phone yet. LTX-2.5 and Kandinsky 6 Lite haven't run on one either.

The [measurements](docs/findings.md) say how each number came about, and what went wrong. The app was called Hexposure until January 2027.

It is made for the Snapdragon 8 Elite Gen 5 with 16 GB memory (OnePlus 15). Phones with the 8 Elite, 8 Gen 3 and 8 Gen 2
have the needed processor too, but less memory and speed.

## How it is built

| Part | What it does |
| --- | --- |
| `native/` | The engine: [stable-diffusion.cpp for Qualcomm devices](https://github.com/happyyzy/stable-diffusion.cpp), our changes as patches in `native/patches`, and `bridge.cpp` between it and Kotlin. `native/words` is the small prompt helper on [llama.cpp](https://github.com/ggml-org/llama.cpp) |
| `core/` | The model list, file headers, Hugging Face and Civitai, downloads, and the plan for each job. Plain Kotlin with tests |
| `app/` | The Android app. The engine runs in a process of its own, so a model that is too large can't close the app |
| `station/` | The server for your own computer: models, downloads, the queue, and the workflows for ComfyUI. Python with tests |
| `brand/` | The mark, the name and the colours |
| `tools/` | Builds, and the tests that need no phone: a dry run of the AI processor's driver, and Qualcomm's simulator |

The model list is `core/src/main/resources/catalogue.json`. `python3 tools/catalogue.py --write` pins every file to one
version with its SHA-256.

## Build it

The engine needs Linux on x86-64 with Docker, and the phone's AI programs need Qualcomm's free Hexagon SDK 6.7 in
`build-env/`.

```sh
git submodule update --init --recursive
tools/patches.sh apply
tools/build-native.sh android
tools/apk.sh phone
```

With `HOST=root@server tools/apk.sh phone`, the engine is built on a server and the app here.

## Tests

```sh
./gradlew :core:test                        # fast, without a network
./gradlew :app:connectedPhoneDebugAndroidTest   # on a phone or emulator: writes videos and reads them back, and the download list
sh tools/test-native.sh                     # how large pictures are cut into pieces, with the real engine code
HEXPOSURE_ONLINE=1 ./gradlew :core:test     # also asks Hugging Face and Civitai, and reads every model's header
sh tools/build-words.sh test [FILE.gguf]     # the small prompt helper, with a model if there is one
python3 tools/testlog.py
(cd station && python -m unittest discover -s tests)   # the computer's server, with a stand-in for ComfyUI. Needs aiohttp
```

[docs/findings.md](docs/findings.md) has what we learned: which models fit, their settings, and what isn't known yet.
Samples and the model list are also on [Hugging Face](https://huggingface.co/Apostate-Research/graven).

## Licence

GPL-3.0-or-later for the app. stable-diffusion.cpp, llama.cpp and ggml are MIT. Every model has its own licence, which the app shows
before the download. See `NOTICE`.

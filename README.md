# Hexposure

Makes pictures and videos on an Android phone, on the AI processor of its Snapdragon chip. Nothing you write or make
leaves the phone.

- **Video with sound** from words or from a photo, with LTX-2.5. Smaller and slower choices: Wan 2.2 5B and 14B.
- **Pictures** with FLUX.2 Klein, Z-Image, FLUX.3 Image Klein, Qwen Image 2.1 and Krea 2, and with SDXL and Stable
  Diffusion 1.5 models from Civitai.
- **Editing**: change a photo by describing it. Animate any picture, and go on from the end of a video.
- **Models and LoRAs** straight from Hugging Face, Civitai and Civitai Red. The app reads the start of each file before
  it downloads it, and says if the phone can use it.

**Status, 1 January 2027: early.** The app works from start to finish in an emulator, on its ordinary processor. Nobody has
run it on a phone's AI processor yet, so the speed is unknown. There is a [test build](https://github.com/amiriteorg/hexposure/releases) for
people who don't mind problems.

It is made for the Snapdragon 8 Elite Gen 5 with 16 GB memory (OnePlus 15). Phones with the 8 Elite, 8 Gen 3 and 8 Gen 2
have the needed processor too, but less memory and speed.

## How it is built

| Part | What it does |
| --- | --- |
| `native/` | The engine: [stable-diffusion.cpp for Qualcomm devices](https://github.com/happyyzy/stable-diffusion.cpp), our changes as patches in `native/patches`, and `bridge.cpp` between it and Kotlin |
| `core/` | The model list, file headers, Hugging Face and Civitai, downloads, and the plan for each job. Plain Kotlin with tests |
| `app/` | The Android app. The engine runs in a process of its own, so a model that is too large can't close the app |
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
./gradlew :app:connectedPhoneDebugAndroidTest   # writes videos on a phone or emulator and reads them back
./gradlew :core:test                        # fast, without a network
HEXPOSURE_ONLINE=1 ./gradlew :core:test     # also asks Hugging Face and Civitai, and reads every model's header
python3 tools/testlog.py
```

[docs/findings.md](docs/findings.md) has what we learned: which models fit, their settings, and what isn't known yet.
Samples and the model list are also on [Hugging Face](https://huggingface.co/Apostate-Research/hexposure).

## Licence

GPL-3.0-or-later for the app. stable-diffusion.cpp and ggml are MIT. Every model has its own licence, which the app shows
before the download. See `NOTICE`.

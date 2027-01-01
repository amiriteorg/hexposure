# What we found

Everything here was checked between 31 December 2026 and 1 January 2027. **Measured** means that we ran it ourselves.
**Read** means that it is on the maker's page. Nothing has been measured on a phone yet.

## Which video model

| Model | Why, or why not | Licence |
| --- | --- | --- |
| **LTX-2.5 distilled** (22B) | Our main model. Picture and sound together, from words or a start picture. Nearest to MiniMax H3 among the models that the EU may use | LTX-2.x Community: free for companies under $10 million a year |
| **Wan 2.2 5B** (FastWan, 3 steps) | The light choice. No sound | Apache 2.0 |
| **Wan 2.2 14B, picture to video** (4 steps) | Strong movement, but two files of 8.6 GB and no sound | Apache 2.0 |
| **Kandinsky 6.0 Lite, distilled** | Next to try: 5 seconds with sound at 864 × 480 in a file of 3.25 GB (`kabachuha/Kandinsky-6.0-Lite-distill-5s-int8-convrot`). The engine doesn't know it yet | MIT |
| **Wan 2.2 Animate 2** (14B) | Later: a character that moves like somebody in another video. The engine doesn't know it yet | Apache 2.0 |
| **MiniMax H3** | Not used. Its licence leaves out the EU, the UK, South Korea and the US, also for the finished videos | MiniMax |
| **MAGI-2** | 965 GB | |
| **Stand-In** | Only for Wan's models that start from words | Apache 2.0 |

## Files that the AI processor can read

The Hexagon part of ggml reads `Q4_0`, `Q8_0` and `MXFP4` in GGUF files, and `F8_E4M3`, `ConvRot W8A8` and
`ConvRot W4A4` in safetensors files. It can't read the K types of GGUF (`Q4_K_M` and so on), or the `W4A8` files with a
codebook. Those need a conversion first. `core/.../Detect.kt` has the rules, and the app applies them before a download.

The exact files, with version, size and SHA-256, are in `core/src/main/resources/catalogue.json`.

## Settings that matter

| Model | Setting | Checked |
| --- | --- | --- |
| LTX-2.5 distilled | 8 steps at `1.0, 0.99375, 0.9875, 0.98125, 0.975, 0.909375, 0.725, 0.421875, 0.0`, Euler, no guidance | Measured: clearly better than the engine's own schedule |
| LTX-2.5, second pass | The ×2 enlarger, then 3 steps at `0.85, 0.725, 0.421875, 0.0` | Measured: 384 × 256 became a sharp 768 × 512 with steady movement |
| LTX-2.5, two steps | The LoRA `lvladikov/LTX-2.5-Stage1-Distill-2step-LoRA` with `1.0, 0.909375, 0.0`. Its maker calls it good for previews only | Being tried |
| Qwen Image 2.1 Turbo | `1.0, 0.978453, 0.95418, 0.926626, 0.89508, 0.845148, 0.704534, 0.414568, 0.0` | Measured: the engine's own schedule gives a bad picture. This one is being tried |
| FLUX.2 Klein 4B, Z-Image Turbo, FLUX.3 Image Klein | 4, 8 and 4 steps | Measured at 4 bits and 512 × 512: very good, very good, and good with a slight texture |
| FLUX.2 Klein 4B, editing | Same model, with a photo and "make it winter" | Measured: very good |

## What we changed in the engine

The changes are in `native/patches`. What they do for LTX-2.5:

- **Working memory** of the video model fell from 28 GB to 0.7 GB, by cutting the calculation into parts at the right places.
- **No step falls back** to the phone's ordinary processor in the video model, also with a LoRA. Before, each fallback
  copied the data out and back again.
- **Several steps became one** on the AI processor: normalising and turning the attention's keys, scaling and shifting,
  adding a scaled result, and the two halves of the feed-forward part. That saves trips to the phone's memory.
- **The text model** can be read from storage in 50 parts, so its 15 GB never have to be in memory together.
- **Progress** has a kind now (loading, drawing, tiles), so the app can say what is going on.

Checked without a phone: real pictures on a server, a dry run of the whole job with a stand-in for the phone's driver,
and the changed steps in Qualcomm's simulator for the newest processor (v81) against plain C. The largest difference so
far was 4.4 in 100,000.

## Faults in others' code that we met

Not reported yet.

- LTX-2.5 files in BF16 crash the engine.
- The ordinary-processor attention reads F16 wrongly.
- Converting a file squeezes the shape of its norm weights.
- The text model always calculates 1,024 places, also for a short text.
- While a file loads, the engine holds a lock and looks for progress only every 200 ms.
- The debug listing of the scheduler writes past the end of its buffer.

## What is not known yet

- The real speed on a Snapdragon 8 Elite Gen 5. The times in the app are guesses until the phone has made something.
- How warm the phone gets, and if it then slows down, during a video of several minutes.
- If a phone with 16 GB keeps the app alive while LTX-2.5 (21.5 GB) is read from storage again and again.

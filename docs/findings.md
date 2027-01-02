# What we found

Everything here was checked between 31 December 2026 and 2 January 2027. **Measured** means that we ran it ourselves.
**Read** means that it is on the maker's page. Only one job has been measured on a phone so far. The other measurements are
from computers.

## The first video from a phone

OnePlus 15 (Snapdragon 8 Elite Gen 5, 16 GB), version 0.1.0, Wan 2.2 5B with 3 steps, 544 × 736, 121 frames. It took at most
3 minutes and 26 seconds, from the times of two files. We have no log of it yet, so we can't say what each part took.

It had a line down the middle, one across, and looked soft. The line is explained and repaired:

- The decoder wanted 5.7 GB in one go, and the phone refused. The engine then tried again with four pieces of exactly half the
  width and height. Its sum for the overlap of the pieces gave **zero** there, so nothing hid the joins. We measured the jump
  in the phone's video: 17 and 19 at the lines, 2.3 elsewhere. `native/tests/tiling.cpp` shows the fault and the repair.
- The app now asks for one frame at a time from the start, which needs a third of the memory, and no pieces.

The softness has a second cause: we had used the wrong sampler. See Wan 2.2 5B under the settings below.

## The phone got too hot

On 1 January 2027 two videos with Wan 2.2 5B, one after the other, made the same phone very hot. The app was closed and the screen
showed faults. After a restart the phone was fine.

What we found in our version 0.1.1:

- **The AI processor never rested.** The engine asked for the highest clock of the AI processor, its matrix unit and the
  memory, and switched sleep off. It asked when the first picture or video began, and kept it until the app was closed. So the
  phone stayed at full power between two videos, and also when it did nothing at all.
- **The app never looked at the heat.** Nothing slowed it down or stopped it.

Why Android closed the app isn't proven. Heat is likely, and too little memory is possible. We also don't know what made the
screen glitch. The app kept no record, which is a fault too.

What version 0.1.2 does:

| Battery | Or Android says | The AI processor |
| --- | --- | --- |
| below 37 °C | nothing | fast, one level below the highest clock |
| from 37 °C | light | steady |
| from 40 °C | moderate | slow |
| from 42 °C | severe | waits, and the app says so. It goes on below 39 °C |
| from 46 °C | critical | the app ends the work and frees the memory |

- It looks every 3 seconds, and can wait in the middle of a step. A step can take a minute.
- Between two jobs, and after the last one, the AI processor rests.
- Settings, "Copy the report" has the heat, the free memory and the step of the last jobs, and Android's reason each time
  that the app was closed.

Checked: the waiting, the slower levels and the numbers afterwards in Qualcomm's simulator and with our stand-in for the phone's driver,
and the whole behaviour of the app on an emulator with made-up heat. **Not checked on a phone yet**, also not how much slower it is.

## Memory that turning it into a video needs

Measured with the stand-in for the phone's driver. The model itself comes on top.

| Model, size | All at once | The engine's own parts | Our parts |
| --- | --- | --- | --- |
| Wan 2.2 5B, 544 × 736, 5 s | 5.7 GB | 6.3 GB | **1.8 GB** |
| Wan 2.2 5B, 1280 × 704, 5 s | | 11.4 GB | **3.6 GB** |
| Wan 2.2 5B, 544 × 736, with the super decoder | | | **0.6 GB** |
| Wan 2.2 5B, 1280 × 704, with the super decoder | | | **1.4 GB** |
| Wan 2.2 14B, 832 × 480, 5 s | | fails, see below | **1.0 GB** |
| LTX-2.5, 832 × 480, 5 s | 5.3 GB | 1.3 GB | 1.3 GB |
| LTX-2.5, 1280 × 704, 10 s | | 2.7 GB | 2.7 GB, or 1.2 GB in pieces |

The finished frames take ordinary memory too: 3.3 GB for ten seconds at 1280 × 704. The engine held them twice while it
joined the parts. Now it holds them once.

## Which video model

| Model | Why, or why not | Licence |
| --- | --- | --- |
| **LTX-2.5 distilled** (22B) | Our main model. Picture and sound together, from words or a start picture. Nearest to MiniMax H3 among the models that the EU may use | LTX-2.x Community: free for companies under $10 million a year |
| **Wan 2.2 5B** (FastWan, 3 steps) | The light choice. No sound | Apache 2.0 |
| **Wan 2.2 14B, picture to video** (4 steps) | Strong movement, but two files of 8.6 GB and no sound | Apache 2.0 |
| **Kandinsky 6.0 Lite, distilled** (3B) | Small in memory: a file of 3.25 GB, with sound and lip movement, from words or a start picture. In Quick and Good it is less work than our first clip with Wan, see the next table. In the app since version 0.1.3 | MIT |
| **Wan 2.2 Animate 2** (14B) | Later: a character that moves like somebody in another video. The engine doesn't know it yet | Apache 2.0 |
| **MiniMax H3** | Not used. Its licence leaves out the EU, the UK, South Korea and the US, also for the finished videos | MiniMax |
| **MAGI-2** | 965 GB | |
| **Stand-In** | Only for Wan's models that start from words | Apache 2.0 |

### How much work each one is

Counted in a dry run of the whole clip, 5 seconds long where nothing else is said, with everything that the app asks for: text, steps and
decoder. A unit of work is a multiplication, and the phone is faster at some than at others, so **this is not a measured time**. The clip from a
phone with Wan 2.2 5B is 1.

| Model and quality | Size | Work | Of that, turning it into pictures |
| --- | --- | --- | --- |
| Wan 2.2 5B, Good, with its own decoder (until 0.1.4) | 544 × 736 | 1 | **65%** |
| Wan 2.2 5B, Good, with the super decoder (since 0.1.5) | 544 × 736 | **0.37** | 1% |
| Wan 2.2 5B, Best, with the super decoder | 1280 × 704 | 1.2 | 1% |
| LTX-2.5, Fast (two steps) | 768 × 448 | 0.35 | 27% |
| LTX-2.5, Good (two passes) | 768 × 448 | 0.7 | 13% |
| LTX-2.5, Best (two passes) | 1280 × 704 | 2 | 12% |
| Kandinsky 6.0 Lite, Quick (6 steps), 3 seconds | 544 × 304 | 0.3 | 1% |
| Kandinsky 6.0 Lite, Quick (6 steps) | 544 × 304 | 0.5 | 1% |
| Kandinsky 6.0 Lite, Good (two passes) | 816 × 432 | 0.9 | 1% |
| Kandinsky 6.0 Lite, Best (two passes) | 1008 × 576 | 2.5 | 1% |

**An earlier version of this table was wrong.** It left out the decoders of Wan and LTX-2.5, and our stand-in counted a convolution over time as if
it had 3 channels instead of up to 1,024. So it said that Kandinsky in Good is 2.9 times as much work as the Wan clip. It is less work.

LTX-2.5 looks at blocks of 32 × 32 dots and 8 frames, Kandinsky at blocks of 16 × 16 dots and 4 frames. That's eight times as
many blocks, and the work grows faster than their number. LTX-2.5 also has to read its 21.5 GB from storage in every step, which
this table leaves out.

## LTX-2.5 on a laptop's graphics card

**Measured** on 1 and 2 January 2027 on an RTX 5070 Ti Laptop (12 GB) with 32 GB of ordinary memory, through the station and
ComfyUI 0.50.0. The model is the 4-bit file (12.5 GB), the text model too (10.6 GB). 24 pictures a second, with sound. "Before" is
driver 576.65 with PyTorch 2.11 for CUDA 12.8, "now" is driver 617.42 with PyTorch 2.14.1 for CUDA 13.0. Nothing else changed:

| | Size | Length | Before | Now |
| --- | --- | --- | --- | --- |
| Quick | 768 × 448 | 5 s | 1:33 | 0:28 |
| Good | 1024 × 576 | 5 s | 2:00 | 0:39 |
| Good, when nothing is loaded yet | 1024 × 576 | 5 s | 2:27 | 0:58 |
| Good | 1024 × 576 | 10 s | 3:24 | 1:14 |
| Best | 1280 × 704 | 5 s | 2:46 | 0:55 |
| Full HD | 1920 × 1080 | 5 s | 6:09 | 2:40 |
| Good, from a picture | 1024 × 576 | 5 s | 2:00 | 0:41 |

Some runs had a description that was read already, so the time for reading a new one is added here: 7 seconds before, and 5 seconds for Best now.
One run for each number. They vary by a few seconds.

- **The graphics driver was the largest brake of all.** Compressed models need Comfy Kitchen, ComfyUI's library with its own code for the
  graphics card. ComfyUI uses that code only when PyTorch is made for CUDA 13, and that needs a driver from 580 on. With an older one it
  calculates with ordinary PyTorch operations and says so only in its log (`backend cuda: 'available': True, 'disabled': True`). The new driver
  made everything here 1.8 to 3.3 times as fast. Judged by eye in four pictures and ten videos, they are as good as before.
- We took the Studio driver 617.42 of October 2026, not the newest one. For 621.40 and 621.47
  [Wccftech](https://wccftech.com/nvidia-geforce-driver-621-47-bugs-ssd-writes-crashes-screen-flicker/amp/) collected reports of crashes and flicker.

The numbers in the rest of this chapter are from the slower way.

- **The older decoder is the better one here.** LTX-2.5 comes with two: `video-vae`, a small diffusion model, and `video-vae-conv`, an ordinary one.
  From the same latents the ordinary one made sharper hair, twigs and wool (20 to 30% more fine detail, measured with a Laplace filter), and it is
  much faster. A clip with its own noise in each piece also goes soft where two pieces overlap, and the ordinary one has no noise.

  | 5 s of | Diffusion decoder | Ordinary decoder |
  | --- | --- | --- |
  | 1024 × 576 | 57 s | 6 s |
  | 1280 × 704 | 77 s | 9 s |
  | 1920 × 1080 | 207 s | 41 s, and 44 to 45 s in pieces of 1088 or 1280 dots |

- **LoRAs belong beside a 4-bit model, not in it.** ComfyUI usually adds a LoRA to the model's numbers. A 4-bit model has to be unpacked and packed
  again for that, each time a part of it goes to the card, and with 12 GB that is in every step. ComfyUI also has a node that lets the LoRA calculate
  beside the model, `LoraLoaderBypass`, but of several LoRAs it keeps only the last. Ours in `station/nodes` keeps all. Seconds for each step, for
  eight seconds of 1024 × 576:

  | | First pass | Second pass |
  | --- | --- | --- |
  | No LoRA | 8.6 | 25 |
  | One LoRA in the model | 16 | 39 |
  | One LoRA beside it, with ComfyUI's node | 7.9 | 26 |
  | One LoRA beside it, with our node | 8.7 | 26 |
  | Two LoRAs beside it, with our node | 9.0 | 28 |

- **Leave 1 GB of the card free.** ComfyUI fills the card with parts of the model up to the edge. On Windows, a little too much doesn't fail. It moves
  something to ordinary memory, and every step takes three to four times as long: 78 s instead of 26 s with one LoRA, and 100 s instead of 28 s with two.
  It happened only with LoRAs and eight seconds, and not when ComfyUI had just started, so it is easy to miss. With `--vram-headroom 1` it didn't
  happen again in seven runs, and the runs that were fast before stayed as fast.
- **Full HD needs a cut.** The model draws in steps of 32, so 1088 lines, and the first two are often wrong: a thin line along the top. We cut it to 1080.
- **Quick means smaller, not fewer passes.** One pass at the full size took as long as two passes at half and full size.
- **The swap file grows by 10 to 14 GB** while the model works, and shrinks again within minutes after ComfyUI ends. With less free space on the disk than that, the job fails.
- **Full HD has a fine woven pattern in dark water.** It is there with the old and with the new driver, from the same seed, so the fast code doesn't
  make it. We haven't looked for the cause yet.
- PyTorch for CUDA 12.6 has no code for the RTX 50 cards at all.
- On Windows, Python's `truncate` fills a new 12 GB file with zeros first. Nothing else moved for a minute and a half. Downloads now grow as they
  arrive.
- Civitai's search lists the same address for several files of one version, and that address sends the first of them. `?fileId=` with the file's own
  number gives the right one. It answered 404 for a decoder that a version only borrows from another one, and there the listed address works.
- Civitai has still pictures of its videos at `/anim=false,transcode=true,width=450/`. Without `transcode`, each of them is the whole video,
  about 10 MB.

### The other models on the same laptop

**Measured** on 2 January 2027, before and after the new driver:

| | Size | Before | Now | One step before | One step now |
| --- | --- | --- | --- | --- | --- |
| Z-Image Turbo, 8-bit, 8 steps | 1184 × 880 | 19 s | 6 s | 2.1 s | 0.63 s |
| Z-Image Turbo | 1776 × 1328 | 43 s | 17 s | 5.1 s | 1.9 s |
| Qwen Image Edit 2511, 4-bit, 4 steps | 1184 × 880 | 45 s | 17 s | 9.9 s | 2.9 s |
| Qwen Image Edit 2511, model not loaded yet | 1184 × 880 | 64 s | 25 s | | |
| Qwen Image Edit 2511 with one LoRA more | 1184 × 880 | 47 s | 20 s | 10.2 s | 3.2 s |
| Wan 2.2 14B from a picture, 4-bit, 4 steps, model not loaded yet | 592 × 448, 5 s | 157 s | 78 s | 28 s | 10.6 s |
| Wan 2.2 14B | 736 × 544, 5 s | 238 s | 129 s | 47 s | 21 s |
| Wan 2.2 14B with a LoRA in two halves | 592 × 448, 5 s | 144 s | 78 s | 29.5 s | 13.5 s |

The very first Z-Image after the update took 45 s, because nothing was in memory yet. Before it was 34 s.

- **We found no 4-bit Wan 2.2 14B that starts from a picture in ComfyUI's format, so we made it** with `tools/w4a8.py`, from the distilled version that lightx2v trained on
  720p videos in April 2026. It is at [Apostate-Research/Wan2.2-I2V-A14B-4step-w4a8-ComfyUI](https://huggingface.co/Apostate-Research/Wan2.2-I2V-A14B-4step-w4a8-ComfyUI).
  Everything for it has 23 GB instead of 37. Judged by eye in three videos: writing on a sign stays readable while it moves, also when somebody passes in front of it.
- Qwen Image Edit in 4 bits changed a sign's words, the weather and the style of a picture as asked, and left the rest in its place. Judged by eye, three changes.
- While Wan works, the swap file grows by about 8 GB.

### Making pictures and videos larger on the same laptop

**Measured** on 2 January 2027. The app uses SeedVR2 (the large, sharp version in 8 bits) for pictures and RelayVSR for videos.

| What | From | To | Time |
| --- | --- | --- | --- |
| Picture, SeedVR2 | 1184 × 880 | 2368 × 1760 | 34 s |
| Picture, SeedVR2 | 1184 × 880 | 4736 × 3520 | 50 s |
| Picture, SeedVR2, model not loaded yet | 1184 × 880 | 6682 × 4966 | 102 s |
| 5 s of video, SeedVR2 | 1024 × 576 | 1920 × 1080 | 415 s |
| 5 s of video, RelayVSR | 1024 × 576 | 1920 × 1080 | 67 s |
| 5 s of video, RelayVSR, model not loaded yet | 1024 × 576 | 3840 × 2160 | 108 s |
| 32 s of film, RelayVSR | 960 × 400 | 1920 × 800 | 296 s |

- **RelayVSR has files for twice and for four times the size. Four times is better for every size**, also when the result is only
  twice as large and has to be made smaller again. We took a scene of the film *Tears of Steel* (Blender Foundation, CC BY), made it
  half as large, and compared the results with the original: 33.9 dB against 32.4. The other files draw double edges. So the app only offers one.
- A video that is already large comes out cleaner when it is first made **smaller**, to about 700,000 dots. That also takes away most of the
  woven pattern that LTX-2.5 leaves in dark water at Full HD. It is why the app offers "the same size but cleaner".
- Our node works on 40 frames at a time and writes each piece at once, so the length of a video costs no memory. The seams were
  not to be seen in the 32 seconds, and the decoder's numbers are exactly those of the whole video at once.
- RelayVSR makes everything brighter by about a hundredth. Our node gives each video the average colours of the original back.
- The times of the frames and the sound stay as they were, also in videos that a phone recorded with uneven times and a turned camera.
- Two of about twelve runs ended with "device not ready" when a large model was loaded. That is a [known fault](https://github.com/Comfy-Org/comfy-aimdo/issues/100)
  in ComfyUI's memory manager. The computer now tries the same job again, up to twice.
- At 8K, which was 5.6 times as wide as the original, SeedVR2 also sharpens the faint grid that Qwen Image Edit leaves in a picture. It can be seen in
  even surfaces when the picture is fully zoomed in. 4K from the same picture is the safer choice.
- HDR videos aren't possible yet. The app says so before it sends one.

### Changing a video on the same laptop

**Measured** on 2 January 2027. The app uses Bernini-R (ByteDance, Apache 2.0): Wan 2.2 14B that learned to look at a video while it draws the changed
one. There was no 4-bit version for ComfyUI, so we made one with `tools/w4a8.py`:
[Apostate-Research/Bernini-R-w4a8-ComfyUI](https://huggingface.co/Apostate-Research/Bernini-R-w4a8-ComfyUI).

| What | Length | Time |
| --- | --- | --- |
| One picture, to see if it is meant like this | | 20 s, and 38 to 65 s when the model isn't loaded yet |
| Quick, 640 × 368 | 5 s, 12 pictures a second | 139 to 143 s |
| Good, 848 × 480 | 5 s, 12 pictures a second | 331 and 338 s with everything |
| Quick, in a video of 848 × 480 with sound | 5.3 s, 30 pictures a second | 220 s, and 15 s for the words |
| Quick, in four pieces | 20 s, 30 pictures a second, with sound | 13.5 minutes |

- **What works**, each judged by eye in one or two made-up scenes: taking somebody or something away, swapping one thing for another (a white dog became
  a red panda on the same lead), other clothes, an added person who walks in, and putting on a hat that a second picture shows.
- **Only the change goes into the video.** The model draws everything again, a little softer and in its own size. Our node `HexposurePutBack` looks for where
  the new video really differs from the old one, and puts only that into the original pictures. The rest stays as sharp as it was, and the sound too.
- **One picture first.** The app can change a single picture of the video, and the whole video then follows it. That takes seconds instead of minutes,
  and the result looks like what was agreed to.
- **Longer than five seconds** goes in pieces. Each one follows the last changed picture of the one before. In the 20 seconds above, a bouquet stayed the same one
  from beginning to end. The step between two pictures at the joins was 1.5 to 2.5 grey levels, where ordinary movement makes up to 4.2.
- **Four steps instead of forty** come from a LoRA that lightx2v made for Wan 2.1. Bernini's first half needs it at 3.0 and the second at 1.5.
- The model learned at 16 pictures a second. Of a video with 30 it sees every second one, and RIFE draws those between.
- **What doesn't go well:** the light of the whole scene can change a little (more sun on a wall), a single
  picture that follows a second one can come out a few dots beside the original, and the model remembers only about five seconds. HDR videos are refused.
- The small Bernini-R (1.3B) took a thing away cleanly with 20 steps, but not faster than the large one with 4. On a graphics card there is no reason for it. It may be the
  one that fits a phone.

### A text that fits each model

Models learned from long, precise descriptions, and each from another kind. People write "a boat at sunrise". So the computer writes every wish out before it draws,
with a language model (Qwen3.5 9B in 4 bits, 7.3 GB, Apache 2.0) and one guide for each kind of model in `station/guides`: sentences for Z-Image, LTX-2.5, Wan and Krea 2, tags for the
SDXL family and its own order for Pony, a plain instruction for the two models that change something.

- It knows the chosen LoRAs, and puts in the words that wake them up.
- Words in quotation marks stay as they are. If the language model loses them, the program puts them back.
- It takes 4 seconds, and 15 to 39 when the language model isn't loaded yet.
- The app shows the text under your own words. You can ask for another one, change it, or switch it off.
- A wish in Danish came out as an English text, and the picture was right.

The next step is a much smaller model for this that runs on the phone itself. Two of our computers are writing the examples that it learns from.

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
| LTX-2.5, two steps (the quality "Fast") | The LoRA `lvladikov/LTX-2.5-Stage1-Distill-2step-LoRA` with `1.0, 0.909375, 0.0` and Euler a. Its maker calls it good for previews | Measured at 512 × 320 from words: as good as eight steps to our eyes. From a start picture, the animal changed halfway |
| Qwen Image 2.1 Turbo | `1.0, 0.978453, 0.95418, 0.926626, 0.89508, 0.845148, 0.704534, 0.414568, 0.0` | Measured by eye, one prompt: the engine's own schedule gives red marks and noise in the fur at 512 × 512. This one gives a clean picture at 768 × 768. We didn't try both at the same size |
| Wan 2.2 5B (FastWan) | **LCM** sampler, 3 steps at `1.0, 0.757, 0.522, 0.0`, no guidance. Not Euler: this model guesses the finished video at each step and adds new noise | Read on its page. Measured by eye, one prompt at 384 × 512: LCM is sharper and more colourful, Euler soft and dull. With LCM the first two to six pictures of a clip from words are too hard, so the app makes four more and leaves them out |
| Wan 2.2 14B (lightx2v, 4 steps) | Euler at `1.0, 0.9375, 0.8333, 0.625, 0.0`, two steps with each half | Read in the makers' code |
| Z-Image Turbo, Krea 2 Turbo | 8 even steps with a shift of 3, and of 3.158 (Krea's "mu 1.15"). The engine's own list ends with a step from 0.001 to 0, which takes as long as the others and changes nothing | Read. Measured by eye, one prompt at 512 × 512: equally good, with slightly more detail |
| Kandinsky 6.0 Lite, distilled | Euler without guidance, with the maker's own list of steps (`1 - i / (steps - 0.5)`, then a shift of 5) and the maker's own way to take each step | Measured at 512 × 320, 3 seconds: 10 steps are very good, 6 nearly the same and a little softer, 5 still good. Good and Best add a second pass of two steps |
| FLUX.2 Klein 4B, Z-Image Turbo, FLUX.3 Image Klein | 4, 8 and 4 steps | Measured at 4 bits and 512 × 512: very good, very good, and good with a slight texture |
| FLUX.2 Klein 4B, editing | Same model, with a photo and "make it winter" | Measured: very good |

## The decoder of Wan 2.2 5B

We sent the same three clips, as the model's own numbers, through three decoders. One clip is 33 pictures of 544 × 736, on a server's
ordinary processor with PyTorch.

| Decoder | Time | Distance to the full one | Finest detail, compared with the full one |
| --- | --- | --- | --- |
| The full one (1.4 GB) | 180 s | 0 | 100% |
| **TAEW2.2-Super** (41 MB), in the app since 0.1.5 | 6 s | 28 and 34 dB | 93% |
| TAEW2.2 (23 MB) | 2 to 3 s | 26 and 31 dB | 76 to 81% |

The distance and the detail are from two of the clips, a face and a running dog. Enlarged twice, we can't tell the super decoder from the full one.
Both small ones are by Ollin Boer Bohan, who publishes them under MIT. The full file stays: it reads the start picture.

Two whole clips with the app's settings, made on the server: five seconds of flowers from words are sharp and steady, with a bee that lands. Three
seconds from a start picture keep the picture and the scene, but the fox jumps towards the camera in the first moment. For start pictures
Kandinsky was better.

## What we changed in the engine

The changes are in `native/patches`. What they do for LTX-2.5:

- **Working memory** of the video model fell from 28 GB to 0.7 GB, by cutting the calculation into parts at the right places.
- **No step falls back** to the phone's ordinary processor in the video model, also with a LoRA. Before, each fallback
  copied the data out and back again.
- **Several steps became one** on the AI processor: normalising and turning the attention's keys, scaling and shifting,
  adding a scaled result, and the two halves of the feed-forward part. That saves trips to the phone's memory.
- **The sound** of LTX-2.5 is made on the AI processor now. Its file has 16-bit weights and the engine's sound steps want 32, so
  all of it ran on the ordinary processor: 19.6 s of work in a dry run, now 1.0 s.
- **The text model** can be read from storage in 50 parts, so its 15 GB never have to be in memory together.
- **The super decoder** for Wan 2.2 5B, with a new step on the AI processor: a filter of 7 × 7 dots for each channel on its own. In Qualcomm's
  simulator it is exact to 1 in 4 million, on v75 and v81. The whole decoder gives the makers' pictures, with at most 1 of 255 between
  them, and the same in pieces as all at once.
- **Progress** has a kind now (loading, drawing, tiles), so the app can say what is going on.

For Kandinsky 6.0 Lite, which the engine didn't know before (`kandinsky6.hpp`, written from diffusers' Apache-2.0 code):

- **Everything in the video model runs on the AI processor**, and one complete step at 512 × 320 and 3 seconds is 38 million
  million multiplications: 17 in 16 bits for the attention, 21 in 8 bits for the rest. Runs of such steps are joined into one.
- **Windows in time.** In the first step every frame reads every other one, because that step decides what happens. After it, in
  four of five blocks four frames at a time read only the three frames before and after them. A step of 5 seconds at 512 × 320
  needs 56 million million multiplications instead of 80, and the saving grows with the length and the size. Checked with real clips:
  a speaking woman stayed the same person, and a fox walked cleanly. What didn't work: windows from the first step (a second fox
  walked in), two frames around instead of three (a turning face smeared), every second dot in both directions (only coloured
  squares), and only the best quarter of all blocks of dots (the picture fell apart, in one small test with two steps).
- **Two passes.** The small video is made into pictures, these are enlarged by half and read in again, get noise, and two more steps draw
  the details (`0.652, 0.333, 0`). The sound of the first pass stays, and a start picture is read again in the larger size. Enlarging
  in the model's own numbers is quicker, but it drew scribbles on walls and hair and made a face older.
- **The small video encoder** (from the same TAEHV file) reads the enlarged video four frames at a time, with the same dots as all at
  once, and all of it runs on the AI processor. Halving gets its border as a step of its own for that. It was taught with the
  missing pictures added at the end. Added in front, which looks right on paper, the second pass came three pictures after its sound.
- **Pictures with few channels**, like the three colours, go through the AI processor too, for every model. It takes channels 32 at a time,
  and the engine sent all others to the ordinary processor: 753 MB of work in the second pass. In Qualcomm's simulator 3, 4 and 16
  channels are as exact as 32.
- **The maker's list of steps** is used. The engine's default list looked similar and wasted the last step.
- **The small video decoder** (TAEHV, 22 MB) makes two frames at a time and remembers the last one between the pieces. The
  result has exactly the same dots as all frames at once. Before, 44 of 73 frames were visibly different. It enlarges
  after its narrow convolution, which is a third less work, and doesn't fall back to the ordinary processor.
- **Speech works.** A clip made on a server with "Good morning, the coffee is ready." has moving lips, and a speech recogniser
  (Whisper) hears exactly these words. Words in quotation marks are spoken, and a line that begins with "Sound:" says what
  else is heard. The app turns both into the marks that the model knows.
- **Memory** in a dry run of 5 seconds, all together: 4.0 GB for Quick, 5.0 GB for Good, 5.7 GB for Best.
- **The file for the phone** (8 bits) gives nearly the same video as the original with 16 bits: 39.4 dB apart, on a server.

**Where the time goes** is in the log now, for every model: the AI processor counts the time of each kind and size of step. "Copy
the report" has the 40 largest. That's how we find what to make faster on a real phone.

Checked without a phone: real pictures on a server, a dry run of the whole job with a stand-in for the phone's driver,
and the changed steps in Qualcomm's simulator for the newest processor (v81) against plain C. The largest difference so
far was 4.4 in 100,000, and 3.6 in 10,000 for the convolutions, which the processor calculates with 16 bits.

## Faults in others' code that we met

Not reported yet.

- Pieces of exactly half the picture get no overlap, so a large video has a line through the middle.
- With one frame at a time, the decoder of Wan 2.1 and Wan 2.2 14B returns its memory of the last frame instead of the
  picture. The same happens when a single frame is left over at the end, as with 81 frames and the engine's own setting.
- The parts of a long video are held in memory twice while they are joined.
- LTX-2.5 files in BF16 crash the engine.
- The ordinary-processor attention reads F16 wrongly.
- Converting a file squeezes the shape of its norm weights.
- The text model always calculates 1,024 places, also for a short text.
- Qualcomm's compiler for the v81 (tools 21.0.04) turns a number into another format twice in ggml's step from 16 to 32 bits, when a row
  doesn't fill a register. The result is nonsense. The phone's programs don't have it, because they are compiled as a whole at the
  end. `tools/check-formats.py` looks for it after each build.
- While a file loads, the engine holds a lock and looks for progress only every 200 ms.
- The debug listing of the scheduler writes past the end of its buffer.

## What is not known yet

- The real speed on a Snapdragon 8 Elite Gen 5. The times in the app are guesses until the phone has made something.
- How warm the phone gets since version 0.1.2, and how much time the slower levels cost.
- If a phone with 16 GB keeps the app alive while LTX-2.5 (21.5 GB) is read from storage again and again.

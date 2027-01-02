"""The workflows, one for each model family.

Each one follows ComfyUI's own template for that model, with the settings its makers give. A recipe gets a job from the
app and returns ComfyUI's list of nodes, together with what each slow node is doing, so that the app can show it.
"""

import json
import math
import re

SHAKY = "pc game, console game, video game, cartoon, childish, ugly"
WAN_NO = (
    "色调艳丽，过曝，静态，细节模糊不清，字幕，风格，作品，画作，画面，静止，整体发灰，最差质量，低质量，JPEG压缩残留，丑陋的，残缺的，"
    "多余的手指，画得不好的手部，画得不好的脸部，畸形的，毁容的，形态畸形的肢体，手指融合，静止不动的画面，杂乱的背景，三条腿，背景人很多，倒着走"
)
# The noise levels that the distilled LTX-2.5 learned, for the first drawing and for the one in the full size.
LTX_FIRST = "1.0, 0.99375, 0.9875, 0.98125, 0.975, 0.909375, 0.725, 0.421875, 0.0"
LTX_SECOND = "0.85, 0.7250, 0.4219, 0.0"


class CantMake(Exception):
    """The job can't be made. The message is for the person who asked for it."""


class Graph:
    def __init__(self):
        self.nodes = {}
        self.stages = {}
        self.steps = {}  # When several nodes draw one after the other: how many steps were before this one, and how many there are in all.

    def add(self, kind, stage=None, **inputs):
        name = str(len(self.nodes) + 1)
        # A dot can't be part of a Python name, so nested settings are written with two underscores.
        self.nodes[name] = {"class_type": kind, "inputs": {k.replace("__", "."): v for k, v in inputs.items() if v is not None}}
        if stage:
            self.stages[name] = stage
        return Node(name)


class Node:
    """A node's outputs: node[0] is the first one, in the form in which ComfyUI wants to have it."""

    def __init__(self, name):
        self.name = name

    def __getitem__(self, slot):
        return [self.name, slot]


class Job:
    """What the app asks for, with the files that the station has for it."""

    def __init__(self, ask, model, parts, loras, pictures, family, whole=False, text=None, avoid=""):
        """`text` is the description that the writing model made of the wish, and `avoid` what to keep away from when the wish doesn't say it."""
        wish = ask.get("wish") or {}  # There is none for a photo that somebody took.
        self.id, self.video = ask["id"], ask["video"]
        self.width, self.height, self.frames, self.fps = ask["width"], ask["height"], ask["frames"], ask["fps"]
        # The model draws in steps. This is what is left of it in the end, as (width, height).
        self.cut = (ask["cut"]["width"], ask["cut"]["height"]) if ask.get("cut") else None
        self.prompt, self.negative = text or (wish.get("prompt") or "").strip(), (wish.get("negative") or "").strip() or avoid
        self.seed, self.strength = wish.get("seed", 0) % 2**63, wish.get("strength", 0.6)
        self.recipe = family["recipe"]
        quality = next((q for q in family["qualities"] if q["id"] == wish.get("quality")), family["qualities"][0])
        self.two_passes = quality.get("secondPass", False)
        self.pixels, self.begin = quality["pixels"], float(wish.get("begin") or 0)  # Of a video that somebody gives: how large the model sees it, and from where on.
        self.steps = wish.get("steps") or quality.get("steps") or self.recipe["steps"]
        self.cfg = wish["cfg"] if wish.get("cfg") is not None else self.recipe.get("cfg", 1.0)
        # `whole` is a file that holds the text model and the picture decoder too. A LoRA is its file, its weight and the name that its maker gave it.
        self.model, self.parts, self.loras, self.whole = model, parts, loras, whole
        self.start, self.end, self.source = pictures.get("start"), pictures.get("end"), pictures.get("source")
        self.first = pictures.get("first")  # The first picture of a video as somebody wants to have it. The others follow it.
        self.references = pictures.get("reference", [])

    def part(self, role):
        if role not in self.parts:
            raise CantMake("A part of this model is missing on the computer. Open Models and finish the download.")
        return self.parts[role]


def build(family, job):
    if family not in RECIPES:
        raise CantMake("The computer has no workflow for this model.")
    graph = Graph()
    RECIPES[family](graph, job)
    return graph


def own(nodes):
    """Somebody's own workflow, as ComfyUI saves it for programs ("Export (API)"). What a node does is told from its kind."""
    if not isinstance(nodes, dict) or not 1 <= len(nodes) <= 1000 or any(not isinstance(n, dict) or not isinstance(n.get("class_type"), str) for n in nodes.values()):
        raise CantMake("This is not a workflow. In ComfyUI, choose Export (API) and take that file.")
    graph = Graph()
    graph.nodes = nodes
    for name, node in nodes.items():
        kind = node["class_type"]
        graph.stages[name] = next((stage for word, stage in KINDS if word in kind), None)
    return graph


# The first word that is part of a node's kind says what it does.
KINDS = [
    ("Loader", "LOADING"), ("KSamplerSelect", None), ("Sampler", "DRAWING"), ("Decode", "DECODING"), ("Save", "SAVING"), ("CreateVideo", "SAVING"), ("TextEncode", "READING"),
    ("TextGenerate", "READING"), ("ImageTo", "READING"), ("ImgTo", "READING"),
]


# What the recipes share

def half(name):
    """Wan 2.2 has two halves, and the names of files for it say which one they are for: "high noise", "_HN", "-low-14B", "panHigh"."""
    name = re.sub(r"(?<=[a-z0-9])(?=[A-Z])", " ", name).lower()
    name = re.sub(r"(high|low)[ _-]?(poly|res|light|angle|detail|quality|speed|contrast|key|heel|cut)", "", name)
    high, low = (re.search(rf"(?<![a-z])({words})(?![a-z])|{words.split('|')[0]}[ _-]?noise", name) for words in ("high|hight|hn|h", "low|ln|l"))
    return None if bool(high) == bool(low) else "high" if high else "low"


def model(g, job, name=None, which=None, beside=False, fast=None, much=1.0):
    """The main model with the user's LoRAs and the one that makes it fast: in it, or with our own node beside it. Beside is much faster when
    the model is compressed to 4 bits, or too large for the card."""
    if job.whole and not name:
        node = g.add("CheckpointLoaderSimple", "LOADING", ckpt_name=job.model)
    else:
        node = g.add("UNETLoader", "LOADING", unet_name=name or job.model, weight_dtype="default")
    loras = [[file, weight] for file, weight, title in job.loras if not which or half(title) in (None, which)] + ([[fast, much]] if fast else [])
    if beside and loras:
        return g.add("HexposureLoras", "LOADING", model=node[0], loras=json.dumps(loras))
    for file, weight in loras:
        node = g.add("LoraLoaderModelOnly", "LOADING", model=node[0], lora_name=file, strength_model=weight)
    return node


def picture(g, job, name):
    return g.add("LoadImage", image=name)


def middle(g, job, images):
    """Cuts the edges off that the model only drew because of its steps."""
    if not job.cut or job.cut == (job.width, job.height):
        return images
    (width, height), (x, y) = job.cut, ((job.width - job.cut[0]) // 2, (job.height - job.cut[1]) // 2)
    return g.add("ImageCropV2", "DECODING", image=images, crop_region=dict(x=x, y=y, width=width, height=height))[0]


def save_picture(g, job, image):
    g.add("SaveImage", "SAVING", images=middle(g, job, image), filename_prefix=job.id)


def save_video(g, job, images, fps, audio=None):
    images = middle(g, job, images)
    video = g.add("CreateVideo", "SAVING", images=images, fps=float(fps), audio=audio)
    g.add(
        "SaveVideo", "SAVING", video=video[0], filename_prefix=job.id, format="mp4", format__codec="h264",
        format__codec__encoding="re-encode", format__codec__encoding__crf=17.0,
    )


def write(model, system, user, pictures, seed):
    """Lets a language model write. It answers in words, and makes no file."""
    g = Graph()
    clip = g.add("CLIPLoader", "READING", clip_name=model, type="stable_diffusion", device="default")
    seen = {f"images__image{i}": g.add("ImageScaleToTotalPixels", image=picture(g, None, name)[0], upscale_method="area", megapixels=0.4, resolution_steps=1)[0] for i, name in enumerate(pictures, 1)}
    text = g.add(
        "TextGenerateV2", "READING", clip=clip[0], prompt=user, system_prompt=system, max_length=700, thinking=False, use_default_template=True, mtp="auto", sampling_mode="on",
        sampling_mode__temperature=0.7, sampling_mode__top_k=40, sampling_mode__top_p=0.9, sampling_mode__min_p=0.05, sampling_mode__repetition_penalty=1.05,
        sampling_mode__presence_penalty=0.0, sampling_mode__seed=seed, **seen,
    )
    g.add("PreviewAny", source=text[0])
    return g


# Video

def ltx25(g, job):
    """LTX-2.5: a small video first, then the same in twice the size. With an end picture it is drawn once, in full size."""
    unet = model(g, job, beside=True)
    clip = g.add("CLIPLoader", "LOADING", clip_name=job.part("llm"), type="ltxv", device="default")
    vae = g.add("VAELoader", "LOADING", vae_name=job.part("vae"))
    sound = g.add("VAELoader", "LOADING", vae_name=job.part("audio_vae"))

    def given(name):
        return g.add("LTXVPreprocess", image=picture(g, job, name)[0], img_compression=18)

    start, end = job.start and given(job.start), job.end and given(job.end)
    yes = g.add("CLIPTextEncode", "READING", clip=clip[0], text=job.prompt)
    no = g.add("CLIPTextEncode", "READING", clip=clip[0], text=SHAKY)
    both = g.add("LTXVConditioning", positive=yes[0], negative=no[0], frame_rate=float(job.fps))
    silence = g.add("LTXVEmptyLatentAudio", audio_vae=sound[0], frames_number=job.frames, frame_rate=float(job.fps), batch_size=1)

    def empty(part):
        return g.add("EmptyLTXVLatentVideo", width=job.width // part, height=job.height // part, length=job.frames, batch_size=1)

    def draw(stage, video, audio, sigmas, seed, guided, sampler):
        latent = g.add("LTXVConcatAVLatent", video_latent=video, audio_latent=audio)
        return g.add(
            "SamplerCustomAdvanced", stage,
            noise=g.add("RandomNoise", noise_seed=seed)[0],
            guider=g.add("LTXVDualCFGGuider", model=unet[0], positive=guided[0], negative=guided[1], video_cfg=1.0, audio_cfg=1.0)[0],
            sampler=sampler[0], sigmas=g.add("ManualSigmas", sigmas=sigmas)[0], latent_image=latent[0],
        )

    if end:
        guided, video = both, empty(1)[0]
        for image, at in ((start, 0), (end, -1)):
            if image:
                guided = g.add("LTXVAddGuide", positive=guided[0], negative=guided[1], vae=vae[0], latent=video, image=image[0], frame_idx=at, strength=0.7)
                video = guided[2]
        plain = g.add("SamplerEulerAncestral", eta=0.0, s_noise=1.0)
        halves = g.add("LTXVSeparateAVLatent", av_latent=draw("DRAWING", video, silence[0], LTX_FIRST, job.seed, guided, plain)[1])
        drawn, heard = g.add("LTXVCropGuides", positive=guided[0], negative=guided[1], latent=halves[0])[2], halves[1]
    else:
        sampler = g.add("KSamplerSelect", sampler_name="euler_ancestral")

        def begin(video, strength):
            return g.add("LTXVImgToVideoInplace", vae=vae[0], image=start[0], latent=video, strength=strength, bypass=False)[0] if start else video

        halves = g.add("LTXVSeparateAVLatent", av_latent=draw("DRAWING", begin(empty(2 if job.two_passes else 1)[0], 0.7), silence[0], LTX_FIRST, job.seed, both, sampler)[0])
        if job.two_passes:
            larger = g.add("LatentUpscaleModelLoader", "LOADING", model_name=job.part("hires_model"))
            video = g.add("LTXVLatentUpsampler", "REFINING", samples=halves[0], upscale_model=larger[0], vae=vae[0])
            halves = g.add("LTXVSeparateAVLatent", av_latent=draw("REFINING", begin(video[0], 1.0), halves[1], LTX_SECOND, 42, both, sampler)[0])
        drawn, heard = halves[0], halves[1]
    # LTX-2.5 has two decoders. Its makers' new one is a small diffusion model. The ordinary one is sharper, and five to ten times as fast
    # on a card with 12 GB. It cuts the time itself, and cutting the picture too doesn't make it faster.
    images = g.add("VAEDecode", "DECODING", samples=drawn, vae=vae[0])
    if 1088 in (job.width, job.height) and not job.cut:
        # Full HD has 1080 lines. Newer apps say that themselves.
        job.cut = (job.width, 1080) if job.height == 1088 else (1080, job.height)
    save_video(g, job, images[0], job.fps, g.add("LTXVAudioVAEDecode", "DECODING", samples=heard, audio_vae=sound[0])[0])


def wan14b(g, job):
    """Wan 2.2 14B in four steps: one model draws the large shapes, the other one the details. They learned the four steps themselves, or a LoRA did."""
    clip = g.add("CLIPLoader", "LOADING", clip_name=job.part("t5xxl"), type="wan", device="default")
    vae = g.add("VAELoader", "LOADING", vae_name=job.part("vae"))
    yes = g.add("CLIPTextEncode", "READING", clip=clip[0], text=job.prompt)
    no = g.add("CLIPTextEncode", "READING", clip=clip[0], text=job.negative or WAN_NO)
    size = dict(width=job.width, height=job.height, length=job.frames, batch_size=1)
    if job.start and job.end:
        given = g.add(
            "WanFirstLastFrameToVideo", "READING", positive=yes[0], negative=no[0], vae=vae[0], start_image=picture(g, job, job.start)[0],
            end_image=picture(g, job, job.end)[0], **size,
        )
        yes, no, latent = given[0], given[1], given[2]
    elif job.start:
        given = g.add("WanImageToVideo", "READING", positive=yes[0], negative=no[0], vae=vae[0], start_image=picture(g, job, job.start)[0], **size)
        yes, no, latent = given[0], given[1], given[2]
    elif job.recipe.get("needs") == "start":
        raise CantMake("This model needs a start picture.")
    else:
        yes, no, latent = yes[0], no[0], g.add("EmptyHunyuanLatentVideo", **size)[0]

    def one(name, which):
        return g.add("ModelSamplingSD3", model=model(g, job, name, which, beside=True, fast=job.parts.get("fast_" + which))[0], shift=5.0)

    early = max(1, job.steps // 2)
    both = dict(steps=job.steps, cfg=job.cfg, sampler_name="euler", scheduler="simple", positive=yes, negative=no)
    first = g.add(
        "KSamplerAdvanced", "DRAWING", model=one(job.part("high_noise"), "high")[0], add_noise="enable", noise_seed=job.seed, latent_image=latent,
        start_at_step=0, end_at_step=early, return_with_leftover_noise="enable", **both,
    )
    second = g.add(
        "KSamplerAdvanced", "REFINING", model=one(None, "low")[0], add_noise="disable", noise_seed=0, latent_image=first[0],
        start_at_step=early, end_at_step=job.steps, return_with_leftover_noise="disable", **both,
    )
    images, fps = g.add("VAEDecode", "DECODING", samples=second[0], vae=vae[0]), job.fps
    if "between" in job.parts:
        # Wan makes 16 pictures for a second. One more between each two makes movement smooth.
        images = g.add("FrameInterpolate", "DECODING", interp_model=g.add("FrameInterpolationModelLoader", "LOADING", model_name=job.part("between"))[0], images=images[0], multiplier=2)
        fps *= 2
    save_video(g, job, images[0], fps)


# What Bernini was told in its training, for each kind of work.
TASKS = {
    "change": "You are a helpful assistant specialized in video editing. ",
    "show": "You are a helpful assistant specialized in video editing with reference. ",
    "follow": "You are a helpful assistant specialized in video editing on content propagation. Edit the video following the first frame. ",
    "one": "You are a helpful assistant specialized in image editing. ",
}
OVER = 5  # So many pictures of a long video are drawn twice, in the piece before and in the one after, and one fades into the other.


def bernini(g, job):
    """Bernini changes a video that somebody gives, and our own nodes put only the change into it. Both halves of the model read the source beside what they draw.

    It can only remember about five seconds. A longer video is changed in pieces, and each one gets the last changed picture of the piece before, which it
    follows. In the same way the first piece follows a picture that somebody tried out before. That one is a job for a single picture.
    """
    if not job.source:
        raise CantMake("This model needs a video to change.")
    # It learned at 16 pictures a second. From a video with 30 it gets every second one, and RIFE draws those between.
    every = max(1, round(job.fps / job.recipe["fps"]))
    count, length = pieces(1 if job.frames == 1 else math.ceil((job.frames - 1) / every) + 1, job.recipe["most"])
    whole = count * (length - OVER) + OVER
    if whole > job.recipe["longest"]:
        raise CantMake("This piece of the video is too long. Choose a shorter one.")
    width, height = near(job.pixels, job.width / job.height, job.recipe["sizeStep"])
    clip = g.add("CLIPLoader", "LOADING", clip_name=job.part("t5xxl"), type="wan", device="default")
    vae = g.add("VAELoader", "LOADING", vae_name=job.part("vae"))
    film = g.add("HexposureClip", "READING", video=job.source, start=job.begin, every=every, length=whole, width=width, height=height)
    no, read = g.add("CLIPTextEncode", "READING", clip=clip[0], text=job.negative or WAN_NO), {}
    shown = [picture(g, job, name)[0] for name in job.references[:7]]
    sampler = g.add("KSamplerSelect", sampler_name="euler")

    def one(name, which, much):
        return g.add("ModelSamplingSD3", model=model(g, job, name, which, beside=True, fast=job.part("fast"), much=much)[0], shift=5.0)

    # The LoRA that saves the steps was made for Wan 2.1. The first half needs it three times as strong, and the second one and a half times.
    low, high = one(None, "low", 1.5), one(job.part("high_noise"), "high", 3.0)
    middle = max(1, job.steps // 2)
    sigmas = g.add("SplitSigmas", sigmas=g.add("BasicScheduler", model=low[0], scheduler="simple", steps=job.steps, denoise=1.0)[0], step=middle)
    images, first = None, picture(g, job, job.first)[0] if job.first else None
    for i in range(count):
        part = film if count == 1 else g.add("ImageFromBatch", image=film[0], batch_index=i * (length - OVER), length=length)
        given = [x for x in [first, *shown] if x]
        task = "one" if length == 1 else "follow" if first else "show" if shown else "change"
        if task not in read:
            read[task] = g.add("CLIPTextEncode", "READING" if not i else None, clip=clip[0], text=TASKS[task] + job.prompt)
        with_it = g.add(
            "BerniniConditioning", "READING" if not i else None, positive=read[task][0], negative=no[0], vae=vae[0], width=width, height=height, length=length, batch_size=1,
            source_video=part[0], ref_max_size=max(width, height), **{f"reference_images.reference_image_{n}": x for n, x in enumerate(given)},
        )
        both = dict(cfg=job.cfg, positive=with_it[0], negative=with_it[1], sampler=sampler[0])
        rough = g.add("SamplerCustom", "DRAWING", model=high[0], add_noise=True, noise_seed=job.seed + i, sigmas=sigmas[0], latent_image=with_it[2], **both)
        fine = g.add("SamplerCustom", "DRAWING", model=low[0], add_noise=False, noise_seed=job.seed + i, sigmas=sigmas[1], latent_image=rough[0], **both)
        g.steps[rough.name], g.steps[fine.name] = (i * job.steps, count * job.steps), (i * job.steps + middle, count * job.steps)
        drawn = g.add("VAEDecode", "DECODING" if i == count - 1 else None, samples=fine[0], vae=vae[0])
        images = g.add("HexposureJoin", one=images[0], two=drawn[0], over=OVER) if images else drawn
        first = g.add("ImageFromBatch", image=drawn[0], batch_index=length - OVER, length=1)[0] if i < count - 1 else None
    if every > 1 and length > 1 and "between" in job.parts:
        images = g.add("FrameInterpolate", "DECODING", interp_model=g.add("FrameInterpolationModelLoader", "LOADING", model_name=job.part("between"))[0], images=images[0], multiplier=every)
    g.add("HexposurePutBack", "DECODING", before=film[0], after=images[0], video=job.source, start=job.begin, every=every, count=job.frames, filename_prefix=job.id)


def pieces(pictures, most):
    """How many pieces a video needs, and how long each is. They are equally long, because a very short last one would know little of what goes on."""
    count = max(1, math.ceil((pictures - OVER) / (most - OVER)))
    return count, math.ceil(((pictures + (count - 1) * OVER) / count - 1) / 4) * 4 + 1


def near(pixels, ratio, step):
    """A size that a model can draw, with about so many dots and the shape that comes closest."""
    def off(size):
        return abs(math.log(size[0] / size[1] / ratio)) * 6 + abs(math.log(size[0] * size[1] / pixels))
    middle = math.sqrt(pixels / ratio) / step
    return min(((max(1, round(n * ratio)) * step, n * step) for n in range(max(1, int(middle * 0.85)), int(middle * 1.15) + 2)), key=off)


# Pictures

def from_picture(g, job, vae, empty):
    """The latent to begin with: a given picture with some of it kept, or nothing."""
    if job.start:
        return g.add("VAEEncode", "READING", pixels=picture(g, job, job.start)[0], vae=vae)[0], job.strength
    return g.add(empty, width=job.width, height=job.height, batch_size=1)[0], 1.0


def zimage(g, job):
    clip = g.add("CLIPLoader", "LOADING", clip_name=job.part("llm"), type="lumina2", device="default")
    vae = g.add("VAELoader", "LOADING", vae_name=job.part("vae"))
    yes = g.add("CLIPTextEncode", "READING", clip=clip[0], text=job.prompt)
    latent, much = from_picture(g, job, vae[0], "EmptySD3LatentImage")
    shifted = g.add("ModelSamplingAuraFlow", model=model(g, job)[0], shift=3.0)
    drawn = g.add(
        "KSampler", "DRAWING", model=shifted[0], seed=job.seed, steps=job.steps, cfg=job.cfg, sampler_name="res_multistep", scheduler="simple",
        positive=yes[0], negative=g.add("ConditioningZeroOut", conditioning=yes[0])[0], latent_image=latent, denoise=much,
    )
    save_picture(g, job, g.add("VAEDecode", "DECODING", samples=drawn[0], vae=vae[0])[0])


def krea2(g, job):
    clip = g.add("CLIPLoader", "LOADING", clip_name=job.part("llm"), type="krea2", device="default")
    vae = g.add("VAELoader", "LOADING", vae_name=job.part("vae"))
    yes = g.add("CLIPTextEncode", "READING", clip=clip[0], text=job.prompt)
    drawn = g.add(
        "KSampler", "DRAWING", model=model(g, job)[0], seed=job.seed, steps=job.steps, cfg=job.cfg, sampler_name="euler", scheduler="simple",
        positive=yes[0], negative=g.add("ConditioningZeroOut", conditioning=yes[0])[0],
        latent_image=g.add("EmptyLatentImage", width=job.width, height=job.height, batch_size=1)[0], denoise=1.0,
    )
    save_picture(g, job, g.add("VAEDecode", "DECODING", samples=drawn[0], vae=vae[0])[0])


def qwenedit(g, job):
    """Changes up to three pictures by a sentence, with the four-step LoRA."""
    if not job.references:
        raise CantMake("Give it a picture to change first.")
    clip = g.add("CLIPLoader", "LOADING", clip_name=job.part("llm"), type="qwen_image", device="default")
    vae = g.add("VAELoader", "LOADING", vae_name=job.part("vae"))
    # The first one is what changes, so it keeps its shape. ComfyUI's list of sizes would cut up to a twentieth of it off.
    images = [
        g.add("ImageScale", image=picture(g, job, name)[0], upscale_method="lanczos", width=job.width, height=job.height, crop="center")[0] if not i else g.add("FluxKontextImageScale", image=picture(g, job, name)[0])[0]
        for i, name in enumerate(job.references[:3])
    ]
    given = {f"image{i + 1}": image for i, image in enumerate(images)}

    def read(text):
        node = g.add("TextEncodeQwenImageEditPlus", "READING", clip=clip[0], vae=vae[0], prompt=text, **given)
        return g.add("FluxKontextMultiReferenceLatentMethod", conditioning=node[0], reference_latents_method="index_timestep_zero")[0]

    unet = g.add("ModelSamplingAuraFlow", model=model(g, job, beside=True, fast=job.part("fast"))[0], shift=3.1)
    drawn = g.add(
        "KSampler", "DRAWING", model=g.add("CFGNorm", model=unet[0], strength=1.0)[0], seed=job.seed, steps=job.steps, cfg=job.cfg, sampler_name="euler", scheduler="simple",
        positive=read(job.prompt), negative=read(""), latent_image=g.add("VAEEncode", "READING", pixels=images[0], vae=vae[0])[0], denoise=1.0,
    )
    save_picture(g, job, g.add("VAEDecode", "DECODING", samples=drawn[0], vae=vae[0])[0])


def sdxl(g, job):
    """SDXL and everything made from it, such as Illustrious and Pony: one file holds the whole model."""
    if not job.whole:
        raise CantMake("This file holds only a part of the model. Choose one with the picture decoder and the text model in it.")
    whole = g.add("CheckpointLoaderSimple", "LOADING", ckpt_name=job.model)
    unet, clip = whole[0], whole[1]
    for file, weight, _ in job.loras:
        node = g.add("LoraLoader", "LOADING", model=unet, clip=clip, lora_name=file, strength_model=weight, strength_clip=weight)
        unet, clip = node[0], node[1]
    latent, much = from_picture(g, job, whole[2], "EmptyLatentImage")
    drawn = g.add(
        "KSampler", "DRAWING", model=unet, seed=job.seed, steps=job.steps, cfg=job.cfg, sampler_name=job.recipe.get("sampler", "dpmpp_2m"),
        scheduler=job.recipe.get("scheduler", "karras"), positive=g.add("CLIPTextEncode", "READING", clip=clip, text=job.prompt)[0],
        negative=g.add("CLIPTextEncode", "READING", clip=clip, text=job.negative)[0], latent_image=latent, denoise=much,
    )
    save_picture(g, job, g.add("VAEDecode", "DECODING", samples=drawn[0], vae=whole[2])[0])


# Finished pictures and videos

def enlarge(g, job):
    """SeedVR2 draws a picture again in one step, in the size that it shall have."""
    vae = g.add("VAELoader", "LOADING", vae_name=job.part("vae"))
    unet = model(g, job)
    wanted = g.add("ImageScale", image=picture(g, job, job.source)[0], upscale_method="lanczos", width=job.width, height=job.height, crop="disabled")
    latent = g.add("VAEEncode", "READING", pixels=g.add("SeedVR2Preprocess", resized_images=wanted[0])[0], vae=vae[0])
    both = g.add("SeedVR2Conditioning", "READING", model=unet[0], vae_conditioning=latent[0])
    drawn = g.add(
        "KSampler", "DRAWING", model=unet[0], seed=job.seed, steps=1, cfg=1.0, sampler_name="euler", scheduler="simple", positive=both[0], negative=both[1],
        latent_image=latent[0], denoise=1.0,
    )
    images = g.add("VAEDecode", "DECODING", samples=drawn[0], vae=vae[0])
    save_picture(g, job, g.add("SeedVR2PostProcessing", "DECODING", images=images[0], original_resized_images=wanted[0], color_correction_method="lab")[0])


def enlarge_video(g, job):
    """RelayVSR, through our own node. It does what ComfyUI's nodes for it do, but never has more than a second of the video in memory."""
    vae = g.add("VAELoader", "LOADING", vae_name=job.part("vae"))
    g.add("HexposureEnlarge", "DRAWING", model=model(g, job)[0], vae=vae[0], video=job.source, width=job.width, height=job.height, seed=job.seed, filename_prefix=job.id)


RECIPES = {
    "bernini": bernini, "enlarge": enlarge, "enlarge_video": enlarge_video, "ltx25": ltx25, "wan14b": wan14b, "wan14b_words": wan14b, "zimage": zimage, "krea2": krea2, "qwenedit": qwenedit,
    "sdxl": sdxl,
}

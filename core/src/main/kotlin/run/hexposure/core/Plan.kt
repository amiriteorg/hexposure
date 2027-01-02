package run.hexposure.core

import kotlinx.serialization.Serializable
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** What the phone can do. `npu` is Qualcomm's number of the AI processor, 81 in the Snapdragon 8 Elite Gen 5. */
@Serializable
data class Phone(val ram: Long, val free: Long, val npu: Int?) {
    val gigabytes: Double get() = ram / 1e9
}

@Serializable
enum class Shape(val across: Int, val down: Int) {
    TALL(9, 16), BOOK(2, 3), PORTRAIT(3, 4), FEED(4, 5), SQUARE(1, 1), SCREEN(5, 4), LANDSCAPE(4, 3), PHOTO(3, 2), WIDE(16, 9), CINEMA(21, 9);

    val title = "$across:$down"
    val ratio = across.toDouble() / down

    companion object {
        fun near(ratio: Double): Shape = entries.minBy { abs(ln(it.ratio / ratio)) }
    }
}

/** Width and height in dots. */
@Serializable
data class Size(val width: Int, val height: Int) {
    val ratio: Double get() = width.toDouble() / height

    /** The ratio in small numbers, when it has a name. */
    val known: Pair<Int, Int>? get() {
        val (long, short) = max(width, height).toDouble() to minOf(width, height)
        return KNOWN.firstOrNull { (a, b) -> abs(ln(long / short) - ln(a.toDouble() / b)) < 0.006 }?.let { (a, b) -> if (width >= height) a to b else b to a }
    }

    /** As photographers say it: 3:2, 16:9. Other shapes get a number, such as 2.35:1. */
    val shape: String get() {
        known?.let { (a, b) -> return "$a:$b" }
        val long = "%.2f".format(Locale.ROOT, max(width, height).toDouble() / minOf(width, height)).trimEnd('0').trimEnd('.')
        return if (width >= height) "$long:1" else "1:$long"
    }

    private companion object { val KNOWN = listOf(1 to 1, 5 to 4, 4 to 3, 3 to 2, 16 to 10, 16 to 9, 2 to 1, 21 to 9) }
}

/** What comes out, and what the model draws for it. It only draws sizes in steps, so that can be a little more, and the edges are cut off. */
data class Frame(val size: Size, val drawn: Size = size)

/** A video of which a model changes a piece. `rate` is its pictures in a second. */
@Serializable
data class Film(val width: Int, val height: Int, val seconds: Double, val rate: Int) {
    /** The same size, as video files want it. */
    val even: Size get() = Size(max(2, width / 2 * 2), max(2, height / 2 * 2))
}

@Serializable
data class LoraUse(val file: String, val title: String, val weight: Double = 1.0)

/** A picture the user gives, or with the role `source` a video. Roles: start, end, reference, mask, source, and first: how the first picture of a changed video shall look. */
@Serializable
data class Given(val role: String, val path: String)

@Serializable
data class Wish(
    val family: String,
    /** File of the main model in the library. */
    val model: String,
    val prompt: String,
    val negative: String = "",
    val shape: Shape = Shape.SQUARE,
    val quality: String = "good",
    val seconds: Int = 5,
    val seed: Long = -1,
    val steps: Int? = null,
    val cfg: Double? = null,
    val strength: Double = 0.6,
    val loras: List<LoraUse> = emptyList(),
    val pictures: List<Given> = emptyList(),
    /** Lets a small language model write a short description out first, where the place has one. */
    val improve: Boolean = true,
    /** The size of the picture that the user gave. What is made then has its shape, and not one of ours. */
    val like: Size? = null,
    /** Exactly this size, where somebody asked for one. */
    val size: Size? = null,
    /** What the model reads, where somebody read it first and approved it. Nobody changes it any more. */
    val words: String? = null,
    /** Counts how often somebody asked for other words. */
    val again: Int = 0,
    /** The video to change, where its piece begins, and how long that is. Both in seconds. */
    val film: Film? = null,
    val begin: Double = 0.0,
    val length: Double = 0.0,
    /** Changes only the first picture of that piece. It takes seconds, and the whole piece can follow it afterwards. */
    val trial: Boolean = false,
) {
    /** What takes about equally long with the same model. */
    val pace: String get() = if (trial) "$quality one" else quality
    /** The name of the shape that it gets. */
    val shaped: String get() = (size ?: like)?.shape ?: shape.title
}

/** The engine's settings for one job, ready to send. */
@Serializable
data class Plan(
    val open: List<String>,
    val run: List<String>,
    /** What the model draws. */
    val width: Int,
    val height: Int,
    val frames: Int,
    val fps: Int,
    val steps: Int,
    val secondSteps: Int,
    val seconds: Double,
    /** "guess" until this phone has made something with the same model. */
    val from: String,
    /** What is left of it in the end. */
    val size: Size = Size(width, height),
)

class CantPlan(message: String) : Exception(message)

/** What is the same wherever the work is done: the size of a picture, the length of a video, and about how long it takes. */
open class Outline(protected val catalogue: Catalogue, private val stock: Stock) {
    private fun step(family: Family, quality: Quality) = family.recipe.run { secondPass?.takeIf { quality.secondPass }?.sizeStep(sizeStep) ?: sizeStep }

    /**
     * How large it gets. The result has exactly the shape that somebody chose or gave, and not only about that one: 1280 × 720, and not 1280 × 704. Where no size
     * that the model draws has that shape, it draws the next larger one. `own` is a size that somebody typed.
     */
    fun frame(family: Family, quality: Quality, shape: Shape, like: Size? = null, own: Size? = null): Frame {
        val step = step(family, quality)
        fun drawn(size: Size) = Size((size.width + step - 1) / step * step, (size.height + step - 1) / step * step)
        if (own != null) return fit(own).let { Frame(it, drawn(it)) }
        val known = if (like == null) shape.across to shape.down else like.known
        val ratio = (known?.let { (a, b) -> a.toDouble() / b } ?: like!!.ratio).coerceIn(1 / MOST_LONG, MOST_LONG)
        // A changed picture comes out as the model draws it.
        if (family.can("reference")) return Frame(size(quality.pixels, ratio, step))
        val middle = sqrt(quality.pixels / ratio)
        return (2..(middle * 1.3).toInt() step 2).asSequence().filter { it > middle * 0.7 }.map { Size((it * ratio / 2).roundToInt() * 2, it) }
            .filter { known == null || it.width * known.second == it.height * known.first }.map { Frame(it, drawn(it)) }.minBy { (size, drawn) ->
                val (out, all) = size.width.toDouble() * size.height to drawn.width.toDouble() * drawn.height
                // Near the number of dots that the quality stands for, with little drawn for nothing, and where it is no worse a size that people know.
                abs(ln(out / quality.pixels)) + 2 * ln(all / out) + max(0.0, ln(all / quality.pixels)) + 8 * abs(ln(size.ratio / ratio)) + if (size.width % 8 == 0 && size.height % 8 == 0) 0.0 else 0.1
            }
    }

    /** The size that somebody typed, as files can have it: even numbers, and not more than a computer takes. */
    fun fit(wanted: Size): Size {
        val (width, height) = wanted.width.coerceAtLeast(LEAST).toDouble() to wanted.height.coerceAtLeast(LEAST).toDouble()
        val much = minOf(1.0, SIDE / max(width, height), sqrt(DOTS / (width * height)))
        fun even(side: Double) = ((side * much / 2).toInt() * 2).coerceAtLeast(LEAST)
        return Size(even(width), even(height))
    }

    /** What can go wrong with this size. Somebody who wants it gets it all the same. */
    fun risk(family: Family, size: Size): String? {
        val (most, least) = family.qualities.maxOf { it.pixels } to family.qualities.minOf { it.pixels }
        val dots = size.width.toLong() * size.height
        return when {
            dots > most * 1.2 -> "That is larger than ${family.title} was tried with here. Things can appear twice, and it can run out of memory."
            size.ratio !in 1 / MOST_LONG..MOST_LONG -> "${family.title} never learned strips that are this long. Things can appear twice."
            dots < least * 0.6 -> "That is very small for ${family.title}. Faces and small things get blurred."
            else -> null
        }
    }

    /** The quality whose number of dots is closest to this size. */
    fun near(family: Family, size: Size): Quality = family.qualities.minBy { abs(ln(size.width.toDouble() * size.height / it.pixels)) }

    fun size(family: Family, quality: Quality, shape: Shape, like: Size? = null): Size = frame(family, quality, shape, like).size

    /** Models only draw sizes in steps. Of the ones with about as many dots, this is the one whose shape comes closest, so that almost nothing of a picture is cut off. */
    private fun size(pixels: Long, ratio: Double, step: Int): Size {
        fun off(size: Size) = abs(ln(size.ratio / ratio)) * 6 + abs(ln(size.width.toDouble() * size.height / pixels))
        val middle = sqrt(pixels / ratio) / step
        return (max(1, (middle * 0.85).toInt())..(middle * 1.15).toInt() + 1).map { Size(max(step, (it * ratio).roundToInt() * step), it * step) }.minBy(::off)
    }

    fun frames(family: Family, seconds: Int): Int {
        if (!family.video) return 1
        val step = family.recipe.frameStep
        return (seconds * family.recipe.fps / step.toDouble()).roundToInt() * step + 1
    }

    /** A model that changes videos sees fewer pictures than the video has: every second one of thirty, for example. What lies between comes from them. */
    private fun every(family: Family, film: Film): Int = max(1, Math.rint(film.rate.toDouble() / family.recipe.fps).toInt())

    /** The longest piece of this video that can be changed in one go, in seconds. */
    fun longest(family: Family, film: Film): Double = minOf(film.seconds, ((family.recipe.longest ?: family.recipe.most ?: 81) - 1) * every(family, film) / film.rate.toDouble())

    private fun change(family: Family, quality: Quality, wish: Wish, film: Film, steps: Int, learned: Double?): Plan {
        val begin = wish.begin.coerceIn(0.0, max(0.0, film.seconds - 1.0 / film.rate))
        val seconds = (wish.length.takeIf { it > 0 } ?: film.seconds).coerceAtMost(minOf(film.seconds - begin, longest(family, film)))
        val frames = if (wish.trial) 1 else max(2, (seconds * film.rate).roundToInt())
        val step = family.recipe.frameStep
        // Of the video, the model only draws what it sees: in its own size and with its own number of pictures.
        val seen = ceil((frames - 1) / every(family, film).toDouble() / step).toInt() * step + 1
        val (time, from) = estimate(family, quality.pixels, seen, steps, null, learned, 0, wish, card = true)
        return Plan(emptyList(), emptyList(), film.even.width, film.even.height, frames, film.rate, steps, 0, time * quality.slower, from)
    }

    fun quality(family: Family, id: String): Quality =
        family.qualities.firstOrNull { it.id == id } ?: family.qualities.firstOrNull { it.id == "good" } ?: family.qualities.first()

    /** The sizes in which a tool can draw something again, in the same shape. One of them can be the size that it has: then only its faults go away. */
    fun larger(tool: Family, width: Int, height: Int): List<Pair<Quality, Size>> = tool.qualities.mapNotNull { quality ->
        val much = sqrt(quality.pixels / (width.toDouble() * height))
        val size = if (much in 0.95..1.05) Size(width / 2 * 2, height / 2 * 2) else Size((width * much / 2).roundToInt() * 2, (height * much / 2).roundToInt() * 2)
        (quality to size).takeIf { much >= 0.95 && max(size.width, size.height) <= LONGEST }
    }

    /** Which of its sizes that was. */
    fun quality(tool: Family, size: Size): Quality = tool.qualities.minBy { abs(ln(it.pixels / (size.width.toDouble() * size.height))) }

    /** The size changes little, because the models draw about the same amount for all of them. */
    fun larger(tool: Family, size: Size, frames: Int, learned: Double?): Double =
        (tool.speed?.run { seconds * frames / this.frames * (0.75 + 0.25 * size.width * size.height / pixels) } ?: 0.0) * (learned ?: 1.0)

    /** A job for a computer. It knows itself how to do it, so this only says what, and finds out first what is missing. */
    fun order(wish: Wish, learned: Double? = null): Plan {
        val (family, main) = check(wish)
        val quality = quality(family, wish.quality)
        family.parts.firstOrNull { it.extra == null && stock.of(it.file) == null }?.let { throw CantPlan("${it.title} is missing. Open Models and finish the download.") }
        val fast = faster(family, main)
        val steps = wish.steps ?: fast?.steps ?: quality.steps ?: family.recipe.steps
        if (family.changes) return change(family, quality, wish, wish.film ?: throw CantPlan(nothing(family, "source")), steps, learned)
        val (size, drawn) = frame(family, quality, wish.shape, wish.like, wish.size)
        val (width, height) = drawn
        val frames = frames(family, wish.seconds)
        val (seconds, from) = estimate(family, width.toLong() * height, frames, steps, null, learned, 0, wish, card = true)
        return Plan(emptyList(), emptyList(), width, height, frames, family.recipe.fps, steps, 0, seconds * quality.slower, from, size)
    }

    protected fun check(wish: Wish): Pair<Family, Installed> {
        val family = catalogue.family(wish.family) ?: throw CantPlan("This model's family is unknown.")
        val main = stock.all().firstOrNull { it.file == wish.model } ?: throw CantPlan("The model is no longer there.")
        if (main.fit == Fit.NO) throw CantPlan(main.note ?: "The phone can't read this model.")
        family.recipe.needs?.let { need ->
            if (wish.pictures.none { it.role == need }) throw CantPlan(nothing(family, need))
        }
        return family to main
    }

    private fun nothing(family: Family, need: String) = "${family.title} needs " + when (need) { "reference" -> "a picture to change."; "source" -> "a video to change."; else -> "a start picture." }

    fun faster(family: Family, main: Installed): Faster? = family.faster.firstOrNull { f -> f.match.any { m -> main.base.equals(m, true) || main.file.contains(m, true) } }

    protected fun estimate(
        family: Family, pixels: Long, frames: Int, steps: Int, second: SecondPass?, learned: Double?, bytes: Long, wish: Wish, card: Boolean = false,
    ): Pair<Double, String> {
        val speed = family.speed ?: return 0.0 to "guess"
        fun cost(p: Double, f: Int, s: Int): Double {
            val size = p * f / (speed.pixels.toDouble() * speed.frames)
            // Attention compares every part of the picture with every other, so time grows a bit faster than the size.
            // On a graphics card it doesn't: LTX-2.5 took 28 to 55 seconds for sizes of 0.6 to 1.6, and a quarter was the same for all.
            return speed.seconds / speed.steps * s * if (card) 0.25 + 0.75 * size else size * (0.75 + 0.25 * size)
        }
        var total = if (second == null) cost(pixels.toDouble(), frames, steps) else
            cost(pixels.toDouble() / (second.scale * second.scale), frames, steps) + cost(pixels.toDouble(), frames, second.steps)
        // A computer lets LoRAs calculate beside the 4-bit model. One cost nothing that we could measure, and a second one a tenth.
        if (wish.loras.isNotEmpty()) total *= if (card) 1.05 else 1.3
        val start = bytes / 2.0e9
        return if (learned != null) (total + start) * learned to "this phone" else total + start to speed.from
    }

    private companion object {
        const val LONGEST = 8192
        /** Longer strips come out wrong: the models never saw any. */
        const val MOST_LONG = 2.5
        /** What the station takes. */
        const val LEAST = 64
        const val SIDE = 4032
        const val DOTS = 4_200_000.0
    }
}

/** Jobs for the engine on this phone. */
class Planner(catalogue: Catalogue, private val library: Library) : Outline(catalogue, library) {
    /** `learned` is how much longer or shorter than expected this phone took before with this family. */
    fun plan(wish: Wish, phone: Phone, learned: Double? = null): Plan {
        val (family, main) = check(wish)
        val recipe = family.recipe

        val files = ArrayList<Pair<String, Installed>>()
        files += (if (main.role == "model") "model" else "diffusion") to main
        val quality = quality(family, wish.quality)
        for (part in family.parts) {
            if (part.role == "hires_model") {
                if (!quality.secondPass) continue
            }
            if (part.role == "boost") continue
            val have = library.of(part.file) ?: throw CantPlan("${part.title} is missing. Open Models and finish the download.")
            files += part.role to have
        }

        val open = ArrayList<String>()
        files.filter { it.first != "hires_model" }.forEach { (role, item) -> open += "$role=${library.path(item).path}" }
        val (size, target) = frame(family, quality, wish.shape, wish.like, wish.size)
        val frames = frames(family, wish.seconds)
        val settle = if (wish.pictures.any { it.role == "start" }) 0 else recipe.settle
        val pixels = target.width.toLong() * target.height
        // The finished pictures wait in memory twice, as the decoder's numbers and as plain colours.
        val finished = pixels * (frames + settle) * 15
        val decode = pixels * recipe.decode
        val boost = recipe.boost?.takeIf { quality.boost }
        val loras = ArrayList<Pair<Double, File>>()
        if (boost != null) {
            val item = library.of(family.parts.first { it.role == "boost" }.file) ?: throw CantPlan("${quality.title} needs one more file. Get it in Models, under ${family.title}.")
            loras += 1.0 to library.path(item)
        }
        for (lora in wish.loras) loras += lora.weight to File(library.folder, lora.file)
        // A LoRA stays in memory next to the model that it changes.
        val sizes = files.map { it.first to it.second.size } + ("lora" to library.all().filter { i -> loras.any { it.second == library.path(i) } }.sumOf { it.size })
        val decoder = sizes.filter { it.first in decoderRoles }.sumOf { it.second }
        val inParts = family.video && phone.npu != null && decoder + decode + finished > budget(phone)
        open += placement(sizes, phone, if (inParts) finished + (decode * PART * PART).toLong() else finished + decode)
        open += "threads=4"
        open += "flash_attn=1"
        open += "vae_conv_direct=1"
        if (main.fit == Fit.CONVERTED || main.role == "model") recipe.weightType?.let { open += "weight_type=$it" }

        val fast = faster(family, main)
        val steps = boost?.steps ?: wish.steps ?: fast?.steps ?: quality.steps ?: recipe.steps
        val cfg = wish.cfg ?: fast?.cfg ?: recipe.cfg
        val own = wish.steps != null && wish.steps != recipe.steps
        val second = recipe.secondPass?.takeIf { quality.secondPass }

        val run = ArrayList<String>()
        if (family.video) {
            run += "video=1"
            run += "frames=${frames + settle}"
            if (settle > 0) run += "skip=$settle"
            run += "fps=${recipe.fps}"
        }
        run += "prompt=${prompt(wish, recipe)}"
        if (family.can("negative") && cfg > 1.0 && wish.negative.isNotBlank()) run += "negative=${wish.negative.trim()}"
        run += "width=${second?.before(target.width) ?: target.width}"
        run += "height=${second?.before(target.height) ?: target.height}"
        run += "seed=${wish.seed}"
        run += "cfg=$cfg"
        (boost?.sampler ?: fast?.sampler ?: recipe.sampler)?.let { run += "sampler=$it" }
        (fast?.scheduler ?: recipe.scheduler)?.let { run += "scheduler=$it" }
        recipe.shift?.let { run += "shift=$it" }
        // The engine adds the steps of both halves together.
        val twoParts = files.any { it.first == "high_noise" }
        val early = if (twoParts) steps / 2 else 0
        run += "steps=${steps - early}"
        val sigmas = boost?.sigmas ?: if (own) null else recipe.sigmas
        (sigmas ?: recipe.shift?.let { spaced(steps, it) })?.let { run += "sigmas=$it" }
        if (twoParts) run += "high_noise_steps=$early"
        if (second != null) {
            run += "hires=1"
            files.firstOrNull { it.first == "hires_model" }?.let { run += "hires_model=${library.path(it.second).path}" }
            run += "hires_scale=${second.scale}"
            run += "hires_sigmas=${second.sigmas}"
        }
        if (!family.video && wish.pictures.any { it.role == "start" }) run += "strength=${wish.strength}"
        for ((weight, file) in loras) for (stage in stages(file.name, twoParts)) run += "lora=$weight|$stage|${file.path}"
        run += "preview_every=1"

        // Large pictures are decoded in tiles, or the decoder alone would need several gigabytes.
        if (!family.video && pixels > 1_200_000) run += "vae_tiling=1"
        if (family.video) {
            // A few pictures at a time: without this, five seconds need four times the memory.
            run += "vae_temporal_tiling=1"
            recipe.decodeStep?.let { run += "vae_tiling_args=temporal_tile_frames=$it" }
            if (inParts) { run += "vae_tiling=1"; run += "vae_part=${PART}x$PART" }
        }
        val (seconds, from) = estimate(family, pixels, frames + settle, steps, second, learned, files.sumOf { it.second.size }, wish)
        return Plan(open, run, target.width, target.height, frames, recipe.fps, steps, second?.steps ?: 0, seconds, from, size)
    }

    /**
     * Even steps from noise to picture, moved towards the noise as the model was trained. The engine's own list for these models ends with
     * a step from 0.001 to 0, which takes as long as the others and changes nothing.
     */
    private fun spaced(steps: Int, shift: Double): String =
        (0..steps).joinToString(",") { i -> (1 - i.toDouble() / steps).let { t -> String.format(Locale.ROOT, "%.5f", shift * t / (1 + (shift - 1) * t)) } }

    /** Models in two parts have a LoRA for each. */
    private fun stages(file: String, twoParts: Boolean): List<Int> = when {
        !twoParts -> listOf(0)
        Half.of(file) == Half.HIGH -> listOf(1)
        Half.of(file) == Half.LOW -> listOf(0)
        else -> listOf(1, 0)
    }

    /** Some models want marks around speech and sound. People write quotation marks, and a line that begins with "Sound:". */
    private fun prompt(wish: Wish, recipe: Recipe): String {
        var text = (wish.words ?: wish.prompt).trim()
        recipe.speech?.takeIf { (open, close) -> open.trim() !in text && close.trim() !in text }?.let { (open, close) ->
            text = QUOTE.replace(text) { open + it.groupValues[1].trim() + close }
        }
        recipe.sound?.takeIf { (open, close) -> open.trim() !in text && close.trim() !in text }?.let { (open, close) ->
            text = SOUND.replace(text) { open + it.groupValues[1].trim() + close }
        }
        return text
    }

    /** Where each part works and where it waits. Parts that don't fit together are read from storage when it's their turn. */
    fun placement(files: List<Pair<String, Long>>, phone: Phone, decoding: Long = 0): List<String> {
        if (phone.npu == null) return emptyList()
        val out = mutableListOf("backend=diffusion=HTP0,te=HTP0,vae=HTP0")
        val budget = budget(phone)
        val text = files.filter { it.first in textRoles }.sumOf { it.second }
        val rest = files.filter { it.first !in textRoles && it.first != "hires_model" }.sumOf { it.second }
        val drawing = files.filter { it.first !in textRoles && it.first !in decoderRoles && it.first != "hires_model" }.sumOf { it.second }
        val work = 1_200_000_000L
        when {
            text + rest + max(work, decoding) <= budget -> Unit
            max(text, rest) + work <= budget && rest + decoding <= budget -> out += "params_backend=te=disk"
            // Each part gives its memory back before the next one begins. Reading it again takes a few seconds.
            max(text, drawing) + work <= budget -> out += "params_backend=te=disk,diffusion=disk,vae=disk"
            else -> {
                out += "params_backend=te=disk,diffusion=disk,vae=disk"
                out += "max_vram=HTP0=" + String.format(Locale.ROOT, "%.1f", (budget - files.filter { it.first == "lora" }.sumOf { it.second }) / 1073741824.0)
            }
        }
        return out
    }

    /** Memory for the engine: what is free now, minus a reserve that keeps Android from closing the app. */
    fun budget(phone: Phone): Long =
        (phone.free - 2_500_000_000L).coerceIn(3_000_000_000L, max(3_000_000_000L, phone.ram - 7_000_000_000L))

    companion object {
        val textRoles = setOf("llm", "llm_vision", "t5xxl", "clip_l", "clip_g")
        private val decoderRoles = setOf("vae", "tae", "audio_vae")
        /** Width and height of the pieces when a video is too large to decode whole. They overlap, so no line shows. */
        private const val PART = 0.625
        private val QUOTE = Regex("[\"“”„]([^\"“”„\\n]*[^\"“”„\\s][^\"“”„\\n]*)[\"“”]")
        private val SOUND = Regex("(?im)^[ \\t]*sound:[ \\t]*(\\S.*)$")
    }
}

/** Times from this phone. They replace the guesses after the first picture. */
@Serializable
data class Times(val factors: Map<String, Double> = emptyMap()) {
    fun factor(family: String): Double? = factors[family]

    fun learn(family: String, expected: Double, real: Double, known: Double?): Times {
        if (expected <= 0 || real <= 0) return this
        val plain = expected / (known ?: 1.0)
        val now = real / plain
        val next = if (known == null) now else known * 0.5 + now * 0.5
        return Times(factors + (family to next))
    }
}

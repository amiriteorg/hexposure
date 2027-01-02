package run.hexposure.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

/** Everything the app knows about models lives in catalogue.json, so a new model needs no new code. */
@Serializable
data class Catalogue(
    val format: Int, val families: List<Family>, val upscalers: List<Upscaler> = emptyList(),
    /** What a computer uses on finished pictures and videos. They look like families, but nobody writes a description for them. */
    val tools: List<Family> = emptyList(),
    /** The language model that writes every wish out for its model and LoRAs. */
    val writer: Writer? = null,
) {
    fun family(id: String?): Family? = (families + tools).firstOrNull { it.id == id }

    /** Draws a finished picture or video again in a larger size. */
    fun larger(video: Boolean): Family? = tools.firstOrNull { it.larger && it.takes == if (video) "video" else "picture" }

    fun variant(id: String?): Variant? = families.firstNotNullOfOrNull { f -> f.variants.firstOrNull { it.id == id } }

    /** Civitai writes base models as names like "SDXL 1.0". */
    fun byCivitaiBase(name: String?): Family? =
        name?.let { n -> families.firstOrNull { f -> f.civitai.any { it.equals(n, ignoreCase = true) } } }

    /** Hugging Face tags look like "base_model:adapter:Lightricks/LTX-2.5". */
    fun byHubTags(tags: List<String>): Family? {
        val bases = tags.filter { it.startsWith("base_model:") }.map { it.substringAfterLast(':') }.toSet()
        return families.firstOrNull { f -> f.hub.any { it in bases } }
    }

    fun byEngineName(name: String?): Family? = name?.let { n -> families.firstOrNull { it.engine == n } }

    companion object {
        val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false; encodeDefaults = true }

        fun builtIn(): Catalogue =
            read(Catalogue::class.java.getResourceAsStream("/catalogue.json")!!.use { it.readBytes().decodeToString() })

        fun read(text: String): Catalogue = json.decodeFromString(serializer(), text)
    }
}

@Serializable
data class Family(
    val id: String,
    val title: String,
    val makes: String,
    val line: String = "",
    val engine: String,
    val licence: Licence,
    val variants: List<Variant> = emptyList(),
    val parts: List<Part> = emptyList(),
    val recipe: Recipe,
    val qualities: List<Quality>,
    val seconds: List<Int> = emptyList(),
    val abilities: Set<String> = emptySet(),
    val speed: Speed? = null,
    val faster: List<Faster> = emptyList(),
    val civitai: List<String> = emptyList(),
    val hub: List<String> = emptyList(),
    /** For a tool, and for a model that changes videos: "picture" or "video". */
    val takes: String? = null,
    /** The kind of text that its models read, see Writing.kt. */
    val guide: String? = null,
) {
    val video: Boolean get() = makes == "video"
    val larger: Boolean get() = makes == "larger"
    /** It changes a video that somebody gives. */
    val changes: Boolean get() = video && takes == "video"
    fun can(ability: String): Boolean = ability in abilities
    /** It draws with two models, and LoRAs for it come in pairs. */
    val halves: Boolean get() = parts.any { it.role == "high_noise" }
}

@Serializable
data class Licence(val name: String, val url: String, val note: String? = null)

/** One file that can be the main model of a family. `ram` is the smallest phone memory in GB it suits. */
@Serializable
data class Variant(
    val id: String,
    val title: String,
    val line: String = "",
    val ram: Int = 0,
    val role: String,
    val file: RemoteFile,
)

/** A file that the main model needs. `role` is the name of the engine setting it goes into. With `extra`, it also works without, and this says what the file adds. */
@Serializable
data class Part(val role: String, val title: String, val file: RemoteFile, val extra: String? = null)

/** It looks like a part, but it helps every model. */
@Serializable
data class Writer(val role: String, val title: String, val line: String = "", val licence: Licence, val file: RemoteFile) {
    val part: Part get() = Part(role, title, file)
}

@Serializable
data class RemoteFile(
    val repo: String,
    val path: String,
    val rev: String = "main",
    val size: Long = 0,
    val sha256: String? = null,
    val gated: Boolean = false,
) {
    val name: String get() = path.substringAfterLast('/')
    val url: String get() = HuggingFace.fileUrl(repo, path, rev)
}

@Serializable
data class Upscaler(
    val id: String,
    val title: String,
    val line: String = "",
    val scale: Int,
    val licence: Licence,
    val file: RemoteFile,
)

@Serializable
data class Recipe(
    val steps: Int,
    val cfg: Double = 1.0,
    val sampler: String? = null,
    val scheduler: String? = null,
    /** The maker's own noise levels, for models that learned only these. */
    val sigmas: String? = null,
    /** For models with even steps: how far these are moved towards the noise. */
    val shift: Double? = null,
    val secondPass: SecondPass? = null,
    val boost: Boost? = null,
    val sizeStep: Int = 16,
    val frameStep: Int = 1,
    val fps: Int = 24,
    val weightType: String? = null,
    val needs: String? = null,
    /** The most pictures that the model draws at once. */
    val most: Int? = null,
    /** The most in all, where the computer draws a long video in several pieces. */
    val longest: Int? = null,
    /** What the picture decoder needs beside its own file, in bytes for each dot of one picture. Measured with a stand-in for the phone's driver. */
    val decode: Int = 0,
    /** How many of the model's own pictures the decoder takes at once, where its usual number needs too much memory. */
    val decodeStep: Int? = null,
    /** Pictures that the model needs to settle, when it starts from words. They are made and left out. */
    val settle: Int = 0,
    /** What the model wants to see before and after words that somebody says. */
    val speech: List<String>? = null,
    /** The same around a description of what is heard. */
    val sound: List<String>? = null,
)

/** Draws again in a larger size. With a part "hires_model" that file enlarges the video before, otherwise the engine does it. */
@Serializable
data class SecondPass(val scale: Double, val sigmas: String) {
    val steps: Int get() = sigmas.count { it == ',' }

    /** The first pass of a video that ends with `size` dots. */
    fun before(size: Int): Int = (size / scale).roundToInt()

    /** Sizes that both passes can draw, when the model wants multiples of `step`. */
    fun sizeStep(step: Int): Int = generateSequence(step) { it + step }.first { val b = it / scale; b == Math.rint(b) && b.toInt() % step == 0 }
}

@Serializable
data class Quality(
    val id: String,
    val title: String,
    val pixels: Long,
    val secondPass: Boolean = false,
    val boost: Boolean = false,
    /** Where fewer steps than the recipe's lose little. */
    val steps: Int? = null,
    /** How much longer it takes than its size says, where a graphics card runs out of memory and has to swap. */
    val slower: Double = 1.0,
)

/** Fewer steps, with the LoRA that the family has as the part `boost`. */
@Serializable
data class Boost(val sampler: String, val sigmas: String) {
    val steps: Int get() = sigmas.count { it == ',' }
}

/** One measured or guessed time, to scale from. */
@Serializable
data class Speed(val pixels: Long, val frames: Int, val steps: Int, val seconds: Double, val from: String)

/** Models that were trained to need fewer steps are recognised by their base model or their name. */
@Serializable
data class Faster(
    val match: List<String>,
    val steps: Int,
    val cfg: Double,
    val sampler: String? = null,
    val scheduler: String? = null,
)

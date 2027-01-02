package run.hexposure.engine

import kotlinx.serialization.Serializable
import run.hexposure.core.Wish
import java.io.File

/** One task for the engine process. It holds everything, so the engine needs nothing else from the app. */
@Serializable
data class Job(
    val id: String,
    val title: String,
    val video: Boolean,
    /** Folder and name without ending of the result. */
    val out: String,
    val open: List<String> = emptyList(),
    val run: List<String> = emptyList(),
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 24,
    val steps: Int = 0,
    val secondSteps: Int = 0,
    /** Start, end and reference pictures, already cut to size. */
    val pictures: List<JobPicture> = emptyList(),
    val upscale: Upscale? = null,
    /** Kept beside the result, so that it can be made again or changed. */
    val wish: Wish? = null,
    val model: String = "",
    val family: String = "",
    val expected: Double = 0.0,
)

@Serializable
data class JobPicture(val role: Int, val path: String)

@Serializable
data class Upscale(val model: String, val picture: String, val backend: String? = null)

@Serializable
enum class Stage {
    WAITING, LOADING, READING, DRAWING, REFINING, DECODING, SAVING,
    /** From this phone to a computer, and back. */
    SENDING, FETCHING,
    DONE, STOPPED, FAILED,
}

@Serializable
data class JobState(
    val id: String,
    val title: String,
    val video: Boolean,
    val stage: Stage = Stage.WAITING,
    val step: Int = 0,
    val steps: Int = 0,
    /** Seconds since the job began, and the seconds of one step. */
    val seconds: Double = 0.0,
    val stepSeconds: Double = 0.0,
    /** It waits because the phone is hot. `rested` counts the seconds of such waits; no time estimate should include them. */
    val resting: Boolean = false,
    val rested: Double = 0.0,
    /** Degrees of the battery. */
    val degrees: Double? = null,
    val error: String? = null,
    val result: String? = null,
    val family: String = "",
    val expected: Double = 0.0,
    /** What a language model made of the wish, as soon as it has. */
    val words: String? = null,
) {
    val over: Boolean get() = stage == Stage.DONE || stage == Stage.STOPPED || stage == Stage.FAILED
}

@Serializable
data class EngineState(
    val now: JobState? = null,
    val waiting: List<JobState> = emptyList(),
    val devices: String = "",
    val version: String = "",
    val loaded: String? = null,
)

/** Something finished that can be drawn again in a larger size: a result of this app, or a photo or video that somebody took. */
data class Source(val file: File, val video: Boolean, val width: Int, val height: Int, val frames: Int = 1, val fps: Int = 24, val made: Made? = null, val rate: Double = fps.toDouble())

/** What lies beside each result, as name.json. */
@Serializable
data class Made(
    val id: String,
    val file: String,
    val video: Boolean,
    val width: Int,
    val height: Int,
    val frames: Int = 1,
    val fps: Int = 0,
    val sound: Boolean = false,
    val time: Long,
    val seconds: Double,
    val model: String,
    val family: String,
    val wish: Wish? = null,
    val seed: Long = -1,
    val bytes: Long = 0,
    /** The computer that made it, when it wasn't this phone. */
    val place: String? = null,
    /** What a language model made of the wish, where one helped. */
    val words: String? = null,
)

package run.hexposure.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.serialization.Serializable
import run.hexposure.core.CantPlan
import run.hexposure.core.Film
import run.hexposure.engine.Source
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/** A video that somebody wants to change, and the piece of it that changes. Beside it lies its first picture. */
@Serializable
data class Clip(val path: String, val film: Film, val begin: Double = 0.0, val length: Double = film.seconds, val sound: Boolean = false) {
    val still: String get() = path.substringBeforeLast('.') + ".jpg"
    val end: Double get() = minOf(begin + length, film.seconds)
}

/** Opens photos and videos from the phone, so that they can be made larger or changed. */
object Sources {
    private const val HOURS = 3 * 60 * 60 * 1000L
    /** What a computer takes. */
    private const val FRAMES = 10_000
    private const val KEPT = 5
    private const val BYTES = 4_000_000_000L

    /** A copy of something that was given before, because what becomes larger is deleted afterwards. */
    fun again(context: Context, from: File, clip: Clip?, name: String): Source {
        val to = File(folder(context), "$name.${from.extension}")
        from.copyTo(to, true)
        if (clip != null) return Source(to, true, clip.film.width, clip.film.height, (clip.film.seconds * clip.film.rate).roundToInt(), clip.film.rate)
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(to.path, it) }
        if (size.outWidth <= 0) throw IOException("The picture could not be read.")
        return Source(to, false, size.outWidth, size.outHeight)
    }

    private fun folder(context: Context) = File(context.cacheDir, "larger").apply {
        mkdirs()
        // Copies of earlier ones, which something kept from being deleted.
        listFiles().orEmpty().filter { it.lastModified() < System.currentTimeMillis() - HOURS }.forEach { it.delete() }
    }

    fun open(context: Context, uri: Uri, name: String): Source {
        val folder = folder(context)
        return if (isVideo(context, uri)) video(context, uri, File(folder, "$name.mp4")) else picture(context, uri, File(folder, "$name.jpg"))
    }

    fun isVideo(context: Context, uri: Uri): Boolean = context.contentResolver.getType(uri).orEmpty().startsWith("video/")

    /** A video to change. It stays until a few others came after it, so that the same settings can be used again. */
    fun clip(context: Context, uri: Uri, name: String): Clip {
        val folder = File(context.filesDir, "given").apply { mkdirs() }
        folder.listFiles { f -> f.extension == "mp4" }.orEmpty().sortedByDescending { it.lastModified() }.drop(KEPT - 1).forEach { it.delete() }
        val source = video(context, uri, File(folder, "$name.mp4"))
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(source.file.path)
            val first = reader.getFrameAtTime(0) ?: throw IOException("This video could not be opened.")
            val clip = Clip(source.file.path, Film(source.width, source.height, source.frames / source.rate, source.fps), sound = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes")
            File(clip.still).outputStream().use { first.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            return clip
        } catch (e: Exception) {
            source.file.delete()
            throw e
        } finally {
            reader.release()
        }
    }

    /** The picture of the video with which its piece begins. */
    fun still(clip: Clip): String {
        val to = File(clip.path.substringBeforeLast('.') + "-${(clip.begin * 1000).roundToInt()}.jpg")
        if (to.isFile) return to.path
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(clip.path)
            val picture = reader.getFrameAtTime((clip.begin * 1_000_000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST) ?: throw IOException("This video could not be opened.")
            to.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        } finally {
            reader.release()
        }
        return to.path
    }

    private fun picture(context: Context, uri: Uri, to: File): Source {
        val picture = Pictures.open(context, uri, 6000)
        to.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 98, it) }
        return Source(to, false, picture.width, picture.height)
    }

    private fun video(context: Context, uri: Uri, to: File): Source {
        val reader = MediaMetadataRetriever()
        val facts = try {
            reader.setDataSource(context, uri)
            fun fact(key: Int) = reader.extractMetadata(key)?.toIntOrNull() ?: 0
            if (fact(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER) in setOf(MediaFormat.COLOR_TRANSFER_ST2084, MediaFormat.COLOR_TRANSFER_HLG)) {
                throw CantPlan("This is an HDR video. Graven can't keep its colours yet.")
            }
            val seconds = fact(MediaMetadataRetriever.METADATA_KEY_DURATION) / 1000.0
            val frames = fact(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT).takeIf { it > 0 } ?: (seconds * 30).roundToInt()
            val (width, height) = fact(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) to fact(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            if (width <= 0 || height <= 0 || frames <= 0) throw IOException("This video could not be opened.")
            if (frames > FRAMES) throw CantPlan("This video is too long. This one may have ${(FRAMES / (frames / max(0.1, seconds)) / 60).toInt()} minutes.")
            val upright = fact(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 == 0
            Source(to, true, if (upright) width else height, if (upright) height else width, frames, (frames / max(0.1, seconds)).roundToInt().coerceIn(1, 240), rate = frames / max(0.1, seconds))
        } finally {
            reader.release()
        }
        try {
            (context.contentResolver.openInputStream(uri) ?: throw IOException("This video could not be opened.")).use { input -> to.outputStream().use { input.copyTo(it, 1024 * 1024) } }
        } catch (e: IOException) {
            to.delete()
            throw e
        }
        if (to.length() > BYTES) { to.delete(); throw CantPlan("This video is too large. Up to 4 GB work.") }
        return facts
    }
}

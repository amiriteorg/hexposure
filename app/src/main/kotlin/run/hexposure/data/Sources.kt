package run.hexposure.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import run.hexposure.core.CantPlan
import run.hexposure.engine.Source
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/** Opens photos and videos from the phone, so that they can be made larger. */
object Sources {
    private const val HOURS = 3 * 60 * 60 * 1000L
    /** What a computer takes. */
    private const val FRAMES = 10_000
    private const val BYTES = 4_000_000_000L

    fun open(context: Context, uri: Uri, name: String): Source {
        val folder = File(context.cacheDir, "larger").apply { mkdirs() }
        // Copies of earlier ones, which something kept from being deleted.
        folder.listFiles().orEmpty().filter { it.lastModified() < System.currentTimeMillis() - HOURS }.forEach { it.delete() }
        return if (context.contentResolver.getType(uri).orEmpty().startsWith("video/")) video(context, uri, File(folder, "$name.mp4")) else picture(context, uri, File(folder, "$name.jpg"))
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
            Source(to, true, if (upright) width else height, if (upright) height else width, frames, (frames / max(0.1, seconds)).roundToInt().coerceIn(1, 240))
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

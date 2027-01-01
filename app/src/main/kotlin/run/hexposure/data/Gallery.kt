package run.hexposure.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import run.hexposure.core.Catalogue
import run.hexposure.engine.Made
import java.io.File
import java.io.IOException

/** Everything this phone made: a picture or video, a small JPEG for the overview, and a JSON file with how it was made. */
class Gallery(private val context: Context) {
    val folder = File(context.getExternalFilesDir(null) ?: context.filesDir, "made").apply { mkdirs() }
    private val _items = MutableStateFlow(emptyList<Made>())
    val items: StateFlow<List<Made>> = _items

    fun file(made: Made) = File(folder, made.file)
    fun small(made: Made): File = File(folder, made.file.substringBeforeLast('.') + ".jpg").takeIf { it.isFile } ?: file(made)
    private fun note(made: Made) = File(folder, made.file.substringBeforeLast('.') + ".json")

    fun refresh() {
        _items.value = folder.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { f ->
            runCatching { Catalogue.json.decodeFromString(Made.serializer(), f.readText()) }.getOrNull()?.takeIf { File(folder, it.file).isFile }
        }.sortedByDescending { it.time }
    }

    fun delete(made: Made) {
        listOf(file(made), note(made), File(folder, made.file.substringBeforeLast('.') + ".jpg")).forEach { it.delete() }
        refresh()
    }

    /** Copies into the phone's own photo app. */
    fun saveToPhotos(made: Made) {
        val store = if (made.video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val place = (if (made.video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/Hexposure"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, made.file)
            put(MediaStore.MediaColumns.MIME_TYPE, type(made))
            put(MediaStore.MediaColumns.RELATIVE_PATH, place)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val to = context.contentResolver.insert(store, values) ?: throw IOException("The photo app took nothing.")
        try {
            context.contentResolver.openOutputStream(to)!!.use { out -> file(made).inputStream().use { it.copyTo(out) } }
            context.contentResolver.update(to, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            context.contentResolver.delete(to, null, null)
            throw e
        }
    }

    fun share(made: Made): Intent {
        val uri: Uri = FileProvider.getUriForFile(context, context.packageName + ".files", file(made))
        return Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType(type(made)).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null,
        )
    }

    /** The last picture of a video, to go on from there. */
    fun lastFrame(made: Made): File {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(file(made).path)
            val count = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() ?: made.frames
            val picture = reader.getFrameAtIndex(maxOf(0, count - 1)) ?: throw IOException("The last picture could not be read.")
            val out = File(context.filesDir, "given/last-${made.id}.png").apply { parentFile?.mkdirs() }
            out.outputStream().use { picture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            return out
        } finally {
            reader.release()
        }
    }

    private fun type(made: Made) = if (made.video) "video/mp4" else "image/png"
}

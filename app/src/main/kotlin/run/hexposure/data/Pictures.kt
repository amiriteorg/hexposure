package run.hexposure.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.net.Uri
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import run.hexposure.core.Http
import run.hexposure.core.Size
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.roundToInt

/** Small pictures for lists, from the phone or from a hub, kept in memory and on disk. */
class Pictures(context: Context, private val http: Http) {
    private val folder = File(context.cacheDir, "pictures").apply { mkdirs() }
    private val memory = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val gate = Semaphore(6)

    private fun key(source: String, width: Int) = "$width $source"

    fun ready(source: String, width: Int): Bitmap? = memory.get(key(source, width))

    suspend fun load(source: String, width: Int): Bitmap? = ready(source, width) ?: withContext(Dispatchers.IO) {
        gate.withPermit {
            try {
                ready(source, width) ?: (if (source.startsWith("https://")) remote(source, width) else decode(File(source).readBytes(), width))?.also { if (it.allocationByteCount < 24 * 1024 * 1024) memory.put(key(source, width), it) }  // A very large one would push all others out.
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun remote(url: String, width: Int): Bitmap? {
        val name = MessageDigest.getInstance("SHA-256").digest((if (width == 450) url else key(url, width)).toByteArray()).take(16).joinToString("") { "%02x".format(it) }
        val file = File(folder, name)
        if (!file.isFile) {
            http.get(url, emptyMap()).use { reply ->
                if (reply.code != 200) return null
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(32 * 1024)
                while (out.size() < 12 * 1024 * 1024) {
                    val n = reply.body.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                }
                val small = decode(out.toByteArray(), width) ?: return null
                file.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            }
            tidy()
        }
        return BitmapFactory.decodeFile(file.path)
    }

    private fun tidy() {
        val files = folder.listFiles().orEmpty()
        if (files.size > 1500) files.sortedBy { it.lastModified() }.take(500).forEach { it.delete() }
    }

    private fun decode(bytes: ByteArray, width: Int): Bitmap? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        if (size.outWidth <= 0) return null
        var step = 1
        while (size.outWidth / (step * 2) >= width) step *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = step })
    }

    companion object {
        const val LONGEST = 2048

        fun size(path: String): Size? = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(path, it) }.let { o -> Size(o.outWidth, o.outHeight).takeIf { o.outWidth > 0 && o.outHeight > 0 } }

        /** Opens a photo upright and not larger than the models can use. `tell` hears how large it really is. */
        fun open(context: Context, uri: Uri, longest: Int = LONGEST, tell: (Size) -> Unit = {}): Bitmap =
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                tell(Size(info.size.width, info.size.height))
                val scale = longest.toDouble() / max(info.size.width, info.size.height)
                if (scale < 1) decoder.setTargetSize((info.size.width * scale).roundToInt(), (info.size.height * scale).roundToInt())
            }.let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false) }

        /**
         * Makes a picture exactly as large as the result will be. A model that has to draw a little more sees the edges go on there like in a mirror, so nothing of
         * the picture is cut off.
         */
        fun fit(from: File, size: Size, drawn: Size, to: File): File {
            val (width, height) = size
            val source = BitmapFactory.decodeFile(from.path) ?: throw java.io.IOException("The picture could not be read.")
            val scale = max(width.toDouble() / source.width, height.toDouble() / source.height)
            val w = (width / scale).roundToInt().coerceIn(1, source.width)
            val h = (height / scale).roundToInt().coerceIn(1, source.height)
            val x = (source.width - w) / 2
            val y = (source.height - h) / 2
            val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            Canvas(out).apply {
                drawColor(android.graphics.Color.WHITE)
                drawBitmap(shrink(source, w, width), rect(source, w, width, x, y, h), Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
            }
            val whole = if (drawn == size) out else Bitmap.createBitmap(drawn.width, drawn.height, Bitmap.Config.ARGB_8888).also { all ->
                val edges = BitmapShader(out, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR)
                edges.setLocalMatrix(Matrix().apply { setTranslate(((drawn.width - width) / 2).toFloat(), ((drawn.height - height) / 2).toFloat()) })
                Canvas(all).drawPaint(Paint().apply { shader = edges })
            }
            to.parentFile?.mkdirs()
            to.outputStream().use { whole.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return to
        }

        // Android's filter looks at four dots only, so a much larger picture is halved first. Otherwise fine lines flicker.
        private fun halvings(from: Int, to: Int): Int { var n = 1; while (from / (n * 2) >= to) n *= 2; return n }
        private fun shrink(source: Bitmap, w: Int, width: Int): Bitmap {
            var now = source
            var n = halvings(w, width)
            while (n > 1) { now = Bitmap.createScaledBitmap(now, max(1, now.width / 2), max(1, now.height / 2), true); n /= 2 }
            return now
        }
        private fun rect(source: Bitmap, w: Int, width: Int, x: Int, y: Int, h: Int): Rect {
            val n = halvings(w, width)
            return Rect(x / n, y / n, (x + w) / n, (y + h) / n)
        }
    }
}

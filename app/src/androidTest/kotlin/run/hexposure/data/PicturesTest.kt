package run.hexposure.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import run.hexposure.core.Size
import java.io.File
import kotlin.math.abs

/** What the model gets to see of a picture that somebody gives it. */
class PicturesTest {
    private val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "pictures-test").apply { mkdirs() }

    @After fun clean() { folder.deleteRecursively() }

    /** Grey, with a strip of another colour on each of its four sides. */
    private fun photo(width: Int, height: Int): File {
        val picture = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val (w, h) = width.toFloat() to height.toFloat()
        Canvas(picture).apply {
            drawColor(Color.GRAY)
            fun strip(left: Float, top: Float, right: Float, bottom: Float, colour: Int) = drawRect(left, top, right, bottom, Paint().apply { color = colour })
            strip(0f, 0f, w * 0.03f, h, Color.RED); strip(w * 0.97f, 0f, w, h, Color.BLUE)
            strip(w * 0.1f, 0f, w * 0.9f, h * 0.03f, Color.GREEN); strip(w * 0.1f, h * 0.97f, w * 0.9f, h, Color.YELLOW)
        }
        return File(folder, "$width.png").also { file -> file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private fun fit(from: File, size: Size, drawn: Size): Bitmap = BitmapFactory.decodeFile(Pictures.fit(from, size, drawn, File(folder, "out.png")).path)

    private fun same(name: String, wanted: Int, got: Int) = assertTrue("$name is ${Integer.toHexString(got)}", listOf(Color.red(wanted) to Color.red(got), Color.green(wanted) to Color.green(got), Color.blue(wanted) to Color.blue(got)).all { (a, b) -> abs(a - b) < 40 })

    @Test fun nothingOfAPictureIsCutOff() {
        for ((wide, tall) in listOf(600 to 400, 3000 to 2000)) {
            val out = fit(photo(wide, tall), Size(750, 500), Size(768, 512))
            assertEquals(768 to 512, out.width to out.height)
            // The result is the middle, 9 dots from the sides and 6 from above, and it has all four strips.
            same("left", Color.RED, out.getPixel(9 + 4, 256)); same("right", Color.BLUE, out.getPixel(9 + 745, 256))
            same("above", Color.GREEN, out.getPixel(384, 6 + 4)); same("below", Color.YELLOW, out.getPixel(384, 6 + 495))
            // What is drawn beyond it goes on as in a mirror.
            same("far left", Color.RED, out.getPixel(0, 256)); same("far below", Color.YELLOW, out.getPixel(384, 511)); same("far right", Color.BLUE, out.getPixel(767, 256))
        }
    }

    @Test fun aPictureOfAnotherShapeLosesOnlyItsSides() {
        val out = fit(photo(600, 400), Size(512, 512), Size(512, 512))
        assertEquals(512 to 512, out.width to out.height)
        same("left", Color.GRAY, out.getPixel(3, 256)); same("above", Color.GREEN, out.getPixel(256, 3)); same("below", Color.YELLOW, out.getPixel(256, 508))
    }

    @Test fun knowsTheSizeOfAFile() {
        assertEquals(Size(600, 400), Pictures.size(photo(600, 400).path))
        assertEquals(null, Pictures.size(File(folder, "nothing.png").path))
    }
}

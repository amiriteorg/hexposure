package run.hexposure.engine

import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Writes a small video with colours and a tone that we know, and reads it back with Android's own player parts. */
class VideoWriterTest {
    private val colours = listOf(Color.rgb(200, 40, 40), Color.rgb(40, 180, 60), Color.rgb(50, 70, 210), Color.rgb(128, 128, 128))

    private fun picture(width: Int, height: Int, shift: Int) = ByteArray(width * height * 3).also { rgb ->
        for (y in 0 until height) for (x in 0 until width) {
            val colour = colours[(x * 4 / width + shift) % 4]
            val at = (y * width + x) * 3
            rgb[at] = Color.red(colour).toByte(); rgb[at + 1] = Color.green(colour).toByte(); rgb[at + 2] = Color.blue(colour).toByte()
        }
    }

    private fun write(width: Int, height: Int, fps: Int, frames: Int, sound: Boolean): File {
        val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "test-${width}x$height-$sound.mp4")
        file.delete()
        val writer = VideoWriter(width, height, fps)
        repeat(frames) { writer.frame(picture(width, height, if (it < frames / 2) 0 else 1)) }
        if (sound) {
            val count = 48_000 * frames / fps
            writer.sound(48_000, 2, FloatArray(count * 2) { (0.5 * sin(2 * PI * (if (it % 2 == 0) 440 else 880) * (it / 2) / 48_000)).toFloat() })
        }
        writer.finish(file)
        return file
    }

    private fun check(file: File, width: Int, height: Int, fps: Int, frames: Int) {
        val seen = MediaMetadataRetriever()
        seen.setDataSource(file.path)
        assertEquals(width.toString(), seen.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
        assertEquals(height.toString(), seen.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
        assertEquals(frames.toString(), seen.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT))
        for ((index, shift) in listOf(1 to 0, frames - 2 to 1)) {
            val bitmap = seen.getFrameAtTime(index * 1_000_000L / fps, MediaMetadataRetriever.OPTION_CLOSEST)!!
            for (band in 0 until 4) {
                val want = colours[(band + shift) % 4]
                val got = bitmap.getPixel(width * (band * 2 + 1) / 8, height / 2)
                val off = maxOf(abs(Color.red(want) - Color.red(got)), abs(Color.green(want) - Color.green(got)), abs(Color.blue(want) - Color.blue(got)))
                assertTrue("frame $index band $band: wanted ${want.toUInt().toString(16)}, got ${got.toUInt().toString(16)}", off <= 14)
            }
        }
        seen.release()
    }

    @Test fun keepsFramesAndColours() = check(write(512, 320, 24, 33, false), 512, 320, 24, 33)

    @Test fun writesAnUprightVideo() = check(write(480, 832, 16, 17, false), 480, 832, 16, 17)

    @Test fun keepsTheSound() {
        val file = write(768, 512, 24, 49, true)
        check(file, 768, 512, 24, 49)
        val reader = MediaExtractor()
        reader.setDataSource(file.path)
        assertEquals(2, reader.trackCount)
        val track = (0 until 2).first { reader.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
        val format = reader.getTrackFormat(track)
        assertEquals(48_000, format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
        assertEquals(2, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
        reader.selectTrack(track)
        val samples = decode(reader, format)
        reader.release()
        assertTrue("length ${samples.size / 2}", abs(samples.size / 2 - 98_000) < 4_000)
        // A tone crosses zero twice per wave. The left and right tones must not have changed places.
        for ((side, hertz) in listOf(0 to 440, 1 to 880)) {
            val part = (24_000 until 72_000).map { samples[it * 2 + side] }
            val crossings = part.zipWithNext().count { (a, b) -> (a < 0) != (b < 0) }
            assertTrue("side $side: $crossings", abs(crossings - hertz * 2) < 12)
        }
    }

    private fun decode(reader: MediaExtractor, format: MediaFormat): ShortArray {
        val coder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        coder.configure(format, null, null, 0)
        coder.start()
        val all = ByteBuffer.allocate(8_000_000).order(ByteOrder.nativeOrder())
        val info = MediaCodec.BufferInfo()
        var fed = false
        while (true) {
            if (!fed) coder.dequeueInputBuffer(10_000).takeIf { it >= 0 }?.let { at ->
                val size = reader.readSampleData(coder.getInputBuffer(at)!!, 0)
                fed = size < 0
                coder.queueInputBuffer(at, 0, maxOf(size, 0), maxOf(reader.sampleTime, 0), if (fed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                reader.advance()
            }
            val at = coder.dequeueOutputBuffer(info, 10_000)
            if (at >= 0) {
                val out = coder.getOutputBuffer(at)!!
                out.position(info.offset).limit(info.offset + info.size)
                all.put(out)
                coder.releaseOutputBuffer(at, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        coder.release()
        all.flip()
        return ShortArray(all.remaining() / 2).also { all.asShortBuffer().get(it) }
    }

    @Test fun cutsTheEdgesOff() {
        // Each dot says where it was.
        val (width, height) = 20 to 12
        val all = ByteArray(width * height * 3) { (it / 3).toByte() }
        val cut = middle(all, width, height, 16, 8)
        assertEquals(16 * 8 * 3, cut.size)
        assertEquals((2 * width + 2).toByte(), cut[0])
        assertEquals((9 * width + 17).toByte(), cut.last())
    }
}

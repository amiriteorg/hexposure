package run.hexposure.engine

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/** The middle of a picture, without the edges that the model only drew because of its steps. */
internal fun middle(rgb: ByteArray, width: Int, height: Int, w: Int, h: Int): ByteArray {
    val out = ByteArray(w * h * 3)
    val (x, y) = (width - w) / 2 to (height - h) / 2
    for (row in 0 until h) System.arraycopy(rgb, ((y + row) * width + x) * 3, out, row * w * 3, w * 3)
    return out
}

/** Turns RGB frames and sound into an MP4 file with H.264 and AAC, using the phone's own coder. */
class VideoWriter(private val width: Int, private val height: Int, private val fps: Int) {
    private class Piece(val bytes: ByteArray, val time: Long, val flags: Int)
    private class Track(val format: MediaFormat, val pieces: List<Piece>)

    private val pieces = ArrayList<Piece>()
    private var format: MediaFormat? = null
    private var sound: Track? = null
    private var index = 0
    private val info = MediaCodec.BufferInfo()
    private val coder: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)

    init {
        val wanted = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, (width.toLong() * height * fps / 2).coerceIn(2_000_000, 24_000_000).toInt())
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        try {
            coder.configure(wanted, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            coder.start()
        } catch (e: Exception) {
            coder.release()
            throw IOException("The phone's video coder refused ${width}x$height.", e)
        }
    }

    fun frame(rgb: ByteArray) {
        while (true) {
            val at = coder.dequeueInputBuffer(20_000)
            drain(false)
            if (at < 0) continue
            val image = coder.getInputImage(at) ?: throw IOException("The phone's video coder gave no picture to fill.")
            fill(image, rgb)
            coder.queueInputBuffer(at, 0, width * height * 3 / 2, index * 1_000_000L / fps, 0)
            index++
            return
        }
    }

    /** RGB to BT.709 video levels; colour is averaged over two by two dots, as H.264 wants it. */
    private fun fill(image: Image, rgb: ByteArray) {
        val (y, u, v) = image.planes
        val line = ByteArray(width)
        val yRow = ByteBufferRow(y)
        for (row in 0 until height) {
            var i = row * width * 3
            for (x in 0 until width) {
                val r = rgb[i].toInt() and 255; val g = rgb[i + 1].toInt() and 255; val b = rgb[i + 2].toInt() and 255
                line[x] = ((11966 * r + 40254 * g + 4064 * b + 1081344) shr 16).toByte()
                i += 3
            }
            yRow.put(row, line, width)
        }
        val half = width / 2
        val us = ByteArray(half); val vs = ByteArray(half)
        val uRow = ByteBufferRow(u); val vRow = ByteBufferRow(v)
        for (row in 0 until height / 2) {
            var i = row * 2 * width * 3
            val down = width * 3
            for (x in 0 until half) {
                val r = (rgb[i].toInt() and 255) + (rgb[i + 3].toInt() and 255) + (rgb[i + down].toInt() and 255) + (rgb[i + down + 3].toInt() and 255)
                val g = (rgb[i + 1].toInt() and 255) + (rgb[i + 4].toInt() and 255) + (rgb[i + down + 1].toInt() and 255) + (rgb[i + down + 4].toInt() and 255)
                val b = (rgb[i + 2].toInt() and 255) + (rgb[i + 5].toInt() and 255) + (rgb[i + down + 2].toInt() and 255) + (rgb[i + down + 5].toInt() and 255)
                us[x] = ((-6596 * r - 22189 * g + 28785 * b + (128 shl 18) + (1 shl 17)) shr 18).toByte()
                vs[x] = ((28785 * r - 26145 * g - 2640 * b + (128 shl 18) + (1 shl 17)) shr 18).toByte()
                i += 6
            }
            uRow.put(row, us, half)
            vRow.put(row, vs, half)
        }
    }

    private class ByteBufferRow(plane: Image.Plane) {
        private val buffer: ByteBuffer = plane.buffer
        private val stride = plane.rowStride
        private val step = plane.pixelStride
        fun put(row: Int, line: ByteArray, count: Int) {
            val at = row * stride
            if (step == 1) {
                buffer.position(at)
                buffer.put(line, 0, count)
            } else for (x in 0 until count) buffer.put(at + x * step, line[x])
        }
    }

    private fun drain(toTheEnd: Boolean) {
        while (true) {
            val at = coder.dequeueOutputBuffer(info, if (toTheEnd) 100_000 else 0)
            when {
                at == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> format = coder.outputFormat
                at == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!toTheEnd) return
                at >= 0 -> {
                    keep(coder, at, info, pieces)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    private fun keep(from: MediaCodec, at: Int, info: MediaCodec.BufferInfo, into: MutableList<Piece>) {
        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
            val buffer = from.getOutputBuffer(at)!!
            buffer.position(info.offset)
            into += Piece(ByteArray(info.size).also(buffer::get), info.presentationTimeUs, info.flags)
        }
        from.releaseOutputBuffer(at, false)
    }

    fun sound(rate: Int, channels: Int, samples: FloatArray) {
        if (samples.isEmpty() || channels !in 1..2) return
        val coder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        try {
            coder.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, 96_000 * channels)
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            coder.start()
            val info = MediaCodec.BufferInfo()
            val out = ArrayList<Piece>()
            var format: MediaFormat? = null
            var at = 0
            var fed = false
            while (true) {
                if (!fed) {
                    val slot = coder.dequeueInputBuffer(10_000)
                    if (slot >= 0) {
                        val buffer = coder.getInputBuffer(slot)!!
                        val count = minOf(buffer.capacity() / 2 / channels * channels, samples.size - at)
                        buffer.order(java.nio.ByteOrder.nativeOrder())
                        for (i in 0 until count) buffer.putShort((samples[at + i].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                        fed = at + count >= samples.size
                        coder.queueInputBuffer(slot, 0, count * 2, at / channels * 1_000_000L / rate, if (fed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        at += count
                    }
                }
                val slot = coder.dequeueOutputBuffer(info, 10_000)
                if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format = coder.outputFormat
                if (slot >= 0) {
                    val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    keep(coder, slot, info, out)
                    if (end) break
                }
            }
            format?.let { sound = Track(it, out) }
        } finally {
            coder.release()
        }
    }

    fun finish(file: File) {
        while (true) {
            val at = coder.dequeueInputBuffer(20_000)
            if (at >= 0) {
                coder.queueInputBuffer(at, 0, 0, index * 1_000_000L / fps, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                break
            }
            drain(false)
        }
        drain(true)
        coder.release()
        val picture = Track(format ?: throw IOException("The phone's video coder gave nothing back."), pieces)
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val tracks = listOfNotNull(picture, sound).map { muxer.addTrack(it.format) to it }
            muxer.start()
            val info = MediaCodec.BufferInfo()
            for ((number, track) in tracks) for (piece in track.pieces) {
                info.set(0, piece.bytes.size, piece.time, piece.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
                muxer.writeSampleData(number, ByteBuffer.wrap(piece.bytes), info)
            }
            muxer.stop()
        } finally {
            muxer.release()
        }
    }

    fun drop() = coder.release()
}

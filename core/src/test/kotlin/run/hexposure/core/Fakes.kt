package run.hexposure.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Answers with fixed texts and remembers what was asked. */
class FakeHttp(private val answer: (String) -> Triple<Int, String, Map<String, String>>) : Http {
    val asked = ArrayList<String>()
    override fun get(url: String, headers: Map<String, String>): Reply {
        asked += url
        val (code, text, fields) = answer(url)
        return Reply(code, fields, ByteArrayInputStream(text.toByteArray()))
    }
}

/** A file server with ranges, whose connections can break after a number of bytes. */
class FileServer(private val data: ByteArray, var ranges: Boolean = true, var breakEvery: Int = Int.MAX_VALUE, var onRead: (Long) -> Unit = {}) : Http {
    @Volatile var sent = 0L
    override fun get(url: String, headers: Map<String, String>): Reply {
        val range = headers["Range"]?.removePrefix("bytes=")?.split('-')
        val from = if (ranges && range != null) range[0].toInt() else 0
        val to = if (ranges && range != null) range[1].toInt() else data.size - 1
        val body = object : InputStream() {
            var at = from
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (at > to) return -1
                if (at - from >= breakEvery) throw IOException("broken on purpose")
                val n = minOf(len, to - at + 1, 7000, breakEvery - (at - from))
                data.copyInto(b, off, at, at + n)
                at += n
                synchronized(this@FileServer) { sent += n }
                onRead(sent)
                return n
            }
        }
        val fields = mapOf("content-length" to "${to - from + 1}", "content-range" to "bytes $from-$to/${data.size}")
        return Reply(if (ranges && range != null) 206 else 200, fields, body)
    }
}

fun safetensors(vararg tensors: Triple<String, String, List<Long>>, notes: Map<String, String> = emptyMap()): ByteArray {
    val body = (listOfNotNull(
        notes.takeIf { it.isNotEmpty() }?.entries?.joinToString(",", "\"__metadata__\":{", "}") { "\"${it.key}\":\"${it.value}\"" },
    ) + tensors.map { (name, type, shape) -> "\"$name\":{\"dtype\":\"$type\",\"shape\":$shape,\"data_offsets\":[0,0]}" }).joinToString(",", "{", "}").toByteArray()
    return ByteBuffer.allocate(8 + body.size).order(ByteOrder.LITTLE_ENDIAN).putLong(body.size.toLong()).put(body).array()
}

fun gguf(architecture: String, vararg tensors: Triple<String, Int, List<Long>>): ByteArray {
    val out = ByteArrayOutputStream()
    fun int(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
    fun long(v: Long) = out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
    fun text(v: String) { long(v.toByteArray().size.toLong()); out.write(v.toByteArray()) }
    out.write("GGUF".toByteArray()); int(3); long(tensors.size.toLong()); long(2)
    text("general.architecture"); int(8); text(architecture)
    text("tokenizer.ggml.tokens"); int(9); int(8); long(3); text("a"); text("b"); text("ø")
    for ((name, type, shape) in tensors) {
        text(name); int(shape.size); shape.reversed().forEach { long(it) }; int(type); long(0)
    }
    return out.toByteArray()
}

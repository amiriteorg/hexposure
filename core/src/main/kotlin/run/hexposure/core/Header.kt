package run.hexposure.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What a model file says about itself at its start: names, number formats and shapes, without the numbers. */
data class Header(val tensors: List<Tensor>, val notes: Map<String, String>, val container: String) {
    data class Tensor(val name: String, val type: String, val shape: List<Long>)

    class NotAModel(message: String) : Exception(message)

    companion object {
        /** Large enough for the header of every file in the catalogue, small enough to read over the network. */
        const val LIMIT = 48 * 1024 * 1024

        fun read(input: InputStream): Header {
            val first = input.exactly(8)
            return if (first.decodeToString(0, 4) == "GGUF") gguf(input, first) else safetensors(input, first)
        }

        private fun safetensors(input: InputStream, first: ByteArray): Header {
            val length = ByteBuffer.wrap(first).order(ByteOrder.LITTLE_ENDIAN).long
            if (length < 2 || length > LIMIT) throw NotAModel("This is not a safetensors or GGUF file.")
            val text = input.exactly(length.toInt()).decodeToString()
            val root = try {
                Catalogue.json.parseToJsonElement(text).jsonObject
            } catch (e: Exception) {
                throw NotAModel("This is not a safetensors or GGUF file.")
            }
            val notes = (root["__metadata__"] as? JsonObject).orEmpty()
                .mapValues { (it.value as? JsonPrimitive)?.contentOrNull ?: it.value.toString() }
            val tensors = root.filterKeys { it != "__metadata__" }.map { (name, value) ->
                val entry = value.jsonObject
                Tensor(
                    name,
                    entry["dtype"]?.jsonPrimitive?.contentOrNull ?: "?",
                    (entry["shape"] as? JsonArray)?.jsonArray?.map { it.jsonPrimitive.long }.orEmpty(),
                )
            }
            return Header(tensors, notes, "safetensors")
        }

        private val ggufTypes = mapOf(
            0 to "F32", 1 to "F16", 2 to "Q4_0", 3 to "Q4_1", 6 to "Q5_0", 7 to "Q5_1", 8 to "Q8_0", 10 to "Q2_K",
            11 to "Q3_K", 12 to "Q4_K", 13 to "Q5_K", 14 to "Q6_K", 15 to "Q8_K", 24 to "I8", 25 to "I16", 26 to "I32",
            27 to "I64", 28 to "F64", 30 to "BF16", 39 to "MXFP4",
        )

        private fun gguf(input: InputStream, first: ByteArray): Header {
            val reader = Little(input, LIMIT.toLong())
            val version = ByteBuffer.wrap(first, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (version !in 2..3) throw NotAModel("GGUF version $version is not supported.")
            val tensorCount = reader.long()
            val noteCount = reader.long()
            if (tensorCount !in 0..200_000 || noteCount !in 0..100_000) throw NotAModel("The GGUF header is damaged.")
            val notes = HashMap<String, String>()
            repeat(noteCount.toInt()) {
                val key = reader.text()
                reader.value(reader.int())?.let { notes[key] = it }
            }
            val tensors = List(tensorCount.toInt()) {
                val name = reader.text()
                val dimensions = reader.int()
                if (dimensions !in 0..8) throw NotAModel("The GGUF header is damaged.")
                // GGUF lists the fastest changing side first; safetensors lists it last. Keep the latter order.
                val shape = List(dimensions) { reader.long() }.reversed()
                val type = reader.int()
                reader.long()
                Tensor(name, ggufTypes[type] ?: "type $type", shape)
            }
            return Header(tensors, notes, "gguf")
        }

        private fun InputStream.exactly(count: Int): ByteArray {
            val out = ByteArray(count)
            var at = 0
            while (at < count) {
                val n = read(out, at, count - at)
                if (n < 0) throw EOFException("The file ends too early.")
                at += n
            }
            return out
        }

        private class Little(private val input: InputStream, private var left: Long) {
            private fun bytes(count: Int): ByteBuffer {
                left -= count
                if (count < 0 || left < 0) throw NotAModel("The GGUF header is too large or damaged.")
                return ByteBuffer.wrap(input.exactly(count)).order(ByteOrder.LITTLE_ENDIAN)
            }

            fun int(): Int = bytes(4).int
            fun long(): Long = bytes(8).long
            fun text(): String {
                val length = long()
                if (length !in 0..LIMIT) throw NotAModel("The GGUF header is damaged.")
                return bytes(length.toInt()).array().decodeToString()
            }

            /** Reads one value. Lists are skipped: they hold word lists that nobody needs here. */
            fun value(type: Int): String? = when (type) {
                0, 1, 7 -> bytes(1).get().toString()
                2, 3 -> bytes(2).short.toString()
                4, 5 -> int().toString()
                6 -> bytes(4).float.toString()
                8 -> text()
                9 -> {
                    val item = int()
                    val count = long()
                    if (count !in 0..LIMIT) throw NotAModel("The GGUF header is damaged.")
                    val size = when (item) { 0, 1, 7 -> 1; 2, 3 -> 2; 4, 5, 6 -> 4; 10, 11, 12 -> 8; else -> 0 }
                    if (size > 0) bytes(Math.multiplyExact(count.toInt(), size)) else repeat(count.toInt()) { value(item) }
                    null
                }
                10, 11 -> long().toString()
                12 -> bytes(8).double.toString()
                else -> throw NotAModel("The GGUF header has an unknown kind of value.")
            }
        }
    }
}

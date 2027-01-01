package run.hexposure.core

/** Wan 2.2 draws with two models, one after the other. LoRAs for it come in pairs, and only their names say which half they are for. */
enum class Half {
    HIGH, LOW;

    companion object {
        private val camel = Regex("(?<=[a-z0-9])(?=[A-Z])")
        private val others = Regex("(high|low)[ _-]?(poly|res|light|angle|detail|quality|speed|contrast|key|heel|cut)")
        private val high = Regex("(?<![a-z])(high|hight|hn|h)(?![a-z])|high[ _-]?noise")
        private val low = Regex("(?<![a-z])(low|ln|l)(?![a-z])|low[ _-]?noise")

        /** Reads names such as "pan_high_noise", "Pan-HN-v2", "panHigh" and "pan-l-e8". Null when it is for both, or unclear. */
        fun of(file: String): Half? {
            val name = file.substringAfterLast('/').removeSuffix(".safetensors").replace(camel, " ").lowercase().replace(others, "")
            val first = high in name
            return if (first == (low in name)) null else if (first) HIGH else LOW
        }

        /** The other half of the same LoRA. A page can have several versions, so it is the one with the most similar name. */
        fun <T> twin(one: T, all: List<T>, name: (T) -> String): T? {
            val half = of(name(one)) ?: return null
            return all.filter { it != one && of(name(it)).let { h -> h != null && h != half } }.minByOrNull { distance(name(one), name(it)) }
        }

        /** How many letters have to change to get from one name to the other. */
        private fun distance(a: String, b: String): Int {
            var row = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val next = IntArray(b.length + 1)
                next[0] = i
                for (j in 1..b.length) next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                row = next
            }
            return row[b.length]
        }
    }
}

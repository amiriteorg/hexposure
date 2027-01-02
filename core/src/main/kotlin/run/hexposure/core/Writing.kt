package run.hexposure.core

import kotlin.math.abs
import kotlin.math.min

/**
 * Around the small language model on the phone: what it is told about a wish, and what is done with its answer.
 * A computer does the same in station/writer.py. Both are checked with the same examples, writing.json.
 */
object Writing {
    /** What is known about a model or a LoRA. */
    data class Known(val title: String, val words: List<String> = emptyList(), val tags: List<String> = emptyList(), val about: String = "", val examples: List<String> = emptyList())

    /** The words that the site lists for a file count for more than those in the text of its page. */
    fun known(item: Installed): Known = item.lore.let { Known(item.title, Lore.tidy(item.triggers).ifEmpty { it?.words.orEmpty() }, it?.tags.orEmpty(), it?.about.orEmpty(), it?.examples.orEmpty()) }

    private val LISTS = setOf("tags", "pony", "sdxl")
    private val PICTURES = setOf("ltx", "wan")
    private val MOST = mapOf("tags" to 700, "pony" to 800, "sdxl" to 500, "edit-video" to 1600, "edit-picture" to 900, "ltx" to 2400, "ltx-picture" to 2400)
    private val LONG = mapOf("tags" to 180, "pony" to 200, "sdxl" to 220, "edit-picture" to 220, "edit-video" to 400, "picture" to 420, "wan" to 420, "wan-picture" to 360, "ltx" to 650, "ltx-picture" to 500)
    private val GOOD = mapOf("tags" to "masterpiece, best quality", "pony" to "score_9, score_8_up, score_7_up, score_6_up, score_5_up, score_4_up")
    private val AGAINST = mapOf("outdoors" to listOf("simple background", "white background", "grey background", "black background"), "night" to listOf("day", "daylight", "sunlight"))
    private const val WEAK = 0.2
    private val TALK = Regex("^(i('m| am) (sorry|unable|not able)|i (can('|no)t|won't)|as an ai|sorry|unfortunately)", RegexOption.IGNORE_CASE)
    private val LABEL = Regex("^\\W*(here('s| is)[^:\\n]{0,80}|(final |rewritten |enhanced |video |image |edit(ing)? )*(prompt|description|caption|instruction|output))\\W*:\\W*", RegexOption.IGNORE_CASE)
    private val QUOTED = Regex("\"([^\"\\n]{1,200})\"|“([^”\\n]{1,200})”")
    private val STUCK = Regex("(?<![\\p{L}\\p{N}_])((?:[\\p{L}\\p{N}_'’-]+[\\s,.;]+){1,12}?)\\1{3}", RegexOption.IGNORE_CASE)
    private val WORD = Regex("[\\p{L}\\p{N}_\\p{M}]+")

    /** The kind of text that a model reads. SDXL has children that read very different things, and their names say whose they are. */
    fun guide(name: String?, model: Installed?, start: Boolean): String {
        var guide = name ?: "picture"
        if (guide == "sdxl" && model != null) {
            val known = listOfNotNull(model.base, model.title, model.file).joinToString(" ").lowercase()
            guide = if ("pony" in known) "pony" else if (Regex("illustri|noob|anim|wai").containsMatchIn(known)) "tags" else "sdxl"
        }
        return if (start && guide in PICTURES) "$guide-picture" else guide
    }

    /** Somebody who writes this much knows what they want. */
    fun long(wish: String, guide: String): Boolean = wish.length > LONG.getValue(guide)

    /** LoRAs that are nearly off would still fill the text with their own things. */
    fun strong(loras: List<Pair<Known, Double>>) = loras.filter { abs(it.second) >= WEAK }

    fun user(wish: String, loras: List<Pair<Known, Double>> = emptyList(), seconds: Double? = null, shape: String? = null, pictures: String = "", model: Known? = null): String = buildList {
        if (model != null) {
            add("MODEL: ${model.title}")
            if (model.words.isNotEmpty()) add("  Words it knows: " + model.words.take(6).joinToString(" | "))
            if (model.about.isNotEmpty()) add("  Its page says: " + model.about)
        }
        add("WISH: ${wish.trim()}")
        if (seconds != null && seconds > 0) add("LENGTH: ${number(seconds)} seconds")
        if (!shape.isNullOrEmpty()) add("SHAPE: $shape")
        if (pictures.isNotEmpty()) add("PICTURES: $pictures")
        loras.forEachIndexed { i, (know, weight) ->
            add("ADD-ON ${i + 1}: ${know.title}, strength ${number(weight)}")
            if (know.words.isNotEmpty()) add("  Words that start it: " + know.words.take(12).joinToString(" | "))
            if (know.tags.isNotEmpty()) add("  It is about: " + know.tags.take(8).joinToString(", "))
            if (know.about.isNotEmpty()) add("  Its page says: " + know.about)
            for (example in know.examples.take(2)) add("  Somebody wrote for it: $example")
        }
        if (loras.isNotEmpty()) add("Now write for this, and for nothing else: ${wish.trim()}")
    }.joinToString("\n")

    /** What the small model is asked, in the form that it learned. The head stays the same while somebody types. */
    data class Question(val head: String, val tail: String)

    fun write(guide: String, user: String) = Question("${START}system\nWrite for $guide.$END\n${START}user\n", user + TURN)

    fun goOn(guide: String, wish: String, loras: List<Pair<Known, Double>>, model: Known?): Question {
        val about = if (loras.isEmpty()) "" else user("", loras, model = model).lines().filter { line -> ABOUT.any { line.startsWith(it) } }.joinToString("\n") + "\n"
        return Question("${START}system\nGo on with the wish for $guide.$END\n${START}user\n$about", "WISH: ${wish.trimStart()}$TURN")
    }

    private const val START = "<|im_start|>"
    private const val END = "<|im_end|>"
    private const val TURN = "$END\n${START}assistant\n<think>\n\n</think>\n\n"
    private val ABOUT = listOf("MODEL:", "ADD-ON", "  Words that start it", "  It is about")

    /** What may go to the drawing model, whatever the language model wrote. Without a usable text it is the wish itself. */
    fun finish(said: String, plain: String, loras: List<Pair<Known, Double>> = emptyList(), guide: String = "picture"): String {
        val wish = plain.trim()
        val listed = guide in LISTS
        var text = whole(clean(said, listed))
        if (text.length < min(12, wish.length) || TALK.find(text) != null) text = wish
        if (listed) text = agree(text, wish)
        val lost = QUOTED.findAll(wish).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.any { it.lowercase() !in text.lowercase() }
        if (lost) text = wish.trimEnd('.') + (if (listed) ", " else ". ") + text
        text = start(cut(text, MOST[guide] ?: 1800), loras, guide)
        val good = GOOD[guide] ?: return text
        return if (has(text, good.substringBefore(", "))) text else "$good, $text"
    }

    fun clean(said: String, listed: Boolean = false): String {
        var text = said.replace(Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL), "").trim()
        Regex("```\\w*\\n(.*?)```", RegexOption.DOT_MATCHES_ALL).find(text)?.let { text = it.groupValues[1].trim() }
        text = LABEL.replaceFirst(text, "")
        text = text.replace(Regex("<lora:[^>]*>"), "").replace(Regex("[*_#`]{2,}"), "")
        if (listed) text = text.trim().replace(Regex("(?<=[^\\s,])[ \\t]*\\n\\s*"), ", ")
        text = text.replace(Regex("\\s+"), " ").trim()
        val ends = if (text.length > 1) text.first() to text.last() else null
        if (ends in listOf('"' to '"', '“' to '”', '\'' to '\'') && text.count { it == text.first() } <= 2) text = text.substring(1, text.length - 1).trim()
        return text
    }

    /** Small models can get stuck and say the same few words without end. What stands before that is kept, to the end of its last sentence or tag. */
    fun whole(text: String): String {
        val before = text.take((STUCK.find(text) ?: return text).range.first)
        return before.take(maxOf(before.lastIndexOf(". ") + 1, before.lastIndexOf(", "), 0)).trimEnd(' ', ',')
    }

    /** A list without doubles, and without parts that say the opposite of another one. What the wish itself says always stays. */
    fun agree(text: String, wish: String): String {
        val parts = text.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val low = parts.map { it.lowercase() }.toSet()
        val out = AGAINST.filterKeys { it in low }.values.flatten().filterNot { has(wish, it) }.toSet()
        return parts.filterNot { it.lowercase() in out }.joinToString(", ")
    }

    /** At the end of a sentence or a tag, because half of one says something else. */
    fun cut(text: String, most: Int): String {
        if (text.length <= most) return text
        val short = text.take(most)
        val end = maxOf(short.lastIndexOf(". ") + 1, short.lastIndexOf(", "))
        return short.take(if (end > most / 2) end else short.lastIndexOf(' ')).trimEnd(' ', ',')
    }

    /** Each LoRA with words that start it needs one of them. They often name different looks, so one is enough, and it is the first. */
    fun start(text: String, loras: List<Pair<Known, Double>>, guide: String = "picture"): String {
        val missing = loras.filter { (know, weight) -> weight > 0 && know.words.isNotEmpty() && know.words.none { has(text, it.substringBefore(',')) } }.map { it.first.words[0].substringBefore(',').trim() }
        if (missing.isEmpty()) return text
        return missing.joinToString(", ") + (if (guide in LISTS) ", " else ". ") + text
    }

    /** Whether the words are there, whatever the case and the spaces. */
    fun has(text: String, words: String): Boolean {
        fun flat(t: String) = WORD.findAll(t.lowercase()).joinToString(" ") { it.value }
        val wanted = flat(words)
        return wanted.isNotEmpty() && " $wanted " in " ${flat(text)} "
    }

    /** A guess at how a wish goes on that is worth showing: not too long, one line, and no repetition of what is there. */
    fun guess(said: String, wish: String): String? {
        val one = said.lineSequence().first().trimEnd()
        if (one.none { it.isLetterOrDigit() }) return null
        val fresh = one.first().isWhitespace()
        var words = one.trim().split(Regex("\\s+")).take(7)
        // Small models like to say things twice. It ends before the first two words that stand in the wish already.
        val old = pairs(wish.split(' ', '\n')).toSet()
        val start = if (fresh) 0 else 1  // The first one is only the end of a word.
        val twice = pairs(words.drop(start)).indexOfFirst { it in old }
        if (twice >= 0) words = words.take(start + twice)
        while (words.size > start && words.last().lowercase().trim(',') in SMALL) words = words.dropLast(1)
        val text = words.joinToString(" ").trimEnd(',')
        if (text.none { it.isLetterOrDigit() } || fresh && has(wish, text)) return null
        return if (fresh && !wish.endsWith(" ")) " $text" else text
    }

    private fun pairs(words: List<String>) = words.map { it.lowercase().trim(',', '.', ';') }.filter { it.isNotEmpty() }.zipWithNext()

    /** Words that only make sense with what follows them. */
    private val SMALL = setOf("and", "or", "with", "a", "an", "the", "of", "in", "on", "at", "to", "by", "from", "into", "under", "over", "is", "are", "her", "his", "its", "their", "while", "that", "og", "med", "en", "et", "i", "på", "af")

    /** As Python writes it with :g, for numbers that can stand in a wish. */
    private fun number(value: Double): String = java.math.BigDecimal(value).round(java.math.MathContext(6)).stripTrailingZeros().toPlainString()
}

package run.hexposure.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * What is known about a LoRA: the words that start it, what its maker writes about it, and how others describe pictures for it.
 * It is text from strangers. The writing model gets it as information, cut short, and nothing of it is ever run.
 */
@Serializable
data class Lore(val words: List<String> = emptyList(), val tags: List<String> = emptyList(), val about: String = "", val examples: List<String> = emptyList(), val way: Int = 0) {
    companion object {
        /** Goes up when a page is read in another way. What was written down before is asked for again then. */
        const val WAY = 1
        private const val ABOUT = 700
        private const val EXAMPLE = 400
        // Makers write <sks> and mean exactly that. Only these are parts of a web page.
        private const val PARTS = "a|abbr|b|big|blockquote|br|button|center|code|dd|details|div|dl|dt|em|figcaption|figure|font|footer|gallery|h[1-6]|head|header|hr|html|i|iframe|img|input|ins|kbd|label|li|link|lora|main|mark|meta|nav|ol|p|picture|pre|s|section|small|source|span|strike|strong|style|sub|summary|sup|svg|path|table|tbody|td|tfoot|th|thead|tr|u|ul|video"
        private val ANY = RegexOption.IGNORE_CASE
        private val LINES = RegexOption.MULTILINE
        private val OVER = RegexOption.DOT_MATCHES_ALL
        private val PART = Regex("</?($PARTS)(\\s[^>]*|:[^>]*)?/?>", ANY)
        private val LEFT = Regex("<(script|style)\\b.*?</\\1>|<!--.*?-->|!\\[[^\\]]*\\]\\([^)]*\\)", setOf(ANY, OVER))
        private val BLOCK = Regex("```\\w*\\n?(.*?)```", OVER)
        // The part of a page that says how to write for it, and what in a page is a program and not a text.
        private val HOW = Regex("^(?!.*(negative|enhance)).{0,40}(prompt|trigger|how to (use|write)|usage|instruction).{0,60}$", setOf(ANY, LINES))
        private val PROGRAM = Regex("\\b(import|pip|def|class|return|git|wget|curl|huggingface-cli|hf download|python|torch|npm)\\b|[{};=]|\\\\$", LINES)
        // "Trigger word: `inkdraw`", and a made-up word between angle brackets that the examples repeat.
        private val CALLED = Regex("trigger(?:ed|ing|s)?\\b[^\\n`\"“]{0,60}[`\"“]([^`\"”\\n]{2,80})[`\"”]|[`\"“]([^`\"”\\n]{2,80})[`\"”][^\\n`\"“.]{0,40}\\btrigger", ANY)
        private val TOKEN = Regex("<(?!/)[a-z]{2,12}>", ANY)
        private val LINK = Regex("\\[([^\\]]*)\\]\\([^)]*\\)")
        private val MARKS = Regex("https?://\\S+|^[\\s|:-]+$|[#*|`\\u2500-\\u257f\\u25a0-\\u25ff]+|^\\s*>+", LINES)
        private val SIGN = Regex("&(#x?[0-9a-fA-F]{1,6}|[a-z]{2,6});")
        private val SIGNS = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "ndash" to "–", "mdash" to "—", "hellip" to "…", "rsquo" to "’", "lsquo" to "‘", "ldquo" to "“", "rdquo" to "”")
        private val SPACE = Regex("\\s+")
        private val FRONT = Regex("\\A---\\n.*?\\n---\\n", OVER)

        /** Asks the site that the file came from, and no other. Null when it came another way. */
        fun ask(http: Http, item: Installed): Lore? {
            val site = Site.entries.firstOrNull { item.page.orEmpty().startsWith(it.home + "/") } ?: return null
            val sha = item.sha256?.takeIf { it.length == 64 && it.all(Char::isLetterOrDigit) }
            return when {
                site == Site.HUGGING_FACE -> huggingFace(http, item.page!!.removePrefix(site.home + "/").split('/').take(2).joinToString("/"), item.file.substringAfterLast('/'))
                sha != null -> civitai(http, site, sha)
                else -> null
            }
        }

        private fun civitai(http: Http, site: Site, sha: String): Lore {
            val version = try { http.json("${site.home}/api/v1/model-versions/by-hash/$sha", site).first.obj() } catch (e: SiteError) { if (e.code == 404) null else throw e } ?: return Lore(way = WAY)
            val words = tidy(version["trainedWords"].list().mapNotNull { it.text() })
            val model = version["modelId"].whole()?.let { http.json("${site.home}/api/v1/models/$it", site).first.obj() } ?: return Lore(words, way = WAY)
            if (model["nsfw"].yes()) return Lore(words, way = WAY)  // Of pages for adults only the words.
            // Only from pictures that the site marks as fit for everybody.
            val examples = version["images"].list().mapNotNull { it.obj() }.filter { it["nsfwLevel"].whole() == 1L && !it["minor"].yes() && !it["poi"].yes() }.mapNotNull { it["meta"].obj()?.get("prompt").text() }
            return Lore(
                words, model["tags"].list().mapNotNull { it.text() }.take(8), plain("${version["description"].text().orEmpty()} ${model["description"].text().orEmpty()}", ABOUT),
                examples.filter { it.isNotBlank() }.take(3).map { plain(it, EXAMPLE) }, WAY,
            )
        }

        private fun huggingFace(http: Http, repo: String, name: String): Lore {
            val about = http.json("${Site.HUGGING_FACE.home}/api/models/$repo", Site.HUGGING_FACE).first.obj() ?: JsonObject(emptyMap())
            val card = about["cardData"].obj() ?: JsonObject(emptyMap())
            var text = http.get("${Site.HUGGING_FACE.home}/$repo/raw/main/README.md", emptyMap()).use { if (it.code == 200) it.text(1 shl 20) else "" }.replaceFirst(FRONT, "")
            // A page can hold many LoRAs. What stands around the file's own name is about this one. The app puts a mark behind that name.
            val at = text.indexOf(name.substringBeforeLast('.').replace(Regex("-[0-9a-f]{8}$"), ""))
            if (at > 1500) text = text.drop(at - 300)
            val words = tidy(card["instance_prompt"].text()?.takeIf { it.isNotBlank() }?.let(::listOf) ?: called(text))
            if (about["tags"].list().any { it.text() == "not-for-all-audiences" }) return Lore(words, way = WAY)
            return Lore(
                words, card["tags"].list().mapNotNull { it.text() }.filter { it.length < 30 }.take(8), plain(text, ABOUT),
                card["widget"].list().mapNotNull { it.obj()?.get("text").text() }.filter { it.isNotBlank() }.take(3).map { plain(it, EXAMPLE) }, WAY,
            )
        }

        /** A page without its marks, pictures and addresses. What it says about writing for it comes first when there isn't room for everything. */
        fun plain(page: String, most: Int): String {
            // A form for the text often stands in such a block, and so do programs.
            val text = page.replace(LEFT, " ").replace(BLOCK) { if (PROGRAM.containsMatchIn(it.groupValues[1])) " " else "\n${it.groupValues[1].take(400)}\n" }
            fun short(part: String) = bare(part).trim().replace(SPACE, " ")
            val whole = short(text)
            val how = HOW.find(text)
            if (whole.length <= most || how == null) return ended(whole, most)
            return "${ended(short(text.take(how.range.first)), most * 2 / 5)} … ${ended(short(text.drop(how.range.first)), most * 3 / 5)}".trim(' ', '…')
        }

        /** The words that start it, from a page that only says so in a sentence. */
        fun called(text: String): List<String> {
            val tokens = TOKEN.findAll(text).map { it.value }.filterNot { PART.matches(it) }.groupingBy { it }.eachCount()
            val found = CALLED.findAll(text).map { m -> m.groupValues.drop(1).first { it.isNotEmpty() }.trim() }.take(3).toList()
            return listOfNotNull(tokens.entries.maxByOrNull { it.value }?.takeIf { it.value > 1 }?.key) + found.filterNot { TOKEN.containsMatchIn(it) }
        }

        /** Sites list words in many ways: each alone, all in one line, or with a weight and the name of the file. */
        fun tidy(words: List<String>): List<String> = words
            .map { it.replace(Regex("<lora:[^>]*>|[()]|:\\d+(\\.\\d+)?"), "").replace(PART, "").trim(' ', ',', '.') }
            .filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.take(12).map { it.take(160) }

        private fun bare(text: String) = text.replace(LINK, "$1").replace(PART, " ").replace(SIGN) { m ->
            val name = m.groupValues[1]
            val code = if (!name.startsWith('#')) null else if (name[1] == 'x') name.drop(2).toIntOrNull(16) else name.drop(1).toIntOrNull()
            if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else SIGNS[name] ?: m.value
        }.replace(MARKS, " ")

        private fun ended(text: String, most: Int) = if (text.length <= most) text else text.take(most).substringBeforeLast(' ')
    }
}

package run.hexposure.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

@Serializable
enum class Site(val title: String, val home: String) {
    HUGGING_FACE("Hugging Face", "https://huggingface.co"),
    CIVITAI("Civitai", "https://civitai.com"),
    CIVITAI_RED("Civitai Red", "https://civitai.red");

    fun explain(code: Int): String = when (code) {
        401 -> if (this == HUGGING_FACE) "Hugging Face wants your access token for this. Add it in Settings." else "$title wants your key for this. Add it in Settings."
        403 -> if (this == HUGGING_FACE) "Open this model's page on Hugging Face and agree to its terms first, then try again." else "$title doesn't give you this file."
        404 -> "$title doesn't have this any more."
        429 -> "$title asks you to wait a few minutes."
        in 500..599 -> "$title has a problem right now. Try again later."
        else -> "$title answered with error $code."
    }
}

/** Something found on a hub, in the same form for every site. */
@Serializable
data class Find(
    val site: Site,
    val id: String,
    val title: String,
    val author: String? = null,
    val kind: Kind,
    val family: String? = null,
    val base: String? = null,
    val page: String,
    val picture: String? = null,
    val downloads: Long = 0,
    val likes: Long = 0,
    val adult: Boolean = false,
    val gated: Boolean = false,
    val triggers: List<String> = emptyList(),
    val licence: String? = null,
    val files: List<FindFile> = emptyList(),
)

@Serializable
data class FindFile(
    val name: String,
    val url: String,
    val size: Long = 0,
    val sha256: String? = null,
    val version: String? = null,
    val base: String? = null,
    val family: String? = null,
    val triggers: List<String> = emptyList(),
    val format: String? = null,
) {
    /** Older formats can hold a program that runs when they are opened, so only these two are allowed. */
    val safe: Boolean get() = name.endsWith(".safetensors", true) || name.endsWith(".gguf", true)
}

data class Page(val finds: List<Find>, val next: String?)

/** What to look for. An empty text lists the most downloaded. */
data class Search(val text: String = "", val kind: Kind = Kind.LORA, val family: Family? = null, val adult: Boolean = false)

interface Hub {
    /** `next` is the address from the last page's `Page.next`. */
    fun search(search: Search, next: String? = null): Page
    /** Fills in the files with their sizes, where the search didn't bring them. */
    fun open(find: Find): Find
}

internal fun JsonElement?.obj(): JsonObject? = this as? JsonObject
internal fun JsonElement?.list(): List<JsonElement> = (this as? JsonArray).orEmpty()
internal fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.contentOrNull
internal fun JsonElement?.whole(): Long? = (this as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }
internal fun JsonElement?.yes(): Boolean = (this as? JsonPrimitive)?.booleanOrNull ?: false

class HuggingFace(private val http: Http, private val catalogue: Catalogue) : Hub {
    override fun search(search: Search, next: String?): Page {
        val filter = when {
            // Without the second tag, ControlNets come first.
            search.family != null && search.kind == Kind.LORA -> "base_model:adapter:${search.family.hub.first()},lora"
            search.family != null -> "base_model:" + search.family.hub.first()
            search.kind == Kind.LORA -> "lora"
            else -> null
        }
        val fields = listOf("cardData", "widgetData", "gated", "downloads", "likes", "tags", "sha").joinToString("") { "&expand%5B%5D=$it" }
        val url = next?.takeIf { it.startsWith("$HOME/api/") } ?: ("$HOME/api/models?" + query(
            "search" to search.text.trim().ifEmpty { null },
            "filter" to filter,
            "pipeline_tag" to if (filter == null && search.text.isBlank()) "text-to-image" else null,
            "sort" to "downloads", "limit" to "30",
        ) + fields)
        val (body, reply) = http.json(url, Site.HUGGING_FACE)
        val finds = body.list().mapNotNull { it.obj() }.map { read(it, search.kind) }.filter { (search.adult || !it.adult) && (search.kind != Kind.LORA || OTHERS.none { o -> it.id.contains(o, true) }) }
        val link = reply.header("link")?.let { Regex("<([^>]+)>;\\s*rel=\"next\"").find(it)?.groupValues?.get(1) }
        return Page(finds, link)
    }

    override fun open(find: Find): Find {
        val (info, _) = http.json("$HOME/api/models/${find.id}?" + query() + "expand%5B%5D=sha&expand%5B%5D=gated", Site.HUGGING_FACE)
        val rev = info.obj()?.get("sha").text() ?: "main"
        val files = ArrayList<FindFile>()
        var url: String? = "$HOME/api/models/${find.id}/tree/$rev?recursive=true"
        while (url != null && files.size < 2000) {
            val (body, reply) = http.json(url, Site.HUGGING_FACE)
            for (entry in body.list().mapNotNull { it.obj() }) {
                val path = entry["path"].text() ?: continue
                val file = FindFile(
                    path.substringAfterLast('/'), fileUrl(find.id, path, rev), entry["size"].whole() ?: 0,
                    entry["lfs"].obj()?.get("oid").text()?.takeIf { it.length == 64 },
                    version = path.substringBeforeLast('/', "").ifEmpty { null }, family = find.family, triggers = find.triggers,
                )
                if (entry["type"].text() == "file" && file.safe) files += file
            }
            url = reply.header("link")?.let { Regex("<([^>]+)>;\\s*rel=\"next\"").find(it)?.groupValues?.get(1) }
        }
        return find.copy(files = files.sortedBy { it.size })
    }

    /** Reads one repository by name, for links that people paste. */
    fun byName(repo: String): Find {
        val fields = listOf("cardData", "widgetData", "gated", "downloads", "likes", "tags").joinToString("&") { "expand%5B%5D=$it" }
        val (body, _) = http.json("$HOME/api/models/$repo?$fields", Site.HUGGING_FACE)
        return open(read(body.obj() ?: throw SiteError(404, Site.HUGGING_FACE.explain(404)), Kind.MODEL))
    }

    private fun read(model: JsonObject, wanted: Kind): Find {
        val id = model["id"].text().orEmpty()
        val tags = model["tags"].list().mapNotNull { it.text() }
        val card = model["cardData"].obj()
        val lora = tags.any { it.equals("lora", true) || it.startsWith("base_model:adapter:") }
        val picture = (model["widgetData"].list() + card?.get("widget").list())
            .firstNotNullOfOrNull { it.obj()?.get("output").obj()?.get("url").text() }
            ?: card?.get("thumbnail").text()
        return Find(
            site = Site.HUGGING_FACE, id = id, title = id.substringAfter('/').replace('_', ' '), author = id.substringBefore('/'),
            kind = if (lora) Kind.LORA else if (wanted == Kind.LORA) Kind.LORA else wanted,
            family = catalogue.byHubTags(tags)?.id,
            base = tags.firstOrNull { it.startsWith("base_model:") }?.substringAfterLast(':'),
            page = "$HOME/$id",
            picture = picture?.let { if (it.startsWith("http")) it else "$HOME/$id/resolve/main/" + it.removePrefix("./") }
                ?.takeIf { url -> listOf(".png", ".jpg", ".jpeg", ".webp").any { url.substringBefore('?').endsWith(it, true) } },
            downloads = model["downloads"].whole() ?: 0, likes = model["likes"].whole() ?: 0,
            adult = tags.any { it == "not-for-all-audiences" },
            gated = model["gated"].text().let { it != null && it != "false" },
            triggers = listOfNotNull(card?.get("instance_prompt").text()?.takeIf { it.isNotBlank() }),
            licence = card?.get("license_name").text() ?: card?.get("license").text(),
        )
    }

    companion object {
        private const val HOME = "https://huggingface.co"
        /** People mark these as LoRAs too, but they need a pose, a depth picture or another video beside the words. */
        private val OTHERS = listOf("controlnet", "ic-lora")
        fun fileUrl(repo: String, path: String, rev: String = "main"): String =
            "$HOME/$repo/resolve/$rev/" + path.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
    }
}

/** civitai.com holds what everybody may see, civitai.red everything for adults. Both speak the same language. */
class Civitai(private val http: Http, private val catalogue: Catalogue, private val site: Site) : Hub {
    private val home = site.home

    override fun search(search: Search, next: String?): Page {
        // Without a name to filter by, the site would answer with files for every other model.
        if (search.family != null && search.family.civitai.isEmpty()) return Page(emptyList(), null)
        val types = when (search.kind) {
            Kind.LORA -> listOf("LORA", "LoCon", "DoRA")
            Kind.UPSCALER -> listOf("Upscaler")
            Kind.PART -> listOf("VAE")
            else -> listOf("Checkpoint")
        }
        val adult = search.adult && site == Site.CIVITAI_RED
        val text = search.text.trim()
        val url = next?.takeIf { it.startsWith("$home/api/") } ?: ("$home/api/v1/models?" + query(
            "limit" to "30", "query" to text.ifEmpty { null },
            // The site's text search has its own order; asking for both gives an error.
            "sort" to if (text.isEmpty()) "Most Downloaded" else null,
            "period" to if (text.isEmpty()) "Month" else null,
            "nsfw" to adult.toString(),
        ) + types.joinToString("") { "&types=$it" } + search.family?.civitai.orEmpty().joinToString("") { "&" + query("baseModels" to it) })
        val (body, _) = http.json(url, site)
        val finds = body.obj()?.get("items").list().mapNotNull { it.obj() }.mapNotNull { read(it, adult) }
        return Page(finds, body.obj()?.get("metadata").obj()?.get("nextPage").text())
    }

    override fun open(find: Find): Find = if (find.files.isNotEmpty()) find else byId(find.id)

    fun byId(id: String): Find {
        val (body, _) = http.json("$home/api/v1/models/$id", site)
        return body.obj()?.let { read(it, true) } ?: throw SiteError(404, site.explain(404))
    }

    private fun read(model: JsonObject, adult: Boolean): Find? {
        val id = model["id"].text() ?: return null
        // Never show anything the site itself marks as showing children or a real person in an adult setting.
        val mature = model["nsfw"].yes()
        if (mature && (model["minor"].yes() || model["poi"].yes())) return null
        if (mature && !adult) return null
        val versions = model["modelVersions"].list().mapNotNull { it.obj() }
        val files = versions.flatMap { version ->
            val base = version["baseModel"].text()
            val triggers = version["trainedWords"].list().mapNotNull { it.text()?.trim()?.trimEnd(',') }.filter { it.isNotEmpty() }
            val all = version["files"].list().mapNotNull { it.obj() }
            all.mapNotNull { file ->
                val name = file["name"].text() ?: return@mapNotNull null
                val listed = file["downloadUrl"].text() ?: return@mapNotNull null
                // The site lists one address for several files of a kind, and then sends the first. It knows each by its number too.
                val number = file["id"].whole()?.takeIf { all.count { it["type"] == file["type"] } > 1 }
                val url = if (number == null) listed else listed.substringBefore('?') + "?fileId=$number"
                if (file["virusScanResult"].text() == "Danger" || file["pickleScanResult"].text() == "Danger") return@mapNotNull null
                if (!url.startsWith("https://civitai.com/") && !url.startsWith("https://civitai.red/")) return@mapNotNull null
                FindFile(
                    name, url, ((file["sizeKB"] as? JsonPrimitive)?.doubleOrNull?.times(1024))?.toLong() ?: 0,
                    file["hashes"].obj()?.get("SHA256").text()?.lowercase()?.takeIf { it.length == 64 },
                    version["name"].text(), base, catalogue.byCivitaiBase(base)?.id, triggers,
                    file["metadata"].obj()?.get("fp").text(),
                ).takeIf { it.safe }
            }
        }
        if (files.isEmpty()) return null
        val pictures = versions.flatMap { it["images"].list().mapNotNull { i -> i.obj() } }
        val picture = pictures.firstOrNull { p ->
            val level = p["nsfwLevel"].whole() ?: 0
            !p["minor"].yes() && (if (adult) true else level <= 1)
        }?.get("url").text()
        val first = files.first()
        return Find(
            site = site, id = id, title = model["name"].text().orEmpty(), author = model["creator"].obj()?.get("username").text(),
            kind = when (model["type"].text()) {
                "Checkpoint" -> Kind.MODEL
                "LORA", "LoCon", "DoRA" -> Kind.LORA
                "Upscaler" -> Kind.UPSCALER
                "VAE" -> Kind.PART
                else -> Kind.OTHER
            },
            family = first.family, base = first.base, page = "$home/models/$id", picture = picture?.let(::small),
            downloads = model["stats"].obj()?.get("downloadCount").whole() ?: 0,
            likes = model["stats"].obj()?.get("thumbsUpCount").whole() ?: 0,
            adult = mature, triggers = first.triggers, files = files,
        )
    }

    companion object {
        /**
         * The site makes small pictures, and still ones of videos, when the address asks for it. Without "transcode" a video comes
         * as a whole, which is 10 MB for each LoRA in a list; with it a picture comes as a whole.
         */
        fun small(url: String): String {
            if (!url.startsWith("https://image.civitai.com/")) return url
            val parts = url.split('/')
            val video = url.substringAfterLast('.').lowercase() in setOf("mp4", "webm", "mov")
            return if (parts.size < 5) url else parts.take(5).joinToString("/") + (if (video) "/anim=false,transcode=true,width=450" else "/anim=false,width=450") + "/preview.jpeg"
        }
    }
}

/** Links that people paste or share from a browser. */
sealed interface Link {
    data class HubRepo(val repo: String, val path: String? = null) : Link
    data class CivitaiModel(val site: Site, val id: String, val version: String? = null) : Link

    companion object {
        fun read(text: String): Link? {
            val url = Regex("https?://\\S+").find(text.trim())?.value?.trimEnd('.', ',', ')') ?: return null
            val uri = try { java.net.URI(url) } catch (_: Exception) { return null }
            val parts = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
            return when (uri.host?.removePrefix("www.")) {
                "huggingface.co", "hf.co" -> if (parts.size < 2 || parts[0] in setOf("datasets", "spaces", "docs", "papers", "models", "collections")) null else
                    HubRepo("${parts[0]}/${parts[1]}", if (parts.size > 4 && parts[2] in setOf("blob", "resolve")) parts.drop(4).joinToString("/") else null)
                "civitai.com", "civitai.red" -> {
                    val at = parts.indexOf("models")
                    val id = parts.getOrNull(at + 1)?.takeIf { at >= 0 && it.all(Char::isDigit) } ?: return null
                    val version = uri.query?.split('&')?.firstOrNull { it.startsWith("modelVersionId=") }?.substringAfter('=')
                    CivitaiModel(if (uri.host!!.endsWith(".red")) Site.CIVITAI_RED else Site.CIVITAI, id, version)
                }
                else -> null
            }
        }
    }
}

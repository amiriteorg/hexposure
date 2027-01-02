package run.hexposure.ui

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.BufferedInputStream
import java.io.IOException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import run.hexposure.App
import run.hexposure.core.Civitai
import run.hexposure.core.Detect
import run.hexposure.core.Find
import run.hexposure.core.FindFile
import run.hexposure.core.Finding
import run.hexposure.core.Fit
import run.hexposure.core.Half
import run.hexposure.core.Header
import run.hexposure.core.HuggingFace
import run.hexposure.core.Kind
import run.hexposure.core.Link
import run.hexposure.core.Search
import run.hexposure.core.Site
import run.hexposure.data.Settings
import run.hexposure.place.Place

/** The search on the Find screen. It isn't part of the screen, so switching tabs loses neither the results nor what is going on. */
class Hunt(private val app: App, private val scope: CoroutineScope, private val place: () -> Place, private val say: (String) -> Unit) {
    var site by mutableStateOf(Site.CIVITAI)
        private set
    var kind by mutableStateOf(Kind.LORA)
        private set
    /** Empty for all models, null before the first search. */
    var familyId by mutableStateOf<String?>(null)
        private set
    var text by mutableStateOf("")
    private var asked = ""

    var finds by mutableStateOf(emptyList<Find>())
        private set
    var next by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null

    /** The find that is being looked at. */
    var open by mutableStateOf<Find?>(null)
    var following by mutableStateOf(false)
        private set
    private var trip: Job? = null

    /** What the files say about themselves, by address. Null while that is being read. */
    val seen = mutableStateMapOf<String, Finding?>()
    val problems = mutableStateMapOf<String, String>()

    fun begin(family: String) { if (familyId == null) look(familyId = family) }

    /** Another place has other models, so the next search begins anew. */
    fun leave() {
        job?.cancel()
        busy = false
        familyId = null
        finds = emptyList()
        next = null
        seen.clear()
        problems.clear()
        trip?.cancel()
        following = false
        open = null
    }

    /** Opens a link that somebody pasted here or shared from a browser. */
    fun follow(text: String) {
        trip?.cancel()
        following = true
        trip = scope.launch {
            try {
                open = withContext(Dispatchers.IO) { read(text) }
                if (this@Hunt.text == text) this@Hunt.text = ""
                following = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                following = false
                say(if (e is java.net.UnknownHostException) "There is no connection." else e.message ?: "This link could not be opened.")
            }
        }
    }

    private fun read(text: String): Find = when (val link = Link.read(text)) {
        is Link.HubRepo -> HuggingFace(app.http, place().catalogue).byName(link.repo).let { find -> link.path?.let { path -> find.copy(files = find.files.filter { it.url.endsWith(path) }.ifEmpty { find.files }) } ?: find }
        is Link.CivitaiModel -> Civitai(app.http, place().catalogue, link.site).byId(link.id).also { if (it.adult && !app.settings.adult) throw Exception("This is for adults. You can allow that in Settings.") }
        null -> throw Exception("Graven opens links from Hugging Face and Civitai.")
    }

    fun look(site: Site = this.site, kind: Kind = this.kind, familyId: String? = this.familyId, asked: String = this.asked) {
        this.site = site
        this.kind = kind
        this.familyId = familyId
        this.asked = asked
        finds = emptyList()
        next = null
        more()
    }

    fun more() {
        job?.cancel()
        busy = true
        error = null
        job = scope.launch {
            try {
                // Strict filters can leave a page almost empty, so a few pages may be needed for one screen.
                var tries = 0
                do {
                    val from = next
                    val page = withContext(Dispatchers.IO) { app.hub(site, place().catalogue).search(Search(asked, kind, place().catalogue.family(familyId), app.settings.adult), from) }
                    finds = (finds + page.finds).distinctBy { it.id }
                    next = page.next
                } while (next != null && finds.size < 8 && ++tries < 4)
                busy = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: java.net.UnknownHostException) {
                busy = false
                error = "There is no connection."
            } catch (e: Exception) {
                busy = false
                error = e.message ?: "The search did not work."
            }
        }
    }

    /** Reads the first part of a file, and downloads the rest when the place can use it. LoRAs for models in two halves come with their other half. */
    fun get(find: Find, file: FindFile) {
        val where = place()
        fun label(f: FindFile) = if (Half.of(f.name) != null) f.name else f.version ?: f.name
        val twin = if (where.catalogue.family(file.family ?: find.family)?.halves == true) Half.twin(file, find.files.filter { it.base == file.base }, ::label) else null
        get(where, find, file, twin?.let { ", and its other half" }.orEmpty())
        if (twin != null && where.stock.all().none { it.sha256 != null && it.sha256 == twin.sha256 }) get(where, find, twin, null)
    }

    private fun get(where: Place, find: Find, file: FindFile, more: String?) {
        if (file.url in seen && seen[file.url] == null) return
        seen[file.url] = null
        problems.remove(find.id)
        scope.launch {
            try {
                val finding = withContext(Dispatchers.IO) { probe(file) }.let { if (where.far) forComputer(it, file) else it }
                seen[file.url] = finding
                if (finding.fit == Fit.NO) return@launch
                // What the file says about itself is surer than what the page says about it. Only the two kinds of Wan 14B look alike.
                val family = where.catalogue.byEngineName(finding.engine)?.id
                val page = file.family ?: find.family
                val kind = if (finding.kind == Kind.OTHER) find.kind else finding.kind
                if (where.far && family == null && page == null && (kind == Kind.LORA || kind == Kind.MODEL)) {
                    seen[file.url] = finding.copy(fit = Fit.NO, problem = "This is for ${(file.base ?: find.base)?.substringAfterLast('/') ?: "another model"}, and ${where.name} has no workflow for that.")
                    return@launch
                }
                where.get(
                    find.copy(kind = kind),
                    file.copy(family = if (where.catalogue.family(page)?.halves == true && where.catalogue.family(family)?.halves == true) page else family ?: page), finding.role,
                )
                if (more != null) say("${file.name}$more: ${if (where.far) "${where.name} downloads it." else "being downloaded."}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                seen.remove(file.url)
                problems[find.id] = e.message ?: "The file could not be read."
            }
        }
    }

    /** A graphics card reads every number format, but ComfyUI takes only one kind of file. */
    private fun forComputer(finding: Finding, file: FindFile): Finding =
        if (file.name.endsWith(".safetensors", true)) finding.copy(fit = Fit.FAST, problem = null) else finding.copy(fit = Fit.NO, problem = "Computers take safetensors files only.")

    private fun probe(file: FindFile): Finding =
        app.http.get(file.url, mapOf("Range" to "bytes=0-${Header.LIMIT}")).use { reply ->
            val site = if (file.url.startsWith(Site.HUGGING_FACE.home)) Site.HUGGING_FACE else Site.CIVITAI
            if (reply.code !in 200..299) throw java.io.IOException(site.explain(reply.code))
            Detect.look(Header.read(BufferedInputStream(reply.body, 1 shl 16)), file.name)
        }
}

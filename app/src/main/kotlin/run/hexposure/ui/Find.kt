package run.hexposure.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import run.hexposure.App
import run.hexposure.core.Civitai
import run.hexposure.core.Detect
import run.hexposure.core.Downloader
import run.hexposure.core.Family
import run.hexposure.core.Find
import run.hexposure.core.FindFile
import run.hexposure.core.Finding
import run.hexposure.core.Fit
import run.hexposure.core.Header
import run.hexposure.core.HuggingFace
import run.hexposure.core.Kind
import run.hexposure.core.Link
import run.hexposure.core.Search
import run.hexposure.core.Site
import java.io.BufferedInputStream

/** Looks through Hugging Face, Civitai and Civitai Red for what works with the chosen model. */
@Composable
fun FindScreen(studio: Studio) {
    val app = studio.app
    var site by rememberSaveable { mutableStateOf(Site.CIVITAI) }
    var kind by rememberSaveable { mutableStateOf(Kind.LORA) }
    var familyId by rememberSaveable { mutableStateOf(studio.family(studio.model(app.models.value))?.id ?: "ltx25") }
    var text by rememberSaveable { mutableStateOf("") }
    var asked by rememberSaveable { mutableStateOf("") }
    var finds by remember { mutableStateOf(emptyList<Find>()) }
    var next by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var round by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<Find?>(null) }
    var pick by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val family = app.catalogue.family(familyId)

    suspend fun more() {
        busy = true
        error = null
        try {
            // Strict filters can leave a page almost empty, so a few pages may be needed for one screen.
            var tries = 0
            do {
                val page = withContext(Dispatchers.IO) { app.hub(site).search(Search(asked, kind, family, app.settings.adult), next) }
                finds = (finds + page.finds).distinctBy { it.id }
                next = page.next
            } while (next != null && finds.size < 8 && ++tries < 4)
        } catch (e: CancellationException) {
            throw e
        } catch (e: java.net.UnknownHostException) {
            error = "There is no connection."
        } catch (e: Exception) {
            error = e.message ?: "The search did not work."
        } finally {
            busy = false
        }
    }
    LaunchedEffect(site, kind, familyId, asked, round) { finds = emptyList(); next = null; more() }
    LaunchedEffect(studio.link) {
        val link = studio.link ?: return@LaunchedEffect
        studio.link = null
        try { open = withContext(Dispatchers.IO) { follow(app, link) } } catch (e: Exception) { studio.message = e.message ?: "This link could not be opened." }
    }

    LazyVerticalGrid(GridCells.Adaptive(155.dp), Modifier.fillMaxSize().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Field(text, "Search, or paste a link", keyboard = KeyboardOptions(imeAction = ImeAction.Search), actions = KeyboardActions(onSearch = {
                    focus.clearFocus()
                    if (Link.read(text) != null) { studio.link = text; text = "" } else { asked = text; round++ }
                })) { text = it }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 14.dp), Arrangement.spacedBy(8.dp)) { for (s in Site.entries) Chip(s.title, on = s == site) { site = s } }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
                    Chip("For ${family?.title ?: "all models"}", icon = Icons.down) { pick = true }
                    for ((k, title) in listOf(Kind.LORA to "LoRAs", Kind.MODEL to "Models")) Chip(title, on = k == kind) { kind = k }
                }
            }
        }
        items(finds, key = { it.id }) { find ->
            Column(Modifier.clickable(role = Role.Button, onClickLabel = "Open") { open = find }) {
                Photo(find.picture, Modifier.fillMaxWidth().aspectRatio(0.8f).clip(Round))
                Text(find.title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall, maxLines = 2)
                Soft(listOfNotNull(find.author, "${short(find.downloads)} downloads").joinToString(" · "), lines = 1)
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.fillMaxWidth().padding(vertical = 20.dp)) {
                when {
                    busy -> Soft("Searching ${site.title}")
                    error != null -> {
                        Text(error!!, style = MaterialTheme.typography.bodyMedium)
                        Gap(10.dp)
                        QuietButton("Try again") { round++ }
                    }
                    finds.isEmpty() -> Soft("Nothing found. Try fewer words, or look for another model.", style = MaterialTheme.typography.bodyMedium)
                    next != null -> QuietButton("Show more", Modifier.fillMaxWidth()) { scope.launch { more() } }
                }
            }
        }
    }
    if (pick) Sheet("For which model", { pick = false }) {
        for (f in app.catalogue.families) Choice(f.title, f.id == familyId, if (f.video) "Video" else "Pictures") { familyId = f.id; pick = false }
        Choice("All models", family == null) { familyId = ""; pick = false }
    }
    open?.let { FoundSheet(studio, it) { open = null } }
}

private fun short(number: Long): String = when {
    number >= 1_000_000 -> String.format(java.util.Locale.ROOT, "%.1fM", number / 1e6)
    number >= 1_000 -> "${number / 1000}k"
    else -> "$number"
}

private fun follow(app: App, text: String): Find = when (val link = Link.read(text)) {
    is Link.HubRepo -> HuggingFace(app.http, app.catalogue).byName(link.repo).let { find -> link.path?.let { path -> find.copy(files = find.files.filter { it.url.endsWith(path) }.ifEmpty { find.files }) } ?: find }
    is Link.CivitaiModel -> Civitai(app.http, app.catalogue, link.site).byId(link.id).also { if (it.adult && !app.settings.adult) throw Exception("This is for adults. You can allow that in Settings.") }
    null -> throw Exception("Hexposure opens links from Hugging Face and Civitai.")
}

/** One find, its files, and whether the phone can work with them. That is read from the first part of each file. */
@Composable
private fun FoundSheet(studio: Studio, first: Find, close: () -> Unit) {
    val context = LocalContext.current
    val app = studio.app
    val scope = rememberCoroutineScope()
    var find by remember(first.id) { mutableStateOf(first) }
    var error by remember(first.id) { mutableStateOf<String?>(null) }
    var checking by remember(first.id) { mutableStateOf<String?>(null) }
    var seen by remember(first.id) { mutableStateOf(mapOf<String, Finding>()) }
    LaunchedEffect(first.id) { try { find = withContext(Dispatchers.IO) { app.hub(first.site).open(first) } } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.message } }
    Sheet(find.title, close) {
        Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(10.dp)) {
            if (find.picture != null) Photo(find.picture, Modifier.fillMaxWidth().aspectRatio(1.3f).clip(Round), 900)
            Soft(listOfNotNull(find.author?.let { "By $it" }, find.base, find.licence?.let { "licence: $it" }).joinToString(" · "))
            if (find.triggers.isNotEmpty()) Text("Words it knows: " + find.triggers.take(8).joinToString(", "), style = MaterialTheme.typography.bodyMedium)
            if (find.gated) Text("The makers want you to agree to their terms on its page first. Hexposure also needs your Hugging Face token for it.", style = MaterialTheme.typography.bodyMedium)
            error?.let { Text(it, color = Ink.light, style = MaterialTheme.typography.bodyMedium) }
            if (find.files.isEmpty() && error == null) Soft(if (find === first) "Reading the list of files" else "There is no file here that Hexposure can open. It takes safetensors and GGUF files.")
        }
        for (file in find.files.take(60)) Line(studio, find, file, seen[file.url], checking == file.url) {
            scope.launch {
                checking = file.url
                try {
                    val finding = withContext(Dispatchers.IO) { probe(app, file) }
                    seen = seen + (file.url to finding)
                    if (finding.fit != Fit.NO) {
                        // What the file says about itself is surer than what the page says about it.
                        val family: Family? = app.catalogue.byEngineName(finding.engine)
                        app.downloads.add(find.copy(kind = if (finding.kind == Kind.OTHER) find.kind else finding.kind), file.copy(family = family?.id ?: file.family))
                        studio.message = "${file.name} is being downloaded."
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = e.message ?: "The file could not be read."
                } finally {
                    checking = null
                }
            }
        }
        QuietButton("Open its page", Modifier.fillMaxWidth().padding(20.dp)) { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(find.page))) }
    }
}

private fun probe(app: App, file: FindFile): Finding =
    app.http.get(file.url, mapOf("Range" to "bytes=0-${Header.LIMIT}")).use { reply ->
        val site = if (file.url.startsWith(Site.HUGGING_FACE.home)) Site.HUGGING_FACE else Site.CIVITAI
        if (reply.code !in 200..299) throw java.io.IOException(site.explain(reply.code))
        Detect.look(Header.read(BufferedInputStream(reply.body, 1 shl 16)), file.name)
    }

@Composable
private fun Line(studio: Studio, find: Find, file: FindFile, finding: Finding?, checking: Boolean, get: () -> Unit) {
    val here = studio.app.library.all().any { it.sha256 != null && it.sha256 == file.sha256 }
    val line = listOfNotNull(Downloader.bytes(maxOf(1000, file.size)), file.version, file.base?.takeIf { it != find.base }, file.format).joinToString(" · ")
    Choice(
        file.name, here,
        when {
            checking -> "Checking if this phone can use it"
            finding?.fit == Fit.NO -> finding.problem ?: "This phone can't use it."
            else -> line
        },
        enabled = !here && !checking, trailing = {
            if (!here) Box(Modifier.padding(start = 12.dp)) {
                when {
                    checking || finding?.fit == Fit.NO -> Unit
                    finding != null -> Soft("Added")
                    else -> Text("Get", color = Ink.light, style = MaterialTheme.typography.labelLarge)
                }
            }
        },
        onClick = get,
    )
}

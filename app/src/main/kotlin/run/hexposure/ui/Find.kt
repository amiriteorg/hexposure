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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    val hunt = studio.hunt
    var open by remember { mutableStateOf<Find?>(null) }
    var pick by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val family = studio.place.catalogue.family(hunt.familyId)
    LaunchedEffect(studio.place) { hunt.begin(studio.family(studio.model(studio.place.models.value))?.id ?: "ltx25") }
    LaunchedEffect(studio.link) {
        val link = studio.link ?: return@LaunchedEffect
        studio.link = null
        try { open = withContext(Dispatchers.IO) { follow(studio, link) } } catch (e: Exception) { studio.message = e.message ?: "This link could not be opened." }
    }

    LazyVerticalGrid(GridCells.Adaptive(155.dp), Modifier.fillMaxSize().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Field(hunt.text, "Search, or paste a link", keyboard = KeyboardOptions(imeAction = ImeAction.Search), actions = KeyboardActions(onSearch = {
                    focus.clearFocus()
                    if (Link.read(hunt.text) != null) { studio.link = hunt.text; hunt.text = "" } else hunt.look(asked = hunt.text)
                })) { hunt.text = it }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 14.dp), Arrangement.spacedBy(8.dp)) { for (s in Site.entries) Chip(s.title, on = s == hunt.site) { hunt.look(site = s) } }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
                    Chip("For ${family?.title ?: "all models"}", icon = Icons.down) { pick = true }
                    for ((k, title) in listOf(Kind.LORA to "LoRAs", Kind.MODEL to "Models")) Chip(title, on = k == hunt.kind) { hunt.look(kind = k) }
                }
            }
        }
        items(hunt.finds, key = { it.id }) { find ->
            Column(Modifier.clickable(role = Role.Button, onClickLabel = "Open") { open = find }) {
                Photo(find.picture, Modifier.fillMaxWidth().aspectRatio(0.8f).clip(Round))
                Text(find.title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall, maxLines = 2)
                Soft(listOfNotNull(find.author, "${short(find.downloads)} downloads").joinToString(" · "), lines = 1)
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.fillMaxWidth().padding(vertical = 20.dp)) {
                when {
                    hunt.busy -> Soft("Searching ${hunt.site.title}")
                    hunt.error != null -> {
                        Text(hunt.error.orEmpty(), style = MaterialTheme.typography.bodyMedium)
                        Gap(10.dp)
                        QuietButton("Try again") { hunt.more() }
                    }
                    hunt.finds.isEmpty() -> Soft("Nothing found. Try fewer words, or look for another model.", style = MaterialTheme.typography.bodyMedium)
                    hunt.next != null -> QuietButton("Show more", Modifier.fillMaxWidth()) { hunt.more() }
                }
            }
        }
    }
    if (pick) Sheet("For which model", { pick = false }) {
        for (f in studio.place.catalogue.families) Choice(f.title, f.id == hunt.familyId, if (f.video) "Video" else "Pictures") { hunt.look(familyId = f.id); pick = false }
        Choice("All models", family == null) { hunt.look(familyId = ""); pick = false }
    }
    open?.let { FoundSheet(studio, it) { open = null } }
}

private fun short(number: Long): String = when {
    number >= 1_000_000 -> String.format(java.util.Locale.ROOT, "%.1fM", number / 1e6)
    number >= 1_000 -> "${number / 1000}k"
    else -> "$number"
}

private fun follow(studio: Studio, text: String): Find = when (val link = Link.read(text)) {
    is Link.HubRepo -> HuggingFace(studio.app.http, studio.place.catalogue).byName(link.repo).let { find -> link.path?.let { path -> find.copy(files = find.files.filter { it.url.endsWith(path) }.ifEmpty { find.files }) } ?: find }
    is Link.CivitaiModel -> Civitai(studio.app.http, studio.place.catalogue, link.site).byId(link.id).also { if (it.adult && !studio.app.settings.adult) throw Exception("This is for adults. You can allow that in Settings.") }
    null -> throw Exception("Hexposure opens links from Hugging Face and Civitai.")
}

/** One find, its files, and whether the phone can work with them. That is read from the first part of each file. */
@Composable
private fun FoundSheet(studio: Studio, first: Find, close: () -> Unit) {
    val context = LocalContext.current
    val app = studio.app
    val hunt = studio.hunt
    var find by remember(first.id) { mutableStateOf(first) }
    var error by remember(first.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(first.id) { try { find = withContext(Dispatchers.IO) { app.hub(first.site, studio.place.catalogue).open(first) } } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.message } }
    Sheet(find.title, close) {
        Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(10.dp)) {
            if (find.picture != null) Photo(find.picture, Modifier.fillMaxWidth().aspectRatio(1.3f).clip(Round), 900)
            Soft(listOfNotNull(find.author?.let { "By $it" }, find.base, find.licence?.let { "licence: $it" }).joinToString(" · "))
            if (find.triggers.isNotEmpty()) Text("Words it knows: " + find.triggers.take(8).joinToString(", "), style = MaterialTheme.typography.bodyMedium)
            if (find.gated) Text("The makers want you to agree to their terms on its page first. Hexposure also needs your Hugging Face token for it.", style = MaterialTheme.typography.bodyMedium)
            (hunt.problems[first.id] ?: error)?.let { Text(it, color = Ink.light, style = MaterialTheme.typography.bodyMedium) }
            if (find.files.isEmpty() && error == null) Soft(if (find === first) "Reading the list of files" else "There is no file here that Hexposure can open. It takes safetensors and GGUF files.")
        }
        for (file in find.files.take(60)) Line(studio, find, file, hunt.seen[file.url], file.url in hunt.seen && hunt.seen[file.url] == null) { hunt.get(find, file) }
        QuietButton("Open its page", Modifier.fillMaxWidth().padding(20.dp)) { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(find.page))) }
    }
}

@Composable
private fun Line(studio: Studio, find: Find, file: FindFile, finding: Finding?, checking: Boolean, get: () -> Unit) {
    val all by studio.place.models.collectAsStateWithLifecycle()
    val here = all.any { it.sha256 != null && it.sha256 == file.sha256 }
    val line = listOfNotNull(Downloader.bytes(maxOf(1000, file.size)), file.version, file.base?.takeIf { it != find.base }, file.format).joinToString(" · ")
    Choice(
        file.name, here,
        when {
            checking -> "Checking what it is"
            finding?.fit == Fit.NO -> finding.problem ?: "${studio.place.name} can't use it."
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

package run.hexposure.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import run.hexposure.core.Downloader
import run.hexposure.core.Family
import run.hexposure.core.Installed
import run.hexposure.core.Kind
import run.hexposure.core.Outline
import run.hexposure.core.Shape
import run.hexposure.core.Size
import run.hexposure.core.Variant
import run.hexposure.data.Download
import run.hexposure.data.Progress

enum class Shelf(val title: String) { READY("Ready-made"), FIND("Find"), HERE("Yours") }

@Composable
fun ModelsScreen(studio: Studio) {
    LaunchedEffect(studio.link) { if (studio.link != null) studio.shelf = Shelf.FIND }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Tabs(Shelf.entries.map { it to it.title }, studio.shelf, Modifier.weight(1f)) { studio.shelf = it }
            PlaceChip(studio)
        }
        Line()
        val downloads by studio.place.downloads.collectAsStateWithLifecycle()
        Running(studio, downloads)
        when (studio.shelf) {
            Shelf.READY -> Ready(studio)
            Shelf.FIND -> FindScreen(studio)
            Shelf.HERE -> Here(studio)
        }
    }
}

/** Models that were chosen for this kind of phone, each with everything it needs. */
@Composable
private fun Ready(studio: Studio) {
    val place = studio.place
    val all by place.models.collectAsStateWithLifecycle()
    val downloads by place.downloads.collectAsStateWithLifecycle()
    val memory = remember { place.gigabytes }
    var chosen by remember { mutableStateOf<Family?>(null) }
    val free = remember(all, downloads.size) { place.free }
    if (place.catalogue.families.isEmpty()) return Soft("Its list of models appears when ${place.name} answers.", Modifier.padding(20.dp), MaterialTheme.typography.bodyMedium)
    LazyColumn(Modifier.fillMaxSize()) {
        val groups = listOf("Video" to place.catalogue.families.filter { it.video }, "Pictures" to place.catalogue.families.filter { !it.video }, "Larger and sharper" to place.catalogue.tools)
        for ((title, some) in groups) if (some.isNotEmpty()) {
            item(key = title) { Text(title, Modifier.padding(horizontal = 20.dp).padding(top = 22.dp, bottom = 6.dp), style = MaterialTheme.typography.headlineSmall) }
            items(some.filter { it.variants.isNotEmpty() }, key = { it.id }) { family ->
                val variant = suited(family, memory)
                val here = remember(all) { family.variants.any { place.stock.missing(family, it).isEmpty() } }
                val coming = downloads.any { d -> d.waits && family.variants.any { it.file.sha256 == d.sha256 } }
                Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { chosen = family }.padding(horizontal = 20.dp, vertical = 14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(family.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Text(
                            when {
                                here -> if (place.far) "On ${place.name}" else "On this phone"
                                coming -> "Downloading"
                                memory < variant.ram -> "Needs ${variant.ram + 1} GB memory"
                                else -> Downloader.bytes(place.stock.missing(family, variant).sumOf { it.size })
                            },
                            color = if (here) Ink.light else Ink.soft, style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    Soft(family.line, Modifier.padding(top = 2.dp))
                }
                Line(Modifier.padding(horizontal = 20.dp))
            }
        }
        item { Soft("${Downloader.bytes(free)} free on ${if (place.far) place.name else "this phone"}. ${if (place.far) "SDXL models, such as Illustrious and Pony, are" else "SDXL and Stable Diffusion 1.5 models are"} under Find.", Modifier.padding(20.dp)) }
    }
    chosen?.let { About(studio, it, memory) { chosen = null } }
}

/** The most exact version that this place has the memory for. They are listed from large to small. */
private fun suited(family: Family, gigabytes: Double): Variant = family.variants.firstOrNull { gigabytes >= it.ram } ?: family.variants.last()

@Composable
private fun About(studio: Studio, family: Family, gigabytes: Double, close: () -> Unit) = Sheet(family.title, close) {
    val context = LocalContext.current
    val place = studio.place
    val library = place.stock
    var variant by remember(family.id) { mutableStateOf(family.variants.firstOrNull { library.missing(family, it).isEmpty() } ?: suited(family, gigabytes)) }
    val downloads by place.downloads.collectAsStateWithLifecycle()
    val missing = library.missing(family, variant)
    val size = missing.sumOf { it.size }
    val short = size + place.spare - place.free
    Text(family.line, Modifier.padding(horizontal = 20.dp).padding(bottom = 10.dp), style = MaterialTheme.typography.bodyMedium)
    if (family.variants.size > 1) for (one in family.variants) Choice(one.title, one == variant, one.line) { variant = one }
    Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(10.dp)) {
        if (family.variants.size == 1) Soft("${variant.title}. ${variant.line}")
        if (gigabytes < variant.ram) Text(if (place.far) "This graphics card has less memory than this version needs. It works, but much slower." else "This phone has less memory than this version needs. It may stop halfway.", color = Ink.light, style = MaterialTheme.typography.bodyMedium)
        family.speed?.takeIf { family.larger }?.let { speed ->
            val quality = place.outline.quality(family, Size(speed.pixels.toInt(), 1)).title
            Soft("About ${about(speed.seconds)} for ${if (family.takes == "video") "${speed.frames / 24} seconds of video" else "a picture"} in $quality. From: ${speed.from}.")
        } ?: family.speed?.let { speed ->
            val side = place.outline.size(family, family.qualities.minBy { kotlin.math.abs(it.pixels - speed.pixels) }, if (family.video) Shape.WIDE else Shape.SQUARE)
            Soft(
                "About ${about(speed.seconds)} for ${if (family.video) "${speed.frames / family.recipe.fps} seconds of" else "a picture of"} ${side.width} × ${side.height}. " +
                    if (speed.from == "guess") "This is a guess: nobody has measured it yet." else "From: ${speed.from}.",
            )
        }
        Column {
            Line()
            for ((title, file) in listOf("Model" to variant.file) + family.parts.filter { it.extra == null }.map { it.title to it.file }) Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.bodyMedium)
                    Soft(file.repo, lines = 1)
                }
                Soft(if (file in missing) Downloader.bytes(file.size) else "Here")
            }
            Line()
            for (part in family.parts.filter { it.extra != null }) {
                val here = library.of(part.file) != null
                val coming = downloads.any { it.waits && it.sha256 == part.file.sha256 }
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Extra: ${part.title}", style = MaterialTheme.typography.bodyMedium)
                        Soft(part.extra.orEmpty())
                    }
                    if (here || coming) Soft(if (here) "Here" else "Downloading") else QuietButton("Get ${Downloader.bytes(part.file.size)}") { place.get(family, part) }
                }
                Line()
            }
        }
        Soft("Licence: ${family.licence.name}. ${family.licence.note.orEmpty()}", Modifier.clickable(role = Role.Button, onClickLabel = "Open the model's page") { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(family.licence.url))) })
        when {
            missing.isEmpty() && family.larger -> MainButton("Open Gallery") { studio.screen = Screen.GALLERY; close() }
            missing.isEmpty() -> MainButton("Use it") {
                library.of(variant.file)?.let { studio.change(studio.form.copy(model = it.file, steps = null, cfg = null)) }
                studio.screen = Screen.CREATE
                close()
            }
            short > 0 -> MainButton(if (place.far) "Free ${Downloader.bytes(short)} on ${place.name} first" else "Free ${Downloader.bytes(short)} first", enabled = false) {}
            else -> MainButton(if (place.far) "Download to ${place.name}" else "Download", detail = Downloader.bytes(size)) { place.get(family, variant); close() }
        }
        Gap(4.dp)
    }
}

/** How far a download is. */
internal val Download.words: String get() = when (progress) {
    Progress.WAITING -> "Waiting, ${Downloader.bytes(size)}"
    Progress.FETCHING -> "${Downloader.bytes(bytes)} of ${Downloader.bytes(size)}"
    Progress.CHECKING -> "Checking that nothing is damaged"
    Progress.PAUSED -> "Paused"
    Progress.FAILED -> error ?: "It stopped."
}

/** What is being downloaded, as one line. A tap shows every file. */
@Composable
private fun Running(studio: Studio, downloads: List<Download>) {
    if (downloads.isEmpty()) return
    val work = studio.place
    var open by rememberSaveable { mutableStateOf(false) }
    val total = downloads.sumOf { it.size }
    val left = downloads.sumOf { maxOf(0, it.size - it.bytes) }
    val speed = downloads.sumOf { it.speed }
    val failed = downloads.firstOrNull { it.progress == Progress.FAILED }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (open) "Close" else "Show every file") { open = !open }.padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("${Downloader.bytes(left)} to download", style = MaterialTheme.typography.titleSmall)
                Soft(
                    when {
                        speed > 0 -> "${Downloader.bytes(speed)} per second, about ${about(left.toDouble() / speed)}"
                        downloads.any { it.progress == Progress.CHECKING } -> "Checking that nothing is damaged"
                        downloads.any { it.waits } -> "Connecting"
                        failed != null -> failed.error ?: "It stopped."
                        else -> downloads.firstNotNullOfOrNull { it.error } ?: "Paused"
                    },
                )
            }
            if (downloads.any { it.waits }) QuietButton("Pause") { work.pause() } else QuietButton("Go on") { work.resume() }
        }
        Bar(if (total > 0) (1 - left.toDouble() / total).toFloat() else null)
        if (open) Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
            for (item in downloads) Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(item.item.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                    Soft(item.words)
                }
                if (item.progress == Progress.FAILED) QuietButton("Again") { work.resume(item.item.file) }
                IconButton(Icons.close, "Don't download ${item.item.title}", tint = Ink.soft) { work.drop(item.item.file) }
            }
            Line()
        }
    }
}

@Composable
private fun Here(studio: Studio) {
    val place = studio.place
    val all by place.models.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf<Installed?>(null) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) studio.bring(uri) }
    val groups = listOf(Kind.MODEL to "Models", Kind.LORA to "LoRAs", Kind.UPSCALER to "For larger pictures and videos", Kind.PART to "Parts", Kind.OTHER to "Other files")
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(Downloader.bytes(maxOf(1000, all.sumOf { it.size })) + " of models on " + if (place.far) place.name else "this phone", style = MaterialTheme.typography.titleMedium)
                    Soft("${Downloader.bytes(place.free)} free")
                }
                if (!place.far) QuietButton("Add a file") { files.launch(arrayOf("*/*")) }
            }
        }
        for ((kind, title) in groups) {
            val some = all.filter { it.kind == kind }
            if (some.isEmpty()) continue
            item(key = title) { Text(title, Modifier.padding(horizontal = 20.dp).padding(top = 18.dp, bottom = 4.dp), style = MaterialTheme.typography.headlineSmall) }
            items(some, key = { it.file }) { item ->
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { open = item }.padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (item.picture != null) Photo(item.picture, Modifier.padding(end = 14.dp).size(52.dp).clip(Round), 200)
                    Column(Modifier.weight(1f)) {
                        Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                        Soft(listOfNotNull(Downloader.bytes(maxOf(1000, item.size)), place.catalogue.family(item.family)?.title, item.formats.ifEmpty { null }).joinToString(" · "), lines = 1)
                        item.note?.let { Soft(it) }
                    }
                }
                Line(Modifier.padding(horizontal = 20.dp))
            }
        }
        if (all.isEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.models, null, Modifier.size(34.dp), Ink.soft)
                Gap(14.dp)
                Text("No models yet", style = MaterialTheme.typography.titleMedium)
                Soft("Begin with one under Ready-made.", Modifier.padding(top = 4.dp))
            }
        }
    }
    open?.let { item ->
        val context = LocalContext.current
        var sure by remember(item) { mutableStateOf(false) }
        Sheet(item.title, { open = null }) {
            Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(10.dp)) {
                Soft(listOfNotNull(Downloader.bytes(maxOf(1000, item.size)), item.formats.ifEmpty { null }, item.base).joinToString(" · "))
                if (item.triggers.isNotEmpty()) Text("Words it knows: " + item.triggers.joinToString(", "), style = MaterialTheme.typography.bodyMedium)
                item.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                if (item.kind == Kind.PART) Soft("Models need this part. Without it they don't work.")
                item.page?.let { page -> QuietButton("Open its page", Modifier.fillMaxWidth()) { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) } }
                QuietButton(if (sure) "Really delete? It frees ${Downloader.bytes(maxOf(1000, item.size))}" else "Delete", Modifier.fillMaxWidth()) { if (sure) { studio.remove(item); open = null } else sure = true }
                Gap(4.dp)
            }
        }
    }
}

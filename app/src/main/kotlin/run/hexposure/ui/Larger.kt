package run.hexposure.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import run.hexposure.core.Downloader
import run.hexposure.core.Family
import run.hexposure.data.Download
import run.hexposure.engine.Source
import run.hexposure.place.Computer

/** Asks how large something finished should become. A computer does this best, and a phone can do it with smaller pictures. */
@Composable
fun Larger(studio: Studio) {
    val source = studio.source ?: return
    val computers by studio.app.computers.collectAsStateWithLifecycle()
    var computer by remember(source) { mutableStateOf(studio.place as? Computer ?: computers.firstOrNull { it.reach.value == Computer.Reach.THERE } ?: computers.firstOrNull()) }
    Sheet("Make it larger", studio::leaveLarger) {
        Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                (source.made?.let { studio.app.gallery.small(it) } ?: source.file.takeIf { !source.video })?.let { Photo(it.path, Modifier.size(56.dp).clip(Round), 200) }
                Soft("Now ${source.width} × ${source.height}" + if (source.video) ", ${Math.round(source.frames.toFloat() / source.fps)} seconds" else "", Modifier.weight(1f), MaterialTheme.typography.bodyMedium)
                QuietButton("Another one") { studio.leaveLarger(); studio.picking = true; studio.screen = Screen.CREATE }
            }
            if (computers.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (one in computers) Chip(one.name, on = one === computer) { computer = one } }
        }
        computer?.let { On(studio, source, it) }
        Column(Modifier.padding(horizontal = 20.dp).padding(top = 10.dp), Arrangement.spacedBy(10.dp)) {
            if (computer == null && source.video) {
                Text("Videos need a computer with an NVIDIA graphics card for this.", style = MaterialTheme.typography.bodyMedium)
                MainButton("Add a computer") { studio.leaveLarger(); studio.screen = Screen.SETTINGS }
            }
            if (!source.video && maxOf(source.width, source.height) <= 2048) {
                if (computer == null) MainButton("Do it on this phone") { studio.largerHere(source) } else QuietButton("Do it on this phone", Modifier.fillMaxWidth()) { studio.largerHere(source) }
            } else if (computer == null && !source.video) Soft("It is too large for this phone. A computer with an NVIDIA graphics card can do it.")
        }
    }
}

@Composable
private fun On(studio: Studio, source: Source, computer: Computer) {
    val reach by computer.reach.collectAsStateWithLifecycle()
    val trouble by computer.trouble.collectAsStateWithLifecycle()
    val models by computer.models.collectAsStateWithLifecycle()
    val tool = remember(computer, reach) { computer.catalogue.larger(source.video) }
    val missing = remember(tool, models) { tool?.let { computer.stock.missing(it, it.variants.first()) }.orEmpty() }
    val inside = Modifier.padding(horizontal = 20.dp).padding(top = 10.dp)
    when {
        reach == Computer.Reach.AWAY -> Text(trouble ?: "${computer.name} doesn't answer.", inside, style = MaterialTheme.typography.bodyMedium)
        reach == Computer.Reach.LOOKING -> Soft("Looking for ${computer.name}", inside, MaterialTheme.typography.bodyMedium)
        tool == null -> Column(inside, Arrangement.spacedBy(10.dp)) {
            Text("${computer.name} has an older Graven, which can't do this.", style = MaterialTheme.typography.bodyMedium)
            MainButton("Update Graven on ${computer.name}") { computer.update(); studio.message = "${computer.name} gets the new version. Try again in two minutes."; studio.leaveLarger() }
        }
        missing.isNotEmpty() -> Column(inside, Arrangement.spacedBy(10.dp)) { Get(computer, tool, missing.sumOf { it.size }, missing.map { it.sha256 }) }
        else -> Sizes(studio, source, computer, tool)
    }
}

@Composable
private fun Get(computer: Computer, tool: Family, size: Long, files: List<String?>) {
    val downloads by computer.downloads.collectAsStateWithLifecycle()
    val coming = downloads.filter { it.sha256 in files }
    val short = size + computer.spare - computer.free
    when {
        coming.any { it.waits } -> {
            Text("${computer.name} gets ${tool.title}. This takes a while, and only this once.", style = MaterialTheme.typography.bodyMedium)
            val left = coming.sumOf { maxOf(0, it.size - it.bytes) }
            Bar(1 - left.toFloat() / maxOf(1, coming.sumOf { it.size }))
            Soft("${Downloader.bytes(left)} left")
        }
        coming.isNotEmpty() -> {
            Text(coming.firstNotNullOfOrNull { it.error } ?: "The download is paused.", style = MaterialTheme.typography.bodyMedium)
            MainButton("Go on") { coming.forEach { computer.resume(it.item.file) } }
        }
        else -> {
            Text("${tool.line} ${computer.name} has to download it first, and only this once.", style = MaterialTheme.typography.bodyMedium)
            if (short > 0) MainButton("Free ${Downloader.bytes(short)} on ${computer.name} first", enabled = false) {} else MainButton("Download to ${computer.name}", detail = Downloader.bytes(size)) { computer.get(tool, tool.variants.first()) }
        }
    }
}

@Composable
private fun Sizes(studio: Studio, source: Source, computer: Computer, tool: Family) {
    val sizes = remember(source, tool) { computer.outline.larger(tool, source.width, source.height) }
    if (sizes.isEmpty()) return Text("It is already as large as this can make it.", Modifier.padding(horizontal = 20.dp).padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium)
    // The first one that is really larger. The same size is a choice as well: it takes faults away.
    var at by remember(sizes) { mutableIntStateOf(sizes.indexOfFirst { it.second.width > source.width * 1.05 }.coerceAtLeast(0)) }
    val times = remember { studio.app.settings.times }
    fun time(i: Int): String {
        val known = times.factor(computer.clock(tool, sizes[i].first.id))
        val seconds = computer.outline.larger(tool, sizes[i].second, source.frames, known)
        return if (seconds > 0) (if (known == null) ", maybe " else ", about ") + about(seconds) else ""
    }
    sizes.forEachIndexed { i, (quality, size) ->
        Choice(if (size.width <= source.width * 1.05) "${quality.title}, the same size but cleaner" else quality.title, i == at, "${size.width} × ${size.height}${time(i)}") { at = i }
    }
    MainButton("Make it larger", Modifier.padding(horizontal = 20.dp).padding(top = 10.dp), detail = "on ${computer.name}") { studio.larger(source, computer, tool, sizes[at].second) }
}

package run.hexposure.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import run.hexposure.core.Civitai
import run.hexposure.data.Chip
import run.hexposure.place.Computer
import run.hexposure.place.Known
import run.hexposure.place.WebDoor

private const val GUIDE = "https://github.com/amiriteorg/graven/blob/main/station/README.md"

private fun about(known: Known): String = known.card + if (known.vram > 0) ", ${Math.round(known.vram / 1073741824.0)} GB" else ""

/** Shows where the work is done, and changes it. The small stone is hollow while a computer can't be reached. */
@Composable
fun PlaceChip(studio: Studio, over: Boolean = false) {
    val computers by studio.app.computers.collectAsStateWithLifecycle()
    val reach = (studio.place as? Computer)?.reach?.collectAsStateWithLifecycle()?.value
    var open by remember { mutableStateOf(false) }
    Box(
        Modifier.minimumInteractiveComponentSize().clip(Round).background(if (over) Ink.shade else Ink.veil).clickable(role = Role.Button, onClickLabel = "Change where the work is done") { open = true }, Alignment.Center,
    ) {
        Row(Modifier.heightIn(min = 40.dp).padding(start = 14.dp, end = 10.dp), Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
            val there = reach == null || reach == Computer.Reach.THERE
            Box(Modifier.size(8.dp).rotate(45f).then(if (there) Modifier.background(Ink.light) else Modifier.border(1.5.dp, Ink.soft)))
            Text(if (reach == Computer.Reach.LOOKING) "Looking for ${studio.place.name}" else studio.place.name, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            Icon(Icons.down, null, Modifier.size(18.dp), Ink.soft)
        }
    }
    if (open) Sheet("Where", { open = false }) {
        Choice("This phone", !studio.place.far, Chip.name) { studio.go(studio.app.here); open = false }
        for (one in computers) {
            val its by one.reach.collectAsStateWithLifecycle()
            Choice(one.name, one === studio.place, about(one.known) + if (its == Computer.Reach.AWAY) ", doesn't answer" else "") { studio.go(one); open = false }
        }
        Choice("Add a computer", false, if (computers.isEmpty()) "One with an NVIDIA graphics card is much faster than a phone." else null) { open = false; studio.screen = Screen.SETTINGS }
        Soft("Each place has its own models. Results always come to this phone.", Modifier.padding(horizontal = 20.dp, vertical = 10.dp))
    }
}

/** The part of the settings about computers. */
@Composable
fun Computers(studio: Studio) {
    val computers by studio.app.computers.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf<Computer?>(null) }
    var add by rememberSaveable { mutableStateOf(false) }
    Text("Your computers", Modifier.padding(top = 24.dp), style = MaterialTheme.typography.headlineSmall)
    Soft("A computer with an NVIDIA graphics card draws larger pictures and longer videos than a phone. Your words and pictures go to your own computer, encrypted, and nowhere else.")
    for (one in computers) {
        val reach by one.reach.collectAsStateWithLifecycle()
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { open = one }.heightIn(min = 64.dp).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(one.name, style = MaterialTheme.typography.titleMedium)
                Soft(about(one.known) + when (reach) { Computer.Reach.THERE -> if (one.plugged) ", ready" else ", ready, on battery"; Computer.Reach.LOOKING -> ", looking for it"; Computer.Reach.AWAY -> ", doesn't answer" })
            }
            Icon(Icons.next, null, Modifier.size(20.dp), Ink.soft)
        }
        Line()
    }
    QuietButton("Add a computer", Modifier.padding(top = 10.dp)) { add = true }
    if (add) AddComputer(studio, null) { add = false }
    open?.let { About(studio, it) { open = null } }
}

@Composable
private fun About(studio: Studio, one: Computer, close: () -> Unit) = Sheet(one.name, close) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val reach by one.reach.collectAsStateWithLifecycle()
    val why by one.trouble.collectAsStateWithLifecycle()
    var sure by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(10.dp)) {
        Soft(listOf(about(one.known), one.key.removePrefix("https://")).joinToString(" · "))
        if (reach == Computer.Reach.AWAY) Text(why.orEmpty(), style = MaterialTheme.typography.bodyMedium)
        if (reach == Computer.Reach.THERE) {
            one.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            val update = { one.update(); studio.message = "${one.name} gets the new version. It is back in a minute or two."; close() }
            if (one.old) MainButton("Update Graven on ${one.name}", onClick = update) else QuietButton("Update Graven there", Modifier.fillMaxWidth(), onClick = update)
            QuietButton("Free its memory", Modifier.fillMaxWidth()) { one.rest(); studio.message = "The model is put away."; close() }
            QuietButton("Copy its report", Modifier.fillMaxWidth()) {
                scope.launch {
                    val text = withContext(Dispatchers.IO) { one.report() }
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Graven", text))
                    studio.message = "Copied."
                }
            }
        }
        QuietButton(if (sure) "Really remove? Its models stay there" else "Remove from this phone", Modifier.fillMaxWidth()) { if (sure) { studio.forget(one); close() } else sure = true }
    }
}

/** Adds a computer by its address. With `offered` the address came from a link, so the user has to agree first. */
@Composable
fun AddComputer(studio: Studio, offered: String?, close: () -> Unit) = Sheet(if (offered == null) "Add a computer" else "Use this computer?", close) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun look(from: String) {
        busy = true
        error = null
        scope.launch {
            try {
                val known = withContext(Dispatchers.IO) { Computer.meet(WebDoor.address(from)) }
                studio.add(known)
                close()
            } catch (e: java.net.UnknownHostException) {
                error = "This address can't be found. Is Tailscale switched on, on this phone?"
            } catch (e: java.net.SocketTimeoutException) {
                error = "The computer doesn't answer. Is it switched on and awake?"
            } catch (e: Exception) {
                error = e.message ?: "That did not work."
            }
            busy = false
        }
    }
    Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(12.dp)) {
        if (offered == null) {
            Text("It needs Windows, an NVIDIA graphics card, for video with 12 GB or more, and Tailscale, which connects your own devices. One command installs the rest.", style = MaterialTheme.typography.bodyMedium)
            QuietButton("Show me how", Modifier.fillMaxWidth()) { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GUIDE))) }
            Field(text, "Its address, such as pc.name.ts.net", keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false), actions = KeyboardActions(onGo = { look(text) })) { text = it }
        } else {
            Text(offered.removePrefix("https://"), style = MaterialTheme.typography.titleMedium)
            Text("Only agree if this is your own computer. It gets the words and pictures of what you make there, and your keys for Hugging Face and Civitai when it downloads something for you.", style = MaterialTheme.typography.bodyMedium)
        }
        error?.let { Text(it, color = Ink.alarm, style = MaterialTheme.typography.bodyMedium) }
        MainButton(if (busy) "Looking for it" else if (offered == null) "Add it" else "It is mine, use it", enabled = !busy && (offered != null || text.isNotBlank())) { look(offered ?: text) }
        if (offered != null) QuietButton("No", Modifier.fillMaxWidth(), onClick = close)
    }
}

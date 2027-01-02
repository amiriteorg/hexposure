package run.hexposure.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.long
import run.hexposure.BuildConfig
import run.hexposure.core.Civitai
import run.hexposure.core.Downloader
import run.hexposure.data.Chip
import run.hexposure.data.Settings

@Composable
fun SettingsScreen(studio: Studio) {
    val settings = studio.app.settings
    val context = LocalContext.current
    val engine by studio.app.engine.state.collectAsStateWithLifecycle()
    var npu by remember { mutableStateOf(settings.npu ?: (Chip.npu != null)) }
    var photos by remember { mutableStateOf(settings.saveToPhotos) }
    var adult by remember { mutableStateOf(settings.adult) }
    var age by remember { mutableStateOf(false) }
    val memory = remember { studio.app.phone().gigabytes }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            IconButton(Icons.back, "Back") { studio.screen = Screen.CREATE }
            Text("Settings", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 20.dp), Arrangement.spacedBy(4.dp)) {
            Text("This phone", style = MaterialTheme.typography.headlineSmall)
            Text("${Chip.name}, ${Math.round(memory)} GB memory", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
            Soft(
                when {
                    "HTP0" in engine.devices -> "The AI processor is ready."
                    Chip.npu != null -> "The engine has not reported the AI processor. It may be blocked by this phone's system."
                    else -> "Graven has no programs for this phone's AI processor. Everything runs on the main processor, which is very slow."
                },
            )
            if (Chip.npu != null) Toggle("Use the AI processor", "Much faster. Turn it off only to find out where a problem comes from.", npu) { npu = it; settings.npu = it; studio.app.engine.rest() } else Gap(12.dp)
            Line()

            Suggestions(studio)

            val stays = remember { mutableStateOf(mayStay(context)) }
            LifecycleResumeEffect(Unit) { stays.value = mayStay(context); onPauseOrDispose {} }
            if (!stays.value) Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 16.dp)) {
                    Text("Go on in the background", style = MaterialTheme.typography.titleMedium)
                    Soft("This phone may stop long work when the screen goes dark.")
                }
                QuietButton("Allow") { askToStay(context) }
            } else Soft("Work goes on in the background.", Modifier.padding(vertical = 14.dp))
            Line()

            Computers(studio)

            Text("Your keys", Modifier.padding(top = 24.dp), style = MaterialTheme.typography.headlineSmall)
            Soft("They are locked on this phone and are only sent to their own site, and to your own computer while it downloads something for you.")
            Key(studio, "hf", "Hugging Face token", "Needed for models whose makers want you to agree first.", "https://huggingface.co/settings/tokens")
            Key(studio, "civitai", "Civitai key", "Civitai wants it for most downloads. It also works on Civitai Red.", "https://civitai.com/user/account")

            Text("What you see", Modifier.padding(top = 24.dp), style = MaterialTheme.typography.headlineSmall)
            Toggle("Save to my photos", "Every result also goes into the phone's photo app.", photos) { photos = it; settings.saveToPhotos = it }
            Line()
            Toggle("Show models for adults", "Only on Civitai Red. Off until you say that you are 18 or older.", adult) { if (it) age = true else { adult = false; settings.adult = false } }
            Line()

            Text("When something goes wrong", Modifier.padding(top = 24.dp), style = MaterialTheme.typography.headlineSmall)
            Soft("The engine keeps a report of what it did last. It holds your words, but nothing is sent anywhere.")
            Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(8.dp)) {
                QuietButton("Copy the report") {
                    val text = listOf("Graven ${BuildConfig.VERSION_NAME}", Chip.name, android.os.Build.DISPLAY, engine.version, engine.devices, engine.now?.error.orEmpty(), studio.app.engine.report()).joinToString("\n")
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Graven", text.takeLast(100_000)))
                    studio.message = "Copied."
                }
                QuietButton("Free the memory") { studio.app.engine.rest(); studio.message = "The model is put away." }
            }
            Soft(
                "Graven ${BuildConfig.VERSION_NAME}. Free software under the GPL 3. Built on stable-diffusion.cpp, llama.cpp and ggml, with the Hexagon work of happyyzy and others, under the MIT licence. The letters are Mona Sans by GitHub, under the Open Font License. Each model has its own licence, shown before you download it.",
                Modifier.padding(top = 28.dp, bottom = 20.dp),
            )
        }
    }
    if (age) Sheet("Are you 18 or older?", { age = false }) {
        Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(10.dp)) {
            Text("Civitai Red has models and pictures with nudity. Never make sexual pictures of real people who did not agree, or of anybody under 18. That is a crime.", style = MaterialTheme.typography.bodyMedium)
            MainButton("I am 18 or older") { adult = true; settings.adult = true; age = false }
            QuietButton("No", Modifier.fillMaxWidth()) { age = false }
        }
    }
}

/** The small language model on this phone: the way to get it, or whether it makes suggestions while somebody types. */
@Composable
private fun Suggestions(studio: Studio) {
    val app = studio.app
    val writer = app.catalogue.writer ?: return
    val items by app.models.collectAsStateWithLifecycle()
    val downloads by app.downloads.items.collectAsStateWithLifecycle()
    var guess by remember { mutableStateOf(app.settings.guess) }
    val here = remember(items) { app.library.of(writer.file) != null }
    if (here) Toggle("Suggest words while you type", "In grey, after what you wrote. Tap them to take them. They come from this phone, also when your computer draws.", guess) { guess = it; app.settings.guess = it; if (!it) app.words.rest() }
    else Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text("Suggest words while you type", style = MaterialTheme.typography.titleMedium)
            Soft("A small language model on this phone. It also writes your sentence out for the models here. Nothing you type leaves the phone.")
        }
        if (downloads.any { it.waits && it.sha256 == writer.file.sha256 }) Soft("Coming")
        else QuietButton("Get ${Downloader.bytes(writer.file.size)}") { app.downloads.add(writer) }
    }
    Line()
}

@Composable
private fun Key(studio: Studio, name: String, title: String, line: String, page: String) {
    val settings = studio.app.settings
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var has by remember { mutableStateOf(settings.has(name)) }
    var text by remember { mutableStateOf("") }
    fun keep() { if (text.isNotBlank()) { settings.setKey(name, text); has = true; text = ""; studio.message = "$title saved." }; focus.clearFocus() }
    Column(Modifier.padding(top = 14.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Soft(line)
        if (has) Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Soft("Saved", Modifier.weight(1f), MaterialTheme.typography.bodyMedium)
            QuietButton("Remove") { settings.setKey(name, ""); has = false }
        } else {
            Field(text, "Paste it here", keyboard = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, autoCorrectEnabled = false), actions = KeyboardActions(onDone = { keep() })) { text = it }
            Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
                QuietButton("Save", enabled = text.isNotBlank()) { keep() }
                QuietButton("Get one") { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) }
            }
        }
    }
}

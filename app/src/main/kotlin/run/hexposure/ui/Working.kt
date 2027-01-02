package run.hexposure.ui

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import run.hexposure.data.Progress
import run.hexposure.engine.JobState
import run.hexposure.engine.Stage
import run.hexposure.place.Place

/** What goes on while another tab is open. Each line leads to the tab where it belongs. */
@Composable
fun Working(studio: Studio) {
    val computers by studio.app.computers.collectAsStateWithLifecycle()
    LaunchedEffect(studio.screen) { if (studio.screen == Screen.CREATE) studio.fresh = null }
    val made = studio.fresh
    if (studio.screen != Screen.CREATE && made != null) {
        Strip(if (made.video) "Your video is ready" else "Your picture is ready", made.wish?.prompt.orEmpty().ifBlank { "Tap to see it" }, 1f) { studio.screen = Screen.CREATE }
    }
    for (place in listOf(studio.app.here) + computers) key(place.key) { Working(studio, place) }
}

@Composable
private fun Working(studio: Studio, place: Place) {
    val engine by place.state.collectAsStateWithLifecycle()
    val downloads by place.downloads.collectAsStateWithLifecycle()
    val shown = place === studio.place
    val where = if (place.far) "${place.name} · " else ""
    fun open(screen: Screen) { studio.go(place); studio.screen = screen }
    if (studio.screen != Screen.CREATE || !shown) {
        val job = engine.now?.takeIf { !it.over }
        if (job != null) {
            val clock = clock(job)
            val left = timeLeft(job, clock)
            Strip(job.title, where + stageText(job) + (if (left > 3) " · about ${about(left)} left" else ""), partDone(job, clock)) { open(Screen.CREATE) }
        } else if (engine.now?.stage == Stage.FAILED && studio.fresh == null) {
            Strip("It did not work", where + (engine.now?.error ?: "Tap to see why"), 0f) { open(Screen.CREATE) }
        }
    }
    val waits = downloads.filter { it.waits }
    if ((studio.screen != Screen.MODELS || !shown) && waits.isNotEmpty()) {
        val now = waits.firstOrNull { it.progress != Progress.WAITING } ?: waits.first()
        val total = waits.sumOf { it.size }
        val left = waits.sumOf { maxOf(0, it.size - it.bytes) }
        val text = when {
            now.progress == Progress.CHECKING -> "Checking that nothing is damaged"
            now.speed > 0 -> "Downloading, about ${about(left.toDouble() / now.speed)} left" + if (waits.size > 1) " · ${waits.size} files" else ""
            else -> "Connecting"
        }
        Strip(now.item.title, where + text, if (total > 0) (1 - left.toDouble() / total).toFloat() else null) { open(Screen.MODELS) }
    }
}

@Composable
private fun Strip(title: String, line: String, part: Float?, open: () -> Unit) = Column(Modifier.fillMaxWidth()) {
    Bar(part)
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = open).heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Soft(line, lines = 1)
        }
        Icon(Icons.next, null, Modifier.size(20.dp), Ink.soft)
    }
}

/** Asked once, when the first long work begins. Some phones, OnePlus among them, otherwise end it in the background. */
@Composable
fun AskToStay(studio: Studio) {
    val context = LocalContext.current
    val engine by studio.app.engine.state.collectAsStateWithLifecycle()
    val downloads by studio.app.downloads.items.collectAsStateWithLifecycle()
    var asked by remember { mutableStateOf(studio.app.settings.askedToStay || mayStay(context)) }
    if (asked || engine.now?.over != false && downloads.none { it.waits }) return
    val done = { asked = true; studio.app.settings.askedToStay = true }
    Sheet("Go on in the background?", done) {
        Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(10.dp)) {
            Text("Videos and downloads take a while. To save power, your phone may stop them when you use another app or the screen goes dark. Allow Graven to go on, and it tells you when something is ready.", style = MaterialTheme.typography.bodyMedium)
            MainButton("Allow it") { done(); askToStay(context) }
            QuietButton("Not now", Modifier.fillMaxWidth(), onClick = done)
        }
    }
}

fun mayStay(context: Context): Boolean = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

@SuppressLint("BatteryLife") // Work that the user started and waits for.
fun askToStay(context: Context) {
    try {
        context.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }
}

/** Seconds since the last report. The engine only reports between steps, so a clock runs here. */
@Composable
fun clock(job: JobState): Double {
    var clock by remember(job.id, job.step, job.stage) { mutableDoubleStateOf(0.0) }
    LaunchedEffect(job.id, job.step, job.stage, job.resting) { while (!job.resting) { delay(1000); clock += 1.0 } }
    return clock
}

fun partDone(job: JobState, clock: Double): Float? =
    if (job.steps > 0) ((job.step + if (job.stepSeconds > 0) minOf(0.95, clock / job.stepSeconds) else 0.0) / job.steps).toFloat() else null

/** Until the whole job is over. The steps say only how long this part takes, and after the last step comes the work of turning it into a video. */
fun timeLeft(job: JobState, clock: Double): Double {
    // Saving and fetching take seconds, whatever was expected of the whole job.
    if (job.resting || job.stage == Stage.SAVING || job.stage == Stage.SENDING || job.stage == Stage.FETCHING) return 0.0
    val steps = if (job.stepSeconds > 0 && job.steps > 0) job.stepSeconds * (job.steps - job.step) - clock else 0.0
    return maxOf(steps, job.expected - (job.seconds - job.rested) - clock)
}

fun stageText(job: JobState): String = if (job.resting) "Waiting for the phone to cool down" + (job.degrees?.let { ", ${it.toInt()} °C now" } ?: "") else when (job.stage) {
    Stage.LOADING -> "Loading the model" + if (job.steps > 0) ", ${job.step * 100 / job.steps}%" else ""
    Stage.READING -> "Reading your words"
    Stage.DRAWING -> if (job.steps > 0) "Drawing, step ${minOf(job.step + 1, job.steps)} of ${job.steps}" else "Drawing"
    Stage.REFINING -> if (job.steps > 0) "Adding detail, step ${minOf(job.step + 1, job.steps)} of ${job.steps}" else "Adding detail"
    Stage.DECODING -> if (job.video) "Turning it into a video" else "Turning it into a picture"
    Stage.SENDING -> "Sending it to the computer" + if (job.step > 0) ", ${job.step}%" else ""
    Stage.FETCHING -> "Bringing it to this phone" + if (job.step > 0) ", ${job.step}%" else ""
    else -> "Saving"
}

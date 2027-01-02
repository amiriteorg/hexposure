package run.hexposure.ui

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import kotlinx.coroutines.flow.first
import run.hexposure.data.Settings
import run.hexposure.engine.JobState
import run.hexposure.engine.Stage
import run.hexposure.place.Place

/** What other places do while this one is shown, each with its own small mark. A tap goes there. */
@Composable
fun Working(studio: Studio) {
    val computers by studio.app.computers.collectAsStateWithLifecycle()
    for (place in listOf(studio.app.here) + computers) if (place !== studio.place) key(place.key) { Elsewhere(studio, place) }
}

@Composable
private fun Elsewhere(studio: Studio, place: Place) {
    val watch = studio.watch(place)
    val job = watch.job?.takeIf { !it.over } ?: return
    // Nobody looks at it closely, so four times a second is enough.
    LaunchedEffect(watch) { while (true) { delay(250); watch.frame(0.25) } }
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button) { studio.go(place); studio.screen = Screen.CREATE }.heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 8.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        SmallMark(28.dp) { watch.part }
        Column(Modifier.weight(1f)) {
            Text(job.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Soft("${place.name}: " + (watch.count?.let { "${it.first} ${it.second} left" } ?: stageText(job)), lines = 1)
        }
        Icon(Icons.next, null, Modifier.size(20.dp), Ink.soft)
    }
}

/** How much of the downloads of all places is done. Null when there are none. */
@Composable
fun downloading(studio: Studio): Float? {
    val computers by studio.app.computers.collectAsStateWithLifecycle()
    var all = 0L
    var left = 0L
    for (place in listOf(studio.app.here) + computers) key(place.key) {
        val some by place.downloads.collectAsStateWithLifecycle()
        for (one in some) if (one.waits) { all += one.size; left += maxOf(0, one.size - one.bytes) }
    }
    return if (all > 0) (1 - left.toDouble() / all).toFloat() else null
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

fun stageText(job: JobState): String = if (job.resting) "Waiting for the phone to cool down" + (job.degrees?.let { ", ${it.toInt()} °C now" } ?: "") else when (job.stage) {
    Stage.WAITING -> "Waiting for its turn"
    Stage.LOADING -> "Getting the model ready"
    Stage.READING -> "Reading your words"
    Stage.DRAWING -> "Drawing"
    Stage.REFINING -> "Drawing it sharper"
    Stage.DECODING -> "Putting it together"
    Stage.SENDING -> "Sending it to the computer" + if (job.step > 0) ", ${job.step}%" else ""
    Stage.FETCHING -> "Bringing it to this phone"
    else -> "Saving"
}

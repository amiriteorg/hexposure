package run.hexposure

import android.Manifest
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.IOException
import kotlin.math.max
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import run.hexposure.data.Gallery
import run.hexposure.engine.Stage
import run.hexposure.place.Computer
import run.hexposure.place.WebDoor
import run.hexposure.ui.AddComputer
import run.hexposure.ui.AskToStay
import run.hexposure.ui.Bar
import run.hexposure.ui.CreateScreen
import run.hexposure.ui.GalleryScreen
import run.hexposure.ui.GravenTheme
import run.hexposure.ui.Icons
import run.hexposure.ui.Ink
import run.hexposure.ui.Larger
import run.hexposure.ui.Line
import run.hexposure.ui.LocalGround
import run.hexposure.ui.ModelsScreen
import run.hexposure.ui.Photo
import run.hexposure.ui.Round
import run.hexposure.ui.Screen
import run.hexposure.ui.SettingsScreen
import run.hexposure.ui.Stone
import run.hexposure.ui.Studio
import run.hexposure.ui.Viewer
import run.hexposure.ui.Working
import run.hexposure.ui.downloading

class MainActivity : ComponentActivity() {
    private val studio: Studio by viewModels()
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(saved: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(saved)
        if (saved == null) take(intent)
        setContent {
            val state by studio.place.state.collectAsStateWithLifecycle()
            val working = state.now?.over == false && state.now?.resting != true
            LaunchedEffect(working) {
                // Watching a picture appear should not end with a dark screen.
                if (working) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (working && Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            GravenTheme { Frame(studio) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    override fun onStart() {
        super.onStart()
        studio.wake()
    }

    override fun onStop() {
        super.onStop()
        studio.sleep()
    }

    /** Photos and links that other apps share with this one. */
    private fun take(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW && intent.scheme in setOf("graven", "hexposure")) {
            studio.offer = try { WebDoor.address(intent.data?.getQueryParameter("at").orEmpty()) } catch (e: java.io.IOException) { studio.message = e.message; null }
            return
        }
        if (intent?.action != Intent.ACTION_SEND) return
        if (intent.type?.startsWith("image/") == true) {
            @Suppress("DEPRECATION")
            val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: return
            studio.give("start", uri)
            studio.screen = Screen.CREATE
        } else if (intent.type?.startsWith("video/") == true) {
            @Suppress("DEPRECATION")
            studio.larger(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: return)
        } else intent.getStringExtra(Intent.EXTRA_TEXT)?.let {
            studio.link = it
            studio.screen = Screen.MODELS
        }
    }
}

@Composable
private fun Frame(studio: Studio) {
    val make = studio.screen == Screen.CREATE
    val ground by animateColorAsState(if (make) studio.tint else Ink.ground, tween(if (make) 700 else 200), label = "ground")
    CompositionLocalProvider(LocalGround provides ground) {
        Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = ground, contentColor = Ink.text) {
            val tabs = rememberSaveableStateHolder()
            Column(Modifier.fillMaxSize().imePadding()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    // Each tab stays where it was while another one is open. Each place has other models, so nothing of one may stay open over the other.
                    AnimatedContent(studio.screen, Modifier.fillMaxSize(), { fadeIn(tween(160)) togetherWith fadeOut(tween(90)) }, label = "tab") { here ->
                        tabs.SaveableStateProvider(here.name + studio.place.key) {
                            when (here) {
                                Screen.CREATE -> CreateScreen(studio)
                                Screen.GALLERY -> GalleryScreen(studio)
                                Screen.MODELS -> ModelsScreen(studio)
                                Screen.SETTINGS -> SettingsScreen(studio)
                            }
                        }
                    }
                }
                if (WindowInsets.ime.getBottom(LocalDensity.current) == 0) Working(studio)
                Dock(studio)
            }
            AnimatedVisibility(studio.open != null, enter = fadeIn(tween(160)) + scaleIn(tween(200), 0.97f), exit = fadeOut(tween(120))) {
                // While it goes away it still shows what it showed.
                val made = remember { mutableStateOf(studio.open) }
                studio.open?.let { made.value = it }
                made.value?.let { Viewer(studio, it) }
            }
            Box(Modifier.fillMaxSize().statusBarsPadding(), Alignment.TopCenter) {
                val text = studio.message
                var last by remember { mutableStateOf("") }
                if (text != null) last = text
                LaunchedEffect(text) { if (text != null) { delay(maxOf(4000L, text.length * 60L)); if (studio.message == text) studio.message = null } }
                AnimatedVisibility(text != null, enter = fadeIn(tween(160)) + slideInVertically(tween(220)) { -it / 2 }, exit = fadeOut(tween(160))) {
                    Text(
                        last, Modifier.padding(horizontal = 16.dp, vertical = 8.dp).widthIn(max = 560.dp).clip(Round).background(Ink.text).clickable { studio.message = null }.padding(horizontal = 18.dp, vertical = 13.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        color = Ink.ground, style = MaterialTheme.typography.titleSmall,
                    )
                }
            }
        }
        AskToStay(studio)
        Larger(studio)
        studio.offer?.let { AddComputer(studio, it) { studio.offer = null } }
        BackHandler(!make && studio.open == null) { studio.screen = Screen.CREATE }
    }
}

/** What is always there: the pictures on the left, the models on the right, and the button between them. It keeps its place on every screen. */
@Composable
private fun Dock(studio: Studio) {
    val place = studio.place
    val watch = studio.watch(place)
    val engine by place.state.collectAsStateWithLifecycle()
    val items by studio.app.gallery.items.collectAsStateWithLifecycle()
    val reach = (place as? Computer)?.reach?.collectAsStateWithLifecycle()?.value
    val focus = LocalFocusManager.current
    val here = studio.screen
    val job = watch.job?.takeIf { !it.over }
    Column(Modifier.fillMaxWidth()) {
        if (here != Screen.CREATE) Line()
        Row(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 480.dp).fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 6.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Side(here == Screen.GALLERY, "Gallery", { studio.screen = if (here == Screen.GALLERY) Screen.CREATE else Screen.GALLERY }) {
                val last = items.firstOrNull()
                if (last == null) Icon(Icons.gallery, null, Modifier.size(26.dp), Ink.text) else Crossfade(studio.app.gallery.small(last).path, Modifier.size(48.dp).clip(RoundedCornerShape(11.dp)), tween(300), "last") { Photo(it, Modifier.fillMaxSize(), 200) }
            }
            Stone(
                watch, if (here != Screen.CREATE) "Back to what you make" else if (job != null && !studio.composing) "Write the next one" else if (job != null) "Add it to the queue" else "Make it",
                reach != Computer.Reach.AWAY || here != Screen.CREATE,
            ) { focus.clearFocus(); studio.press() }
            if (job != null && here == Screen.CREATE && job.stage != Stage.FETCHING) Side(false, "Stop", studio::stop) { Icon(Icons.close, null, Modifier.size(26.dp), Ink.text) }
            else {
                val part = downloading(studio)
                Side(here == Screen.MODELS, if (part == null) "Models" else "Models, ${(part * 100).toInt()} percent downloaded", { studio.screen = if (here == Screen.MODELS) Screen.CREATE else Screen.MODELS }) {
                    Icon(Icons.models, null, Modifier.size(26.dp), Ink.text)
                    if (part != null) Bar(part, Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp).width(28.dp).clip(RoundedCornerShape(1.dp)), 2.5.dp)
                }
            }
        }
    }
}

@Composable
private fun Side(on: Boolean, label: String, onClick: () -> Unit, content: @Composable BoxScope.() -> Unit) = Box(
    Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).then(if (on) Modifier.border(1.5.dp, Ink.light, RoundedCornerShape(14.dp)) else Modifier)
        .selectable(on, role = Role.Tab, onClick = onClick).semantics { contentDescription = label }, Alignment.Center, content = content,
)

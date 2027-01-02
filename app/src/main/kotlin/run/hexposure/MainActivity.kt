package run.hexposure

import android.Manifest
import android.content.Intent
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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import run.hexposure.place.WebDoor
import run.hexposure.ui.AddComputer
import run.hexposure.ui.AskToStay
import run.hexposure.ui.CreateScreen
import run.hexposure.ui.GalleryScreen
import run.hexposure.ui.GravenTheme
import run.hexposure.ui.Icons
import run.hexposure.ui.Ink
import run.hexposure.ui.Larger
import run.hexposure.ui.Line
import run.hexposure.ui.ModelsScreen
import run.hexposure.ui.Round
import run.hexposure.ui.Screen
import run.hexposure.ui.SettingsScreen
import run.hexposure.ui.Studio
import run.hexposure.ui.Working

class MainActivity : ComponentActivity() {
    private val studio: Studio by viewModels()
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(saved: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(saved)
        if (saved == null) take(intent)
        setContent {
            val state by studio.place.state.collectAsStateWithLifecycle()
            val working = state.now?.over == false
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
private fun Frame(studio: Studio) = Surface(color = Ink.ground, contentColor = Ink.text) {
    Box(Modifier.fillMaxSize().statusBarsPadding()) {
        val tabs = rememberSaveableStateHolder()
        val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        Column(Modifier.fillMaxSize().imePadding()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                // Each tab stays where it was while another one is open.
                val here = studio.screen
                // Each place has other models, so nothing of one may stay open over the other.
                tabs.SaveableStateProvider(here.name + studio.place.key) {
                    when (here) {
                        Screen.CREATE -> CreateScreen(studio)
                        Screen.GALLERY -> GalleryScreen(studio)
                        Screen.MODELS -> ModelsScreen(studio)
                        Screen.SETTINGS -> SettingsScreen(studio)
                    }
                }
            }
            if (!typing) {
                Working(studio)
                Line()
                Row(Modifier.fillMaxWidth().navigationBarsPadding(), Arrangement.SpaceAround) {
                    for (screen in Screen.entries) {
                        val on = screen == studio.screen
                        val icon = when (screen) { Screen.CREATE -> Icons.create; Screen.GALLERY -> Icons.gallery; Screen.MODELS -> Icons.models; Screen.SETTINGS -> Icons.settings }
                        Column(
                            Modifier.weight(1f).selectable(on, role = Role.Tab) { studio.screen = screen }.heightIn(min = 60.dp).padding(vertical = 8.dp),
                            Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
                        ) {
                            Icon(icon, null, Modifier.size(22.dp), if (on) Ink.light else Ink.soft)
                            Text(screen.title, color = if (on) Ink.text else Ink.soft, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
        studio.message?.let { text ->
            LaunchedEffect(text) { delay(5000); if (studio.message == text) studio.message = null }
            Text(
                text, Modifier.align(Alignment.TopCenter).padding(16.dp).clip(Round).background(Ink.text).padding(horizontal = 18.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                color = Ink.ground, style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    AskToStay(studio)
    Larger(studio)
    studio.offer?.let { AddComputer(studio, it) { studio.offer = null } }
    BackHandler(studio.screen != Screen.CREATE) { studio.screen = Screen.CREATE }
}

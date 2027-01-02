package run.hexposure.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import run.hexposure.core.Fit
import run.hexposure.core.Search
import run.hexposure.data.Clip
import run.hexposure.data.Pictures
import run.hexposure.data.Sources
import run.hexposure.engine.Made

/** Everything that was made, edge to edge and in its own shapes. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GalleryScreen(studio: Studio) {
    val all by studio.app.gallery.items.collectAsStateWithLifecycle()
    var only by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var seek by rememberSaveable { mutableStateOf<String?>(null) }
    val items = remember(all, only, seek) { all.filter { (only == null || it.video == only) && (seek.isNullOrBlank() || seek!!.trim().split(' ').all { word -> word in it.wish?.prompt.orEmpty().lowercase() || word in it.model.lowercase() }) } }
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(Modifier.fillMaxSize()) {
        if (items.isEmpty()) Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            SmallMark(72.dp, color = Ink.light.copy(alpha = 0.25f))
            Gap(20.dp)
            Text(if (all.isEmpty()) "What you make appears here" else "Nothing found", style = MaterialTheme.typography.titleMedium)
            if (all.isEmpty()) Soft("It stays on this phone until you share or save it.", Modifier.padding(top = 4.dp))
        } else LazyVerticalStaggeredGrid(StaggeredGridCells.Adaptive(160.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(top = top + 68.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalItemSpacing = 3.dp) {
            items(items, key = { it.id }) { item ->
                Box(Modifier.fillMaxWidth().aspectRatio((item.width.toFloat() / item.height).coerceIn(0.5f, 2.2f)).clickable(role = Role.Button, onClickLabel = "Open") { studio.open = item }) {
                    Photo(studio.app.gallery.small(item).path, Modifier.fillMaxSize(), 450, label = item.wish?.prompt ?: if (item.video) "A video" else "A picture")
                    if (item.video) Text(
                        "0:%02d".format(Math.round(item.frames.toFloat() / maxOf(1, item.fps))), Modifier.align(Alignment.BottomStart).padding(8.dp).background(Ink.shade, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        if (all.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().height(top + 40.dp).background(Brush.verticalGradient(0f to Color(0x80000000), 1f to Color.Transparent)))
            Row(Modifier.fillMaxWidth().padding(top = top).padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                val words = seek
                if (words == null) {
                    Tabs(listOf(null to "All", true to "Videos", false to "Pictures"), only, Modifier.background(Ink.shade, Round)) { only = it }
                    Spacer(Modifier.weight(1f))
                } else Box(Modifier.weight(1f).background(Ink.raised, Round).padding(horizontal = 14.dp)) { Field(words, "What was it about?", line = false) { seek = it } }
                IconButton(if (words == null) Icons.search else Icons.close, if (words == null) "Search" else "End the search", over = true) { seek = if (words == null) "" else null }
            }
        }
    }
}

/** One result over the whole screen. A swipe shows the next one, and a tap takes everything else away. */
@Composable
fun Viewer(studio: Studio, first: Made) {
    val all by studio.app.gallery.items.collectAsStateWithLifecycle()
    val items = all.ifEmpty { listOf(first) }
    val pages = rememberPagerState(items.indexOfFirst { it.id == first.id }.coerceAtLeast(0)) { items.size }
    val made = items.getOrNull(pages.currentPage) ?: return
    var bare by rememberSaveable { mutableStateOf(false) }
    var near by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var before by remember(made.id) { mutableStateOf(false) }
    var where by remember { mutableFloatStateOf(0f) }
    val context = LocalContext.current
    BackHandler { studio.open = null }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pages, Modifier.fillMaxSize(), userScrollEnabled = !near, pageSpacing = 12.dp, key = { items.getOrNull(it)?.id ?: it }) { at ->
            val one = items[at]
            val ratio = one.width.toFloat() / one.height
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                val path = studio.app.gallery.file(one).path
                if (!one.video) {
                    Closer(path, one.wish?.prompt, at == pages.currentPage, { near = it }) { bare = !bare }
                    if (at == pages.settledPage && !near) studio.before(one)?.let { Box(Modifier.aspectRatio(ratio)) { Was(it, before) } }
                }
                else Box(Modifier.aspectRatio(ratio).semantics { contentDescription = "Video: " + one.wish?.prompt.orEmpty() }) {
                    Photo(studio.app.gallery.small(one).path, Modifier.fillMaxSize(), 1100)
                    if (at == pages.settledPage) Changed(studio.before(one), before, true, false, { where }, { where = it }, path) { bare = !bare }
                }
            }
        }
        AnimatedVisibility(!bare, Modifier.align(Alignment.TopStart), enter = fadeIn(tween(150)), exit = fadeOut(tween(120))) {
            Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(0f to Color(0x99000000), 1f to Color.Transparent)).statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(Icons.back, "Back", over = true) { studio.open = null }
                Spacer(Modifier.weight(1f))
                if (studio.before(made) != null) { Peek(before) { before = it }; Spacer(Modifier.width(8.dp)) }
                IconButton(Icons.more, "More", over = true) { more = true }
            }
        }
        AnimatedVisibility(!bare, Modifier.align(Alignment.BottomStart), enter = fadeIn(tween(150)), exit = fadeOut(tween(120))) {
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(0f to Color.Transparent, 0.35f to Color(0xB3000000), 1f to Color(0xE6000000))).navigationBarsPadding().padding(top = 40.dp, bottom = 8.dp)) {
                made.wish?.prompt?.takeIf { it.isNotBlank() }?.let { Text(it, Modifier.fillMaxWidth().clickable(onClickLabel = "Show everything about it") { more = true }.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), Arrangement.SpaceEvenly) {
                    if (made.video) {
                        Act(Icons.move, "Go on") { studio.use(made, "start", true) }
                        if (studio.films) Act(Icons.change, "Edit") { studio.edit(made) }
                    } else {
                        Act(Icons.move, "Animate") { studio.use(made, "start", true) }
                        Act(Icons.change, "Edit") { studio.use(made, "reference", false) }
                    }
                    Act(Icons.larger, "Larger") { studio.larger(made) }
                    Act(Icons.save, "Save") { studio.save(made) }
                    Act(Icons.share, "Share") { context.startActivity(studio.app.gallery.share(made)) }
                }
            }
        }
    }
    if (more) About(studio, made) { more = false }
}

@Composable
private fun RowScope.Act(icon: ImageVector, label: String, onClick: () -> Unit) = Column(
    Modifier.weight(1f).clip(Round).clickable(role = Role.Button, onClick = onClick).heightIn(min = 64.dp).padding(vertical = 8.dp), Arrangement.spacedBy(5.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
) {
    Icon(icon, null, Modifier.size(24.dp), Ink.text)
    Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
}

/** How a result was made, and what is done less often. */
@Composable
private fun About(studio: Studio, made: Made, close: () -> Unit) = Sheet(made.model.ifEmpty { "Graven" }, close) {
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
    var sure by remember(made.id) { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(12.dp)) {
        Soft(
            listOfNotNull(
                "${made.width} × ${made.height}", if (made.video) "${Math.round(made.frames.toFloat() / maxOf(1, made.fps))} seconds" else null, "made in ${about(made.seconds)}" + made.place?.let { " on $it" }.orEmpty(),
                made.wish?.loras?.takeIf { it.isNotEmpty() }?.joinToString(" and ", "with ") { it.title }, made.seed.takeIf { it >= 0 }?.let { "seed $it" },
            ).joinToString(", "),
            style = MaterialTheme.typography.bodyMedium,
        )
        made.wish?.prompt?.takeIf { it.isNotBlank() }?.let { Said("You wrote", it) { clipboard.setPrimaryClip(ClipData.newPlainText("Graven", it)); studio.message = "Copied." } }
        made.words?.takeIf { it.isNotBlank() && it != made.wish?.prompt }?.let { Said("The model read", it) { clipboard.setPrimaryClip(ClipData.newPlainText("Graven", it)); studio.message = "Copied." } }
        if (made.wish != null) QuietButton("Use these settings again", Modifier.fillMaxWidth()) { studio.again(made); close() }
        QuietButton(if (sure) "Really delete it?" else "Delete", Modifier.fillMaxWidth()) { if (sure) { close(); studio.delete(made) } else sure = true }
    }
}

@Composable
private fun Said(title: String, text: String, copy: () -> Unit) = Column(Modifier.fillMaxWidth().clip(Round).clickable(role = Role.Button, onClickLabel = "Copy", onClick = copy)) {
    Soft(title)
    Text(text, style = MaterialTheme.typography.bodyMedium)
}

/** A picture that two fingers or a double tap bring closer. While it is, it moves with the finger, and otherwise a swipe turns the page. */
@Composable
private fun Closer(path: String, label: String?, here: Boolean, onNear: (Boolean) -> Unit, onTap: () -> Unit) {
    var scale by remember(path) { mutableFloatStateOf(1f) }
    var shift by remember(path) { mutableStateOf(Offset.Zero) }
    LaunchedEffect(here) { if (!here) { scale = 1f; shift = Offset.Zero } }
    LaunchedEffect(here, scale > 1f) { if (here) onNear(scale > 1f) }
    val picture = photo(path, 2048)
    if (picture != null) Show(
        picture,
        Modifier.fillMaxSize().pointerInput(path) { detectTapGestures(onTap = { onTap() }, onDoubleTap = { if (scale > 1f) { scale = 1f; shift = Offset.Zero } else scale = 2.5f }) }
            .pointerInput(path) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } > 1 || scale > 1f) {
                            scale = (scale * event.calculateZoom()).coerceIn(1f, 8f)
                            val limit = Offset(size.width * (scale - 1) / 2, size.height * (scale - 1) / 2)
                            shift = (shift + event.calculatePan()).let { Offset(it.x.coerceIn(-limit.x, limit.x), it.y.coerceIn(-limit.y, limit.y)) }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }.graphicsLayer { scaleX = scale; scaleY = scale; translationX = shift.x; translationY = shift.y },
        ContentScale.Fit, label,
    )
}

/**
 * Plays a video in a loop, or only a piece of it. `tell` hears where it is, in seconds. It stays out of sight until its first picture is there, so what lies
 * behind it shows until then. One that isn't `on` is ready and waits out of sight, and then begins at `from`.
 */
@Composable
fun Film(
    path: String, modifier: Modifier = Modifier, muted: Boolean = false, tap: Boolean = true, piece: Pair<Double, Double>? = null, tell: ((Float) -> Unit)? = null,
    on: Boolean = true, from: (() -> Float)? = null, onTap: () -> Unit = {},
) = key(path) {
    val player = remember { MediaPlayer() }
    var prepared by remember { mutableStateOf(false) }
    val loud = if (muted) 0f else 1f
    val live by rememberUpdatedState(on)
    var view by remember { mutableStateOf<TextureView?>(null) }
    LaunchedEffect(loud) { runCatching { player.setVolume(loud, loud) } }
    DisposableEffect(Unit) { onDispose { player.release() } }
    LaunchedEffect(prepared, piece, on) {
        if (!prepared) return@LaunchedEffect
        // One that never played can't be stopped, and would be broken afterwards.
        if (!on) { runCatching { if (player.isPlaying) player.pause() }; view?.alpha = 0f; return@LaunchedEffect }
        val (begin, end) = ((piece?.first ?: 0.0) * 1000).toLong() to ((piece?.second ?: Double.MAX_VALUE) * 1000).toLong()
        runCatching {
            if (piece != null || from != null) player.seekTo(from?.let { (it() * 1000).toLong() } ?: begin, MediaPlayer.SEEK_CLOSEST)
            player.start()
            if (piece == null && tell == null) return@runCatching
            var sent = SystemClock.uptimeMillis()
            while (true) {
                delay(33)
                val now = player.currentPosition.toLong()
                // Going back takes a moment, in which the player still names the old place.
                if ((now >= end - 20 || now < begin - 400) && SystemClock.uptimeMillis() - sent > 250) { player.seekTo(begin, MediaPlayer.SEEK_CLOSEST); sent = SystemClock.uptimeMillis() }
                tell?.invoke(now / 1000f)
            }
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
    }
    LifecycleResumeEffect(Unit) { if (prepared && live) player.start(); onPauseOrDispose { runCatching { if (player.isPlaying) player.pause() } } }
    AndroidView(
        factory = { context ->
            TextureView(context).apply {
                view = this
                alpha = 0f
                isOpaque = false
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                        runCatching {
                            prepared = false
                            player.reset()
                            player.setDataSource(path)
                            player.setSurface(Surface(texture))
                            player.isLooping = true
                            player.setVolume(loud, loud)
                            player.setOnPreparedListener { prepared = true }
                            player.prepareAsync()
                        }
                    }
                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) { if (alpha == 0f && live) alpha = 1f }
                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { runCatching { player.setSurface(null) }; return true }
                }
            }
        },
        modifier = if (tap) modifier.clickable(null, null, onClickLabel = "Show or hide the buttons", onClick = onTap) else modifier,
    )
}

/** A result, and under the same finger what it was made from, at the same moment. Both are ready, so that one takes the place of the other at once. */
@Composable
fun Changed(source: Clip?, before: Boolean, tap: Boolean, muted: Boolean, at: () -> Float, tell: (Float) -> Unit, path: String, onTap: () -> Unit = {}) {
    Film(path, Modifier.fillMaxSize(), muted = muted || before, tap = tap, tell = if (source != null) { { if (!before) tell(it) } } else null, onTap = onTap)
    if (source != null) Film(source.path, Modifier.fillMaxSize(), muted = muted || !before, tap = false, piece = source.begin to source.end, on = before, from = { source.begin.toFloat() + at() })
}

/** How a picture was that comes from a video. */
@Composable
fun Was(source: Clip, before: Boolean) {
    val still by produceState<String?>(null, source.path, source.begin) { value = withContext(Dispatchers.IO) { runCatching { Sources.still(source) }.getOrNull() } }
    still?.let { path -> val picture = photo(path, 1100); if (before && picture != null) Show(picture, Modifier.fillMaxSize(), ContentScale.Crop, "How it was") }
}

/** Shows how it was as long as a finger holds it. A short tap leaves it that way until the next one. */
@Composable
fun Peek(on: Boolean, onChange: (Boolean) -> Unit) {
    val now by rememberUpdatedState(on)
    val change by rememberUpdatedState(onChange)
    Box(
        Modifier.heightIn(min = 48.dp).clip(Round).background(if (on) Ink.light else Ink.shade).semantics(mergeDescendants = true) {
            role = Role.Switch
            stateDescription = if (on) "How it was" else "Changed"
            onClick { change(!now); true }
        }.pointerInput(Unit) {
            detectTapGestures(onPress = {
                val (was, since) = now to SystemClock.uptimeMillis()
                change(true)
                tryAwaitRelease()
                if (was || SystemClock.uptimeMillis() - since > 300) change(false)
            })
        }.padding(horizontal = 16.dp),
        Alignment.Center,
    ) { Text("Before", color = if (on) Ink.onLight else Ink.text, style = MaterialTheme.typography.labelLarge) }
}

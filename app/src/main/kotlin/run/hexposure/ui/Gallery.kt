package run.hexposure.ui

import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import run.hexposure.engine.Made

@Composable
fun GalleryScreen(studio: Studio) {
    val items by studio.app.gallery.items.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf<String?>(null) }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) studio.larger(uri) }
    val pick = { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
    val made = items.firstOrNull { it.id == open }
    if (made != null) return Detail(studio, made) { open = null }
    if (items.isEmpty()) return Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Icon(Icons.gallery, null, Modifier.size(34.dp), Ink.soft)
        Gap(14.dp)
        Text("What you make appears here", style = MaterialTheme.typography.titleMedium)
        Soft("Pictures and videos stay on this phone until you share or save them.", Modifier.padding(top = 4.dp))
        Gap(18.dp)
        QuietButton("Make your own photo or video larger", onClick = pick)
    }
    LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) { QuietButton("Make your own photo or video larger", Modifier.fillMaxWidth(), onClick = pick) }
        }
        items(items, key = { it.id }) { item ->
            Box(Modifier.aspectRatio(1f).clickable(role = Role.Button, onClickLabel = "Open") { open = item.id }) {
                Photo(studio.app.gallery.small(item).path, Modifier.fillMaxSize(), 450, label = item.wish?.prompt)
                if (item.video) Row(Modifier.align(Alignment.BottomStart).padding(8.dp).background(Ink.ground.copy(alpha = .7f), Round).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.play, "Video", Modifier.size(12.dp), Ink.text)
                    Text(" ${Math.round(item.frames.toFloat() / maxOf(1, item.fps))} s", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun Detail(studio: Studio, made: Made, close: () -> Unit) {
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(Icons.back, "Back", onClick = close)
            Column(Modifier.weight(1f)) {
                Text(made.model.ifEmpty { "Graven" }, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                Soft("${made.width} × ${made.height} · made in ${about(made.seconds)}" + made.place?.let { " on $it" }.orEmpty(), lines = 1)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds(), Alignment.Center) { Result(studio, made, if (made.video) Modifier.aspectRatio(made.width.toFloat() / made.height) else Modifier.fillMaxSize(), zoom = true) }
        made.wish?.prompt?.let { Soft(it, Modifier.padding(horizontal = 20.dp, vertical = 10.dp), MaterialTheme.typography.bodyMedium, 4) }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 14.dp, top = 4.dp), Arrangement.spacedBy(8.dp)) { Actions(studio, made, close) }
    }
}

/** What can be done with a result. */
@Composable
fun Actions(studio: Studio, made: Made, gone: () -> Unit) {
    val context = LocalContext.current
    var sure by remember(made.id) { mutableStateOf(false) }
    QuietButton(if (made.video) "Go on from the end" else "Animate") { studio.use(made, "start", true) }
    if (!made.video) QuietButton("Edit") { studio.use(made, "reference", false) }
    if (made.wish != null) QuietButton("Use settings") { studio.again(made) }
    QuietButton("Larger") { studio.larger(made) }
    QuietButton("Save") { studio.save(made) }
    QuietButton("Share") { context.startActivity(studio.app.gallery.share(made)) }
    QuietButton(if (sure) "Really delete?" else "Delete") { if (sure) { studio.delete(made); gone() } else sure = true }
}

@Composable
fun Result(studio: Studio, made: Made, modifier: Modifier = Modifier, zoom: Boolean = false) {
    val path = studio.app.gallery.file(made).path
    if (made.video) return Film(path, modifier.semantics { contentDescription = "Video: " + made.wish?.prompt.orEmpty() })
    var scale by remember(path) { mutableFloatStateOf(1f) }
    var shift by remember(path) { mutableStateOf(Offset.Zero) }
    Photo(
        path,
        (if (!zoom) modifier else modifier.pointerInput(path) { detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; shift = Offset.Zero } else scale = 2.5f }) }
            .pointerInput(path) {
                detectTransformGestures { _, pan, change, _ ->
                    scale = (scale * change).coerceIn(1f, 8f)
                    val limit = Offset(size.width * (scale - 1) / 2, size.height * (scale - 1) / 2)
                    shift = (shift + pan).let { Offset(it.x.coerceIn(-limit.x, limit.x), it.y.coerceIn(-limit.y, limit.y)) }
                }
            }.graphicsLayer { scaleX = scale; scaleY = scale; translationX = shift.x; translationY = shift.y }),
        2048, ContentScale.Fit, made.wish?.prompt,
    )
}

/** Plays a video in a loop, with sound. A tap stops it and starts it again. */
@Composable
fun Film(path: String, modifier: Modifier = Modifier) = key(path) {
    var playing by remember(path) { mutableStateOf(true) }
    Box(modifier, Alignment.Center) {
        AndroidView(
            factory = { context ->
                TextureView(context).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        private var player: MediaPlayer? = null
                        override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                            player = MediaPlayer().apply {
                                setDataSource(tag as String)
                                setSurface(Surface(texture))
                                isLooping = true
                                setOnPreparedListener { start() }
                                prepareAsync()
                            }
                            setOnClickListener { player?.let { if (it.isPlaying) it.pause() else it.start(); playing = it.isPlaying } }
                        }
                        override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
                        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { player?.release(); player = null; return true }
                    }
                }
            },
            modifier = Modifier.fillMaxSize(), update = { it.tag = path },
        )
        if (!playing) Icon(Icons.play, "Stopped", Modifier.size(48.dp), Ink.text)
    }
}

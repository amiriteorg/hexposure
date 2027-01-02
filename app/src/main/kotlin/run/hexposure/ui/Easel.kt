package run.hexposure.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import run.hexposure.App
import run.hexposure.core.Film
import run.hexposure.data.Clip
import run.hexposure.engine.Made

/** What can be seen behind the words. */
private sealed interface Scene { val ratio: Float }

/** A half-finished picture. It gets clearer with every step, and the blur hides the blocks that it is made of. */
private class Sketch(val picture: Bitmap, val blur: Dp) : Scene { override val ratio = picture.width.toFloat() / picture.height }

/** A picture from a file. `film` is the video that belongs to it. */
private data class Still(val path: String, override val ratio: Float, val film: String? = null, val label: String? = null, val piece: Pair<Double, Double>? = null, val source: Clip? = null) : Scene

/**
 * The picture that fills the first screen: what is being made, what somebody gave, or what was made last. `floor` is where the words begin, and the picture
 * fades into the ground before it gets there. Pictures that stand fill the width, wider ones lie whole above the words.
 */
@Composable
fun Easel(studio: Studio, head: Dp, floor: Dp, working: Boolean, step: Int, video: Boolean, muted: Boolean, preview: Bitmap?, longest: Double, onOpen: (Made) -> Unit) {
    val made = studio.canvas
    val ground = LocalGround.current
    val form = studio.form
    val gallery = studio.app.gallery
    val clip = studio.film?.takeIf { studio.shown == null }
    val given = clip?.still ?: (form.start ?: form.references.firstOrNull() ?: form.end)?.takeIf { studio.shown == null }
    val still = when {
        clip != null -> Still(clip.still, (clip.film.width.toFloat() / clip.film.height), clip.path, piece = clip.begin to minOf(clip.end, clip.begin + longest))
        given != null -> Still(given, form.given?.ratio?.toFloat() ?: 1f)
        made != null -> Still((if (made.video) gallery.small(made) else gallery.file(made)).path, made.width.toFloat() / made.height, if (made.video) gallery.file(made).path else null, made.wish?.prompt, source = studio.before(made))
        else -> null
    }
    val scene: Scene? = when {
        working && preview != null -> remember(preview) { Sketch(preview, if (video) (16 - step).coerceAtLeast(7).dp else if (step < 2) 5.dp else if (step < 5) 1.5.dp else 0.dp) }
        working && still is Still -> still.copy(film = null)
        else -> still
    }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val (w, h) = maxWidth to maxHeight
        val fade = 130.dp
        Layers(scene) { one, onReady ->
            // The old picture steps back while the new one isn't there yet.
            val away by animateFloatAsState(if (working && one is Still) 1f else 0f, tween(500, easing = FastOutSlowInEasing), label = "away")
            val stands = w < 600.dp && one.ratio < w / (floor - head).coerceAtLeast(1.dp) * 1.06f
            val place = if (stands) {
                val deep = floor + 24.dp
                val wide = maxOf(w, deep * one.ratio)
                val tall = wide / one.ratio
                Modifier.offset((w - wide) / 2, (deep - tall) * 0.25f).requiredSize(wide, tall)
            } else {
                val wide = minOf(w, (floor - head - 20.dp).coerceAtLeast(80.dp) * one.ratio)
                val tall = wide / one.ratio
                Modifier.offset((w - wide) / 2, head + ((floor - head - 20.dp - tall) / 2).coerceAtLeast(0.dp)).requiredSize(wide, tall)
            }
            Box(place.align(Alignment.TopStart)) {
                when (one) {
                    is Sketch -> { LaunchedEffect(one) { onReady() }; Image(one.picture.asImageBitmap(), "The picture so far", Modifier.fillMaxSize().soft(one.blur), contentScale = ContentScale.Crop) }
                    is Still -> key(one.path) {
                        val picture = photo(one.path, 1100)
                        LaunchedEffect(picture) {
                            if (picture == null) return@LaunchedEffect
                            onReady()
                            if (!working) studio.tint = withContext(Dispatchers.Default) { Ink.tint(picture) }
                        }
                        LaunchedEffect(working) { if (working) studio.tint = Ink.work else if (picture != null) studio.tint = withContext(Dispatchers.Default) { Ink.tint(picture) } }
                        if (picture != null) Image(
                            picture.asImageBitmap(), null, Modifier.fillMaxSize().soft(14.dp * away), contentScale = ContentScale.Crop,
                            colorFilter = if (away > 0f) ColorFilter.colorMatrix(dimmed(1 - 0.7f * away, 1 - 0.45f * away)) else null,
                        )
                        if (working) Unit
                        else if (one.piece != null && one.film != null) Film(one.film, Modifier.fillMaxSize(), muted = muted, tap = false, piece = one.piece, tell = { studio.at.floatValue = it })
                        else if (one.film != null) Changed(one.source, studio.before, false, muted, { studio.at.floatValue }, { studio.at.floatValue = it }, one.film)
                        else if (one.source != null) Was(one.source, studio.before)
                    }
                }
            }
        }
        if (floor > fade) Box(
            Modifier.offset(y = floor - fade).fillMaxWidth().height(h - floor + fade).background(
                Brush.verticalGradient(0f to Color.Transparent, (fade * 0.55f / (h - floor + fade)) to ground.copy(alpha = 0.62f), ((fade + 8.dp) / (h - floor + fade)).coerceAtMost(1f) to ground, 1f to ground),
            ),
        )
        Box(Modifier.fillMaxWidth().height(head + 24.dp).background(Brush.verticalGradient(0f to Color(0x73000000), 1f to Color.Transparent)))
        // A tap opens the result whole, with everything that can be done with it.
        if (!working && given == null && made != null) Box(
            Modifier.offset(y = head).fillMaxWidth().height((floor - head).coerceAtLeast(0.dp)).clickable(null, null, role = Role.Button, onClickLabel = "Open it") { onOpen(made) }
                .semantics { contentDescription = (if (made.video) "Your video: " else "Your picture: ") + made.wish?.prompt.orEmpty().take(200) },
        )
        if (scene == null && !working) { LaunchedEffect(Unit) { studio.tint = Ink.ground }; SmallMark(200.dp, Modifier.align(Alignment.TopCenter).offset(y = head + (floor - head - 200.dp).coerceAtLeast(0.dp) / 2), Ink.light.copy(alpha = 0.07f)) }
    }
}

/** A blur that costs nothing when there is none. */
private fun Modifier.soft(radius: Dp) = if (radius < 0.5.dp) this else graphicsLayer { scaleX = 1.06f; scaleY = 1.06f }.blur(radius, BlurredEdgeTreatment.Rectangle)

private fun dimmed(light: Float, colour: Float) = ColorMatrix().apply { setToSaturation(colour); timesAssign(ColorMatrix().apply { setToScale(light, light, light, 1f) }) }

@Composable
fun photo(source: String, width: Int): Bitmap? {
    val pictures = (LocalContext.current.applicationContext as App).pictures
    return produceState(pictures.ready(source, width), source) { value = pictures.ready(source, width) ?: pictures.load(source, width) }.value
}

/** Each new picture comes up over the one before, so nothing ever turns dark in between. One change finishes before the next one begins. */
@Composable
private fun Layers(scene: Scene?, draw: @Composable (Scene, () -> Unit) -> Unit) {
    val latest by rememberUpdatedState(scene)
    var top by remember { mutableStateOf(scene) }
    var under by remember { mutableStateOf<Scene?>(null) }
    var ready by remember { mutableStateOf(false) }
    val alpha = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        snapshotFlow { latest }.conflate().collect { next ->
            if (next === top || next == top) return@collect
            if (next is Still && (top as? Still)?.path == next.path) { top = next; return@collect }
            under = top
            ready = next == null
            alpha.snapTo(0f)
            top = next
            withTimeoutOrNull(1500) { snapshotFlow { ready }.first { it } }
            alpha.animateTo(1f, tween(360, easing = LinearEasing))
            under = null
        }
    }
    for ((one, above) in listOf(under to false, top to true)) if (one != null) key(if (one is Still) one.path else one) {
        Box(Modifier.fillMaxSize().graphicsLayer { this.alpha = if (above) alpha.value else 1f }) { draw(one) { if (one === top) ready = true } }
    }
}

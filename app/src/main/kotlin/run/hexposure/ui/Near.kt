package run.hexposure.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * How close somebody looks at a picture. At 1 it is whole on the screen, and `shift` is how far its middle is from the middle of the screen. Below 1 it is on its
 * way from the place where it was seen before, or back to it, and `seen` says how much of the dark behind it is there.
 */
@Stable
class Near {
    var scale by mutableFloatStateOf(1f)
    var shift by mutableStateOf(Offset.Zero)
    var seen by mutableFloatStateOf(1f)
    val on: Boolean get() = scale > 1.02f
    /** The fingers that lifted it from its place are still on it. */
    var held by mutableStateOf(false)
    /** The whole screen, and where pictures are on it, so that they come from there and go back there. */
    var room = Size.Zero
    val spots = HashMap<String, Rect>()
    private var moving: Job? = null

    /** An edge of the picture never leaves the edge of the screen, as long as the picture is larger than it. */
    fun held(shift: Offset, scale: Float, whole: Size, room: Size): Offset {
        val (x, y) = max(0f, (whole.width * scale - room.width) / 2) to max(0f, (whole.height * scale - room.height) / 2)
        return Offset(shift.x.coerceIn(-x, x), shift.y.coerceIn(-y, y))
    }

    /** What lies under the fingers stays under them. `at` is their middle, seen from the middle of the screen. */
    fun pull(at: Offset, zoom: Float, pan: Offset, whole: Size, room: Size, least: Float) {
        val next = (scale * zoom).coerceIn(least, MOST)
        val to = at + (shift - at) * (next / scale) + pan
        scale = next
        shift = if (next > 1f) held(to, next, whole, room) else to
    }

    /** The beginning of its way to the whole screen: from the place where it is now, or from nowhere. */
    fun begin(at: Rect?, ratio: Float) {
        halt()
        if (at != null && room.width > 0) put(at, ratio) else { scale = 0.94f; shift = Offset.Zero }
        seen = 0f
    }

    private fun put(at: Rect, ratio: Float) {
        scale = at.width / whole(ratio, room).width
        shift = at.center - Offset(room.width / 2, room.height / 2)
    }

    suspend fun go(scale: Float = 1f, shift: Offset = Offset.Zero, seen: Float = 1f, how: AnimationSpec<Float> = HOW) = coroutineScope {
        moving?.cancel()
        moving = coroutineContext[Job]
        val (oldScale, oldShift, oldSeen) = Triple(this@Near.scale, this@Near.shift, this@Near.seen)
        animate(0f, 1f, animationSpec = how) { t, _ ->
            this@Near.scale = lerp(oldScale, scale, t)
            this@Near.shift = lerp(oldShift, shift, t)
            this@Near.seen = lerp(oldSeen, seen, t).coerceIn(0f, 1f)
        }
    }

    /** Away, to its place if that can be seen, and otherwise in the direction in which it already goes. */
    suspend fun leave(to: Rect?, ratio: Float) =
        if (to != null) go(to.width / whole(ratio, room).width, to.center - Offset(room.width / 2, room.height / 2), 0f) else go(scale * 0.92f, shift * 1.5f, 0f)

    fun halt() { moving?.cancel() }
    fun whole() { halt(); scale = 1f; shift = Offset.Zero; seen = 1f }

    companion object {
        const val MOST = 12f
        private val HOW = tween<Float>(260, easing = FastOutSlowInEasing)
        val SOFT = spring(Spring.DampingRatioNoBouncy, 380f, 0.001f)
    }
}

/** A picture or video from elsewhere, such as the one that somebody wants to change. */
data class Look(val path: String, val ratio: Float, val film: String? = null, val piece: Pair<Double, Double>? = null)

/** The size of something with this ratio when it is whole in the room. */
fun whole(ratio: Float, room: Size): Size = min(room.width, room.height * ratio).let { Size(it, it / ratio) }

/** Remembers where a picture is, for as long as it is there. While it is lifted, its place is empty. */
@Composable
fun Modifier.spot(studio: Studio, screen: Screen, id: String): Modifier {
    val spots = studio.near.spots
    DisposableEffect(screen, id) { onDispose { spots.remove(screen.name + id) } }
    return onGloballyPositioned { spots[screen.name + id] = Rect(it.positionInRoot(), it.size.toSize()) }.graphicsLayer { alpha = if (studio.open?.id == id || studio.glass?.path == id) 0f else 1f }
}

fun Modifier.near(near: Near): Modifier = graphicsLayer { scaleX = near.scale; scaleY = near.scale; translationX = near.shift.x; translationY = near.shift.y }

private enum class Hand { NONE, PINCH, PAN, PULL }

/**
 * What fingers do with a picture that fills the screen: two of them or a double tap bring it closer, one moves it then, and one that pulls it up or down puts it away.
 * Sideways belongs to whoever turns the pages. A finger that rests holds the picture, for as long as it does.
 */
@Composable
fun Modifier.fingers(near: Near, ratio: Float, onTap: () -> Unit, onHold: ((Boolean) -> Unit)? = null, onAway: () -> Unit): Modifier {
    val tapped by rememberUpdatedState(onTap)
    val held by rememberUpdatedState(onHold)
    val away by rememberUpdatedState(onAway)
    return pointerInput(near, ratio) {
        coroutineScope {
            var last = 0L
            var waiting: Job? = null
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val room = Size(size.width.toFloat(), size.height.toFloat())
                val whole = whole(ratio, room)
                val middle = Offset(room.width / 2, room.height / 2)
                near.halt()
                // Somebody who pinches a close picture smaller wants to see it whole, and not to put it away.
                val least = if (near.on) 0.85f else 0.5f
                val speed = VelocityTracker()
                var hand = Hand.NONE
                var gone = Offset.Zero
                var still = true
                var holding = false
                val rest = launch { delay(viewConfiguration.longPressTimeoutMillis); if (held != null) { holding = true; held?.invoke(true) } }
                while (true) {
                    val event = awaitPointerEvent()
                    val fingers = event.changes.count { it.pressed }
                    if (fingers == 0) break
                    if (hand == Hand.NONE && event.changes.any { it.isConsumed }) { still = false; rest.cancel(); break }
                    if (fingers > 1) {
                        rest.cancel()
                        still = false
                        hand = Hand.PINCH
                        if (event.calculateCentroidSize() > 0f) near.pull(event.calculateCentroid() - middle, event.calculateZoom(), event.calculatePan(), whole, room, least)
                        if (least < 0.8f) near.seen = ((near.scale - 0.5f) / 0.4f).coerceIn(0f, 1f)
                        event.changes.forEach { it.consume() }
                        continue
                    }
                    val one = event.changes.first { it.pressed }
                    speed.addPointerInputChange(one)
                    gone += one.positionChange()
                    if (hand == Hand.NONE && gone.getDistance() > viewConfiguration.touchSlop && !holding) {
                        rest.cancel()
                        still = false
                        hand = if (near.on) Hand.PAN else if (abs(gone.y) > abs(gone.x) * 1.3f) Hand.PULL else break
                    }
                    when (hand) {
                        Hand.PINCH, Hand.PAN -> { near.pull(Offset.Zero, 1f, one.positionChange(), whole, room, least); one.consume() }
                        Hand.PULL -> {
                            near.shift += one.positionChange()
                            val part = (abs(near.shift.y) / (room.height * 0.5f)).coerceIn(0f, 1f)
                            near.scale = 1f - 0.3f * part
                            near.seen = 1f - part
                            one.consume()
                        }
                        Hand.NONE -> Unit
                    }
                }
                rest.cancel()
                if (holding) { held?.invoke(false); return@awaitEachGesture }
                val fast = speed.calculateVelocity()
                when {
                    still -> {
                        val now = down.uptimeMillis
                        val twice = now - last < viewConfiguration.doubleTapTimeoutMillis + 60
                        last = if (twice) 0 else now
                        waiting?.cancel()
                        if (twice) launch {
                            if (near.on) near.go(how = Near.SOFT) else {
                                // First as large as the screen, when that is worth a step, and otherwise clearly closer.
                                val fill = max(room.width / whole.width, room.height / whole.height)
                                val to = if (fill in 1.25f..3.2f) fill else 2.5f
                                val at = down.position - middle
                                near.go(to, near.held(at * (1 - to), to, whole, room), how = Near.SOFT)
                            }
                        } else {
                            if (near.scale < 0.999f) launch { near.go() }  // The touch stopped it on its way.
                            waiting = launch { delay(viewConfiguration.doubleTapTimeoutMillis); tapped() }
                        }
                    }
                    hand == Hand.PULL && (abs(near.shift.y) > room.height * 0.13f || abs(fast.y) > 1400f) -> away()
                    hand == Hand.PULL -> launch { near.go(how = Near.SOFT) }
                    near.scale < 0.8f -> away()
                    near.scale < 1f || hand != Hand.NONE && !near.on -> launch { near.go(how = Near.SOFT) }
                    hand == Hand.PAN -> launch { near.go(near.scale, near.held(near.shift + Offset(fast.x, fast.y) * 0.12f, near.scale, whole, room), how = Near.SOFT) }
                    hand == Hand.NONE -> launch { near.go(how = Near.SOFT) }
                }
            }
        }
    }
}

/**
 * For a picture that is part of a screen: a tap or two fingers lift it from its place, and the same fingers then go on with it on the whole screen. `origin` is
 * where this part of the screen begins. `settle` hears when they let go, and whether the picture stays there.
 */
@Composable
fun Modifier.lifted(near: Near, ratio: Float, origin: () -> Offset, lift: () -> Unit, settle: (Boolean) -> Unit): Modifier {
    val start by rememberUpdatedState(lift)
    val end by rememberUpdatedState(settle)
    return pointerInput(near, ratio) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var gone = Offset.Zero
            var from = 0f
            while (true) {
                val event = awaitPointerEvent()
                val fingers = event.changes.count { it.pressed }
                if (fingers == 0) { if (from == 0f && gone.getDistance() < viewConfiguration.touchSlop) start(); break }
                if (from == 0f && fingers == 1) { gone += event.changes.first { it.pressed }.positionChange(); continue }
                if (from == 0f) { near.held = true; start(); from = near.scale }
                val whole = whole(ratio, near.room)
                val two = fingers > 1 && event.calculateCentroidSize() > 0f
                near.pull(if (two) event.calculateCentroid() + origin() - Offset(near.room.width / 2, near.room.height / 2) else Offset.Zero, if (two) event.calculateZoom() else 1f, event.calculatePan(), whole, near.room, from * 0.8f)
                near.seen = ((near.scale / from - 1f) / 0.5f).coerceIn(0f, 1f)
                event.changes.forEach { it.consume() }
            }
            if (from > 0f) { near.held = false; end(near.scale > from * 1.12f) }
        }
    }
}

/** The picture's own light, for the ground behind it: a few soft patches without any edges. */
fun glow(picture: Bitmap): Bitmap {
    val side = 24
    val small = Bitmap.createScaledBitmap(if (picture.config == Bitmap.Config.HARDWARE) picture.copy(Bitmap.Config.ARGB_8888, false) else picture, side, side, true)
    var dots = IntArray(side * side).also { small.getPixels(it, 0, side, 0, 0, side, side) }
    // Three times the middle of the neighbours, first in rows and then in columns, is as soft as a real blur.
    repeat(3) {
        for (step in intArrayOf(1, side)) {
            val next = IntArray(dots.size)
            for (i in dots.indices) {
                val (line, at) = if (step == 1) i / side * side to i % side else i % side to i / side
                var (r, g, b) = Triple(0, 0, 0)
                for (k in -3..3) dots[line + (at + k).coerceIn(0, side - 1) * step].let { r += it shr 16 and 255; g += it shr 8 and 255; b += it and 255 }
                next[i] = (255 shl 24) or (r / 7 shl 16) or (g / 7 shl 8) or b / 7
            }
            dots = next
        }
    }
    return Bitmap.createBitmap(dots, side, side, Bitmap.Config.ARGB_8888)
}

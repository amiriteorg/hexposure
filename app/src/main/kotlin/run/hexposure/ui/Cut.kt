package run.hexposure.ui

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.long
import run.hexposure.data.Clip

private enum class Grip { BEGIN, WHOLE, END }

private const val TILES = 9
private const val SHORTEST = 0.5

private fun Double.say() = String.format(Locale.ROOT, "%.1f", this)

/**
 * The video as a strip of pictures. The bright part is the piece that changes: it moves under the finger, and its ends can be pulled. `longest` is as much as
 * the model can change at once.
 */
@Composable
fun Cut(clip: Clip, longest: Double, at: () -> Float, modifier: Modifier = Modifier, onChange: (Double, Double) -> Unit) = key(clip.path) {
    val all = clip.film.seconds
    val tiles = remember { mutableStateListOf<Bitmap>() }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(clip.path)
                val (w, h) = if (clip.film.width > clip.film.height) 240 to 240 * clip.film.height / clip.film.width else 135 to 135 * clip.film.height / clip.film.width
                // Whole pictures are quick to get, but some videos have only one of them in ten seconds. The exact ones take the place of these, one after the other.
                for (how in listOf(MediaMetadataRetriever.OPTION_CLOSEST_SYNC, MediaMetadataRetriever.OPTION_CLOSEST)) for (i in 0 until TILES) {
                    ensureActive()
                    val tile = reader.getScaledFrameAtTime(((i + 0.5) / TILES * all * 1e6).toLong(), how, w, maxOf(2, h)) ?: continue
                    if (i < tiles.size) tiles[i] = tile else tiles += tile
                }
            } catch (_: RuntimeException) {
                // The strip stays plain. The piece can be chosen without the pictures.
            } finally {
                reader.release()
            }
        }
    }
    // While the finger moves, only the strip follows. The form hears about it in the same moment, so that the video above shows the place.
    var piece by remember { mutableStateOf(clip.begin to minOf(clip.length, longest)) }
    LaunchedEffect(clip.begin, clip.length, longest) { piece = clip.begin to minOf(clip.length, longest) }
    val limit by rememberUpdatedState(longest)
    val tell by rememberUpdatedState(onChange)
    fun set(begin: Double, length: Double) {
        fun round(v: Double) = Math.round(v * 10) / 10.0
        val next = round(begin).coerceIn(0.0, maxOf(0.0, all - SHORTEST)) to length
        if (next == piece) return
        piece = next
        tell(next.first, next.second)
    }
    Column(modifier) {
        Canvas(
            Modifier.fillMaxWidth().height(44.dp).clip(Round).semantics {
                contentDescription = "The piece of the video that changes"
                stateDescription = "From ${piece.first.say()} to ${(piece.first + piece.second).say()} of ${all.say()} seconds"
                progressBarRangeInfo = ProgressBarRangeInfo(piece.first.toFloat(), 0f..maxOf(0.01f, (all - piece.second).toFloat()))
                setProgress { to -> set(to.toDouble().coerceIn(0.0, maxOf(0.0, all - piece.second)), piece.second); true }
            }.pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val near = 28.dp.toPx()
                    fun x(seconds: Double) = (seconds / all * size.width).toFloat()
                    val (from, long) = piece
                    val toBegin = abs(down.position.x - x(from))
                    val toEnd = abs(down.position.x - x(from + long))
                    val inside = down.position.x in x(from)..x(from + long)
                    val grip = if (minOf(toBegin, toEnd) > near || inside && x(from + long) - x(from) < near * 2.4f) Grip.WHOLE else if (toBegin < toEnd) Grip.BEGIN else Grip.END
                    var gone = if (grip == Grip.WHOLE && !inside) down.position.x - x(from + long / 2) else 0f
                    fun move() {
                        val by = gone / size.width * all
                        when (grip) {
                            Grip.WHOLE -> set((from + by).coerceIn(0.0, all - long), long)
                            Grip.BEGIN -> { val begin = (from + by).coerceIn(maxOf(0.0, from + long - limit), from + long - SHORTEST.coerceAtMost(long)); set(begin, from + long - Math.round(begin * 10) / 10.0) }
                            Grip.END -> set(from, Math.round((long + by).coerceIn(SHORTEST.coerceAtMost(all), minOf(limit, all - from)) * 10) / 10.0)
                        }
                    }
                    // A tap beside the piece brings it there.
                    if (gone != 0f) move()
                    val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over -> change.consume(); gone += over } ?: return@awaitEachGesture
                    move()
                    horizontalDrag(drag.id) { change -> gone += change.positionChange().x; change.consume(); move() }
                }
            },
        ) {
            drawRect(Ink.raised)
            val wide = size.width / TILES
            tiles.forEachIndexed { i, tile ->
                // Each picture fills its place, and what is too much is cut off on both sides.
                val scale = maxOf(wide / tile.width, size.height / tile.height)
                val (w, h) = (wide / scale).roundToInt().coerceIn(1, tile.width) to (size.height / scale).roundToInt().coerceIn(1, tile.height)
                drawImage(tile.asImageBitmap(), IntOffset((tile.width - w) / 2, (tile.height - h) / 2), IntSize(w, h), IntOffset((i * wide).roundToInt(), 0), IntSize(wide.roundToInt() + 1, size.height.roundToInt()))
            }
            val (left, right) = (piece.first / all * size.width).toFloat() to ((piece.first + piece.second) / all * size.width).toFloat().coerceAtMost(size.width)
            val veil = Ink.ground.copy(alpha = 0.66f)
            drawRect(veil, size = Size(left, size.height))
            drawRect(veil, Offset(right, 0f), Size(maxOf(0f, size.width - right), size.height))
            val line = 2.dp.toPx()
            drawRoundRect(Ink.light, Offset(left + line / 2, line / 2), Size(maxOf(line, right - left - line), size.height - line), CornerRadius(8.dp.toPx()), Stroke(line))
            // The two ends, to pull at.
            val (bar, tall) = 3.dp.toPx() to 18.dp.toPx()
            for (x in listOf(left + 5.dp.toPx(), right - 5.dp.toPx() - bar)) drawRoundRect(Ink.light, Offset(x, (size.height - tall) / 2), Size(bar, tall), CornerRadius(bar / 2))
            val now = at() / all.toFloat() * size.width
            if (now > left + line && now < right - line) drawRect(Ink.light, Offset(now, 0f), Size(1.5.dp.toPx(), size.height), alpha = 0.9f)
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Soft("${piece.first.say()} to ${(piece.first + piece.second).say()} s")
            Spacer(Modifier.weight(1f))
            if (all > longest + 0.05) Soft("Up to ${longest.say()} s at once")
        }
    }
}

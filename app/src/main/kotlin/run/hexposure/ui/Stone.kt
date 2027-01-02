package run.hexposure.ui

import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import run.hexposure.core.Mark

/** The owner's drawing of the mark, with its corners 50 from the middle. */
const val MARK = "M0 -50L41 -9L11.9 -9L0 -20.9L-20.9 0L0 20.9L11.9 9L22.1 9L0 31.1L-31.1 0L0 -31.1L16.8 -14.3L25.3 -14.3L0 -39.6L-39.6 0L0 39.6L36.4 3.2L9.4 3.2L0 12.6L-12.6 0L0 -12.6L9.4 -3.2L46.8 -3.2L50 0L0 50L-50 0Z"

/** The button takes this much room. */
private const val WIDE = 80

private val whole: Path by lazy { PathParser().parsePathString(MARK).toPath() }

/** Draws the mark, or the part of it that is cut. It keeps its paths, because it does this for every frame. */
private class Drawing {
    private val corners = FloatArray(Mark.room)
    private val cut = Path()

    fun cut(part: Float): Path {
        cut.rewind()
        val n = Mark.cut(part, corners)
        if (n >= 6) {
            cut.moveTo(corners[0], corners[1])
            for (i in 2 until n step 2) cut.lineTo(corners[i], corners[i + 1])
            cut.close()
        }
        return cut
    }
}

private fun DrawScope.around(size: Float, turn: Float = 0f, draw: DrawScope.() -> Unit) = withTransform({
    translate(this@around.size.width / 2, this@around.size.height / 2)
    if (turn != 0f) rotate(turn, Offset.Zero)
    scale(size, size, Offset.Zero)
}, draw)

private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

/**
 * The button: a stone with the mark cut into it. At work the stone is gone, and the same mark fills along its own line until the result is there.
 * Then it is the button again, in the same place.
 */
@Composable
fun Stone(watch: Watch, label: String, ready: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val view = LocalView.current
    val context = LocalContext.current
    val touch = remember { MutableInteractionSource() }
    val down by touch.collectIsPressedAsState()
    val focused by touch.collectIsFocusedAsState()
    val keys = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val drawing = remember { Drawing() }
    LaunchedEffect(down) { watch.down = down }
    LaunchedEffect(watch) {
        val calm = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        val dots = WIDE / 120f * context.resources.displayMetrics.density * Mark.length
        watch.felt = { good -> view.performHapticFeedback(if (good) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.REJECT) }
        var last = withFrameNanos { it }
        while (true) {
            if (!watch.busy) {
                // Nothing moves, so nothing is drawn until something happens.
                snapshotFlow { watch.busy }.first { it }
                last = withFrameNanos { it }
            }
            val now = withFrameNanos { it }
            watch.frame(((now - last) / 1e9).coerceIn(0.0, 0.3).let { if (watch.phase == Watch.Phase.WORKING) it else minOf(it, 0.05) }, calm)
            last = now
            watch.pause(dots).let { if (it > 0) delay(it) }
        }
    }
    Box(
        modifier.size(WIDE.dp).clickable(touch, null, role = Role.Button) { view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); onClick() }.semantics {
            contentDescription = label
            if (watch.phase == Watch.Phase.WORKING) {
                val tens = (watch.part * 10).toInt() * 10
                stateDescription = "$tens percent"
                progressBarRangeInfo = ProgressBarRangeInfo(tens / 100f, 0f..1f)
            }
        },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val unit = size.width / 120
            val (work, push) = watch.work to 1 - 0.05f * watch.press
            val strength = if (ready) 1f else mix(0.45f, 1f, work)
            around(unit * mix(1f, 0.72f, work) * push, 45f) {
                drawRoundRect(Ink.light, Offset(-36f, -36f), Size(72f, 72f), CornerRadius(10.5f), alpha = (1 - work) * strength)
                if (focused && keys) drawRoundRect(Ink.light, Offset(-41f, -41f), Size(82f, 82f), CornerRadius(14f), Stroke(2f))
            }
            around(unit * mix(0.7f, 1f, work) * push) {
                drawPath(whole, if (work < 0.5f) lerp(Ink.onLight, Ink.light, work * 2) else Ink.light, alpha = if (work < 0.5f) 1f else mix(1f, 0.2f, (work - 0.5f) * 2))
                val seen = (work * 2 - 0.6f).coerceIn(0f, 1f) * (1 - 0.5f * watch.dim)
                if (seen > 0) drawPath(drawing.cut(watch.part), lerp(Ink.light, Ink.alarm, watch.fail), alpha = seen)
            }
        }
    }
}

/** The same mark in a line of text or a list. `part` is how much of it is cut, and null draws all of it. */
@Composable
fun SmallMark(size: Dp, modifier: Modifier = Modifier, color: Color = Ink.light, part: (() -> Float)? = null) {
    val drawing = remember { Drawing() }
    Canvas(modifier.size(size)) {
        around(this.size.width / 100) {
            drawPath(whole, color, alpha = if (part == null) 1f else 0.2f)
            if (part != null) drawPath(drawing.cut(part()), color)
        }
    }
}

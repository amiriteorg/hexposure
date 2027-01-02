package run.hexposure.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlin.math.hypot
import kotlin.math.min
import run.hexposure.R
import run.hexposure.data.Settings

/** Bone on almost black. The colour comes from the pictures, see brand/README.md. */
object Ink {
    val ground = Color(0xFF0B0B0C)
    val raised = Color(0xFF17171A)
    /** Behind chips and fields. It lets a little of the ground through, so it fits every tint. */
    val veil = Color(0x17F2EFEA)
    val line = Color(0x24F2EFEA)
    val text = Color(0xFFF2EFEA)
    val soft = Color(0xFFB6B1A9)
    /** What somebody should press, and what is chosen. */
    val light = text
    val onLight = ground
    /** Only for what went wrong. */
    val alarm = Color(0xFFFF705C)
    /** Under words and icons that lie on a picture. */
    val shade = Color(0xB808080A)
    /** While something is drawn, and nothing of it can be seen yet. */
    val work = Color(0xFF0A0D0E)

    /** A very dark colour that belongs to a picture: what its lower part looks like with almost all light taken away. */
    fun tint(picture: Bitmap): Color {
        val small = Bitmap.createScaledBitmap(if (picture.config == Bitmap.Config.HARDWARE) picture.copy(Bitmap.Config.ARGB_8888, false) else picture, 8, 8, true)
        var r = 0; var g = 0; var b = 0
        for (y in 4 until 8) for (x in 0 until 8) small.getPixel(x, y).let { r += it shr 16 and 255; g += it shr 8 and 255; b += it and 255 }
        val lab = Color(r / 8160f, g / 8160f, b / 8160f).convert(ColorSpaces.Oklab)
        val much = min(1f, 0.026f / hypot(lab.green, lab.blue).coerceAtLeast(1e-4f))
        return Color(0.185f, lab.green * much, lab.blue * much, 1f, ColorSpaces.Oklab).convert(ColorSpaces.Srgb)
    }
}

@OptIn(ExperimentalTextApi::class)
private fun mona(weight: Int) = Font(R.font.mona_sans, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.width(100f)))

private val regular = FontWeight(440)
private val medium = FontWeight(540)
val Strong = FontWeight(660)

/** Mona Sans, by GitHub, under the Open Font License. Letters that it doesn't have come from the phone's own font. */
val Mona = FontFamily(mona(440), mona(540), mona(660))

/** The colour behind everything at this moment. */
val LocalGround = staticCompositionLocalOf { Ink.ground }

private fun style(size: Int, line: Int, weight: FontWeight = regular, close: Double = -0.005) =
    TextStyle(fontFamily = Mona, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = close.em)

/** The sentence on the first screen. A long text gets smaller letters, so that more of it can be seen. */
fun sentence(letters: Int): TextStyle = when {
    letters <= 90 -> style(19, 25, medium, -0.014)
    letters <= 200 -> style(17, 23, medium, -0.01)
    else -> style(15, 21, regular, -0.003)
}

/** Large numbers that change while somebody looks at them. */
val Count = style(32, 34, medium, -0.025).copy(fontFeatureSettings = "tnum")

@Composable
fun GravenTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Ink.light, onPrimary = Ink.onLight, primaryContainer = Ink.raised, onPrimaryContainer = Ink.text,
        secondary = Ink.text, onSecondary = Ink.ground, secondaryContainer = Ink.raised, onSecondaryContainer = Ink.text, tertiary = Ink.light,
        background = Ink.ground, onBackground = Ink.text, surface = Ink.ground, onSurface = Ink.text, surfaceVariant = Ink.raised, onSurfaceVariant = Ink.soft,
        surfaceContainerLowest = Ink.ground, surfaceContainerLow = Ink.raised, surfaceContainer = Ink.raised, surfaceContainerHigh = Ink.raised, surfaceContainerHighest = Ink.raised,
        outline = Ink.line, outlineVariant = Ink.line, error = Ink.alarm, onError = Ink.onLight, scrim = Color.Black,
    ),
    shapes = Shapes(extraLarge = RoundedCornerShape(20.dp)),
    typography = Typography(
        headlineMedium = style(22, 28, medium, -0.018),
        headlineSmall = style(18, 24, medium, -0.012),
        titleMedium = style(15, 20, medium),
        titleSmall = style(14, 19, medium),
        bodyLarge = style(16, 23),
        bodyMedium = style(14, 20),
        bodySmall = style(13, 18),
        labelLarge = style(14, 19, medium),
        labelMedium = style(13, 18, medium),
        labelSmall = style(12, 16, medium),
    ),
    content = content,
)

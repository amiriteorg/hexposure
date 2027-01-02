package run.hexposure.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** Almost black, thin lines, and one colour. It is the colour of the brand, see brand/README.md. */
object Ink {
    val ground = Color(0xFF0B0B0C)
    val raised = Color(0xFF141416)
    val line = Color(0xFF29292D)
    val text = Color(0xFFF2EFEA)
    val soft = Color(0xFFA09C95)
    val light = Color(0xFFFF2E63)
    val onLight = Color(0xFF16000A)
}

@Composable
fun GravenTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Ink.light, onPrimary = Ink.onLight, primaryContainer = Ink.raised, onPrimaryContainer = Ink.text,
        secondary = Ink.text, onSecondary = Ink.ground, secondaryContainer = Ink.raised, onSecondaryContainer = Ink.text, tertiary = Ink.light,
        background = Ink.ground, onBackground = Ink.text, surface = Ink.ground, onSurface = Ink.text, surfaceVariant = Ink.raised, onSurfaceVariant = Ink.soft,
        surfaceContainerLowest = Ink.ground, surfaceContainerLow = Ink.raised, surfaceContainer = Ink.raised, surfaceContainerHigh = Ink.raised, surfaceContainerHighest = Ink.raised,
        outline = Ink.line, outlineVariant = Ink.line, error = Ink.light, onError = Ink.onLight,
    ),
    typography = Typography(
        headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.01).em),
        titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
        titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
        bodyLarge = TextStyle(fontSize = 17.sp, lineHeight = 25.sp),
        bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
        bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
        labelLarge = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
        labelMedium = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
        labelSmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    ),
    content = content,
)

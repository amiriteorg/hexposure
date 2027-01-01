package run.hexposure.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import run.hexposure.App

val Round = RoundedCornerShape(12.dp)

/** Thin line drawings, made for this app. */
object Icons {
    private fun icon(name: String, vararg paths: String): ImageVector = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        for (path in paths) addPath(PathParser().parsePathString(path).toNodes(), stroke = SolidColor(Color.White), strokeLineWidth = 1.6f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
    }.build()

    val create by lazy { icon("Create", "M12,2.5 L20.2,7.2 L20.2,16.8 L12,21.5 L3.8,16.8 L3.8,7.2 Z", "M12,2.5 L16,9.6 M20.2,7.2 L16,14.4 M20.2,16.8 L12,16.8 M12,21.5 L8,14.4 M3.8,16.8 L8,9.6 M3.8,7.2 L12,7.2") }
    val gallery by lazy { icon("Gallery", "M3.5,5 L20.5,5 L20.5,19 L3.5,19 Z", "M3.5,15.5 L8.5,11 L12.5,15 L15.5,12.5 L20.5,16.5", "M15.5,8.7 L15.6,8.7") }
    val models by lazy { icon("Models", "M12,3 L20.5,7.5 L12,12 L3.5,7.5 Z", "M3.5,12 L12,16.5 L20.5,12", "M3.5,16.5 L12,21 L20.5,16.5") }
    val settings by lazy { icon("Settings", "M4,7 L13,7 M18,7 L20,7 M4,17 L6,17 M11,17 L20,17", "M15.5,4.5 A2.5,2.5 0 1,0 15.5,9.5 A2.5,2.5 0 1,0 15.5,4.5 Z", "M8.5,14.5 A2.5,2.5 0 1,0 8.5,19.5 A2.5,2.5 0 1,0 8.5,14.5 Z") }
    val close by lazy { icon("Close", "M6,6 L18,18 M18,6 L6,18") }
    val add by lazy { icon("Add", "M12,5 L12,19 M5,12 L19,12") }
    val down by lazy { icon("Down", "M7,10 L12,15 L17,10") }
    val play by lazy { icon("Play", "M8,5.5 L18.5,12 L8,18.5 Z") }
    val check by lazy { icon("Chosen", "M5,12.5 L10,17.5 L19,7") }
    val next by lazy { icon("Open", "M9.5,5.5 L16,12 L9.5,18.5") }
    val back by lazy { icon("Back", "M14.5,5.5 L8,12 L14.5,18.5") }
    val search by lazy { icon("Search", "M10.5,4 A6.5,6.5 0 1,0 10.5,17 A6.5,6.5 0 1,0 10.5,4 Z", "M15.5,15.5 L20,20") }
}

@Composable
fun Line(modifier: Modifier = Modifier) = HorizontalDivider(modifier, 1.dp, Ink.line)

@Composable
fun Soft(text: String, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodySmall, lines: Int = Int.MAX_VALUE) =
    Text(text, modifier, Ink.soft, style = style, maxLines = lines, overflow = TextOverflow.Ellipsis)

@Composable
fun MainButton(text: String, modifier: Modifier = Modifier, detail: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val back = if (enabled) Ink.light else Ink.raised
    val front = if (enabled) Ink.onLight else Ink.soft
    Row(
        modifier.fillMaxWidth().clip(Round).background(back).clickable(enabled, role = Role.Button, onClick = onClick).heightIn(min = 54.dp).padding(horizontal = 20.dp, vertical = 10.dp),
        Arrangement.Center, Alignment.CenterVertically,
    ) {
        Text(text, color = front, style = MaterialTheme.typography.labelLarge)
        if (detail != null) Text("  ·  $detail", color = front.copy(alpha = .75f), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun QuietButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) = Box(
    modifier.clip(Round).border(1.dp, Ink.line, Round).clickable(enabled, role = Role.Button, onClick = onClick).defaultMinSize(minHeight = 46.dp).padding(horizontal = 16.dp, vertical = 10.dp),
    Alignment.Center,
) { Text(text, color = if (enabled) Ink.text else Ink.soft, style = MaterialTheme.typography.labelLarge, maxLines = 1) }

@Composable
fun IconButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, tint: Color = Ink.text, onClick: () -> Unit) =
    Box(modifier.size(48.dp).clip(Round).clickable(role = Role.Button, onClickLabel = label, onClick = onClick), Alignment.Center) { Icon(icon, label, Modifier.size(22.dp), tint) }

/** A small choice that shows its present value. */
@Composable
fun Chip(text: String, modifier: Modifier = Modifier, on: Boolean = false, icon: ImageVector? = null, onClick: () -> Unit) = Row(
    modifier.clip(Round).border(BorderStroke(1.dp, if (on) Ink.light else Ink.line), Round).clickable(role = Role.Button, onClick = onClick).defaultMinSize(minHeight = 44.dp).padding(horizontal = 14.dp),
    Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
) {
    Text(text, color = Ink.text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (icon != null) Icon(icon, null, Modifier.size(16.dp), Ink.soft)
}

@Composable
fun <T> Tabs(items: List<Pair<T, String>>, chosen: T, modifier: Modifier = Modifier, onChoose: (T) -> Unit) = Row(modifier, Arrangement.spacedBy(22.dp)) {
    for ((value, title) in items) {
        val on = value == chosen
        Box(
            Modifier.selectable(on, role = Role.Tab) { onChoose(value) }.defaultMinSize(minHeight = 48.dp).drawBehind {
                if (on) drawRect(Ink.light, Offset(0f, size.height - 2.dp.toPx()), Size(size.width, 2.dp.toPx()))
            },
            Alignment.Center,
        ) { Text(title, color = if (on) Ink.text else Ink.soft, style = MaterialTheme.typography.titleSmall) }
    }
}

/** One line of a list of choices. */
@Composable
fun Choice(title: String, chosen: Boolean, line: String? = null, enabled: Boolean = true, trailing: @Composable RowScope.() -> Unit = {}, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(enabled, role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(title, color = if (enabled) Ink.text else Ink.soft, style = MaterialTheme.typography.titleMedium)
        if (!line.isNullOrEmpty()) Soft(line)
    }
    trailing()
    if (chosen) Icon(Icons.check, "Chosen", Modifier.padding(start = 12.dp).size(20.dp), Ink.light)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) = ModalBottomSheet(
    onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Ink.raised, contentColor = Ink.text, tonalElevation = 0.dp,
) {
    Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
        Text(title, Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp), style = MaterialTheme.typography.headlineSmall)
        content()
    }
}

/** A text field without a box: a hint, the text, and the line below it. */
@Composable
fun Field(
    value: String, hint: String, modifier: Modifier = Modifier, lines: Int = 1, minLines: Int = 1, line: Boolean = true,
    style: TextStyle = MaterialTheme.typography.bodyLarge, keyboard: KeyboardOptions = KeyboardOptions.Default, actions: KeyboardActions = KeyboardActions.Default, onChange: (String) -> Unit,
) = Column(modifier) {
    BasicTextField(
        value, onChange, Modifier.fillMaxWidth().semantics { contentDescription = hint }, textStyle = style.copy(color = Ink.text), cursorBrush = SolidColor(Ink.light),
        maxLines = lines, minLines = minLines, singleLine = lines == 1, keyboardOptions = keyboard, keyboardActions = actions,
        decorationBox = { inner ->
            Box(Modifier.padding(vertical = 12.dp)) {
                if (value.isEmpty()) Text(hint, color = Ink.soft, style = style)
                inner()
            }
        },
    )
    if (line) Line()
}

/** A thin line that fills up. */
@Composable
fun Bar(part: Float?, modifier: Modifier = Modifier, height: Dp = 2.dp) = Box(modifier.fillMaxWidth().height(height).background(Ink.line).drawBehind {
    if (part != null) drawRect(Ink.light, size = Size(size.width * part.coerceIn(0f, 1f), size.height))
})

/** A picture from a file or a hub. */
@Composable
fun Photo(source: String?, modifier: Modifier = Modifier, width: Int = 450, scale: ContentScale = ContentScale.Crop, label: String? = null) {
    val pictures = (LocalContext.current.applicationContext as App).pictures
    val picture by produceState(source?.let(pictures::ready), source) { if (source != null && value == null) value = pictures.load(source, width) else if (source == null) value = null }
    Box(modifier.background(Ink.raised)) { picture?.let { Show(it, Modifier.matchParentSize(), scale, label) } }
}

@Composable
fun Show(picture: Bitmap, modifier: Modifier = Modifier, scale: ContentScale = ContentScale.Fit, label: String? = null) =
    Image(picture.asImageBitmap(), label, modifier, contentScale = scale)

@Composable
fun Gap(size: Dp) = Spacer(Modifier.height(size).width(size))

/** Seconds as people say them. */
fun about(seconds: Double): String = when {
    seconds < 50 -> "${maxOf(5, (seconds / 5).toInt() * 5)} s"
    seconds < 90 -> "1 min"
    seconds < 3000 -> "${Math.round(seconds / 60)} min"
    else -> String.format(java.util.Locale.ROOT, "%.1f h", seconds / 3600)
}

@Composable
fun Toggle(title: String, line: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).heightIn(min = 64.dp).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = 16.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Soft(line)
    }
    Switch(on, null, colors = SwitchDefaults.colors(checkedTrackColor = Ink.light, checkedThumbColor = Ink.ground, uncheckedTrackColor = Ink.ground, uncheckedBorderColor = Ink.soft, uncheckedThumbColor = Ink.soft))
}

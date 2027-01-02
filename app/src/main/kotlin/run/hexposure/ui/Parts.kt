package run.hexposure.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale
import run.hexposure.App
import run.hexposure.core.Fit
import run.hexposure.core.Search
import run.hexposure.data.Gallery
import run.hexposure.data.Settings

val Round = RoundedCornerShape(12.dp)
val Small = RoundedCornerShape(10.dp)

/** Line drawings in the manner of the mark: straight ends and sharp corners. */
object Icons {
    private fun icon(name: String, vararg paths: String, filled: Boolean = false): ImageVector = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        for (path in paths) addPath(
            PathParser().parsePathString(path).toNodes(), fill = if (filled) SolidColor(Color.White) else null, stroke = SolidColor(Color.White), strokeLineWidth = 1.7f,
            strokeLineCap = StrokeCap.Butt, strokeLineJoin = StrokeJoin.Miter, strokeLineMiter = 6f,
        )
    }.build()

    val gallery by lazy { icon("Gallery", "M3.5,4.5 H20.5 V19.5 H3.5 Z", "M3.5,16 L8.7,10.8 L13,15.1 L15.5,12.6 L20.5,17.6") }
    val models by lazy { icon("Models", "M12,3.5 L21,8 L12,12.5 L3,8 Z", "M3,12.2 L12,16.7 L21,12.2", "M3,16.4 L12,20.9 L21,16.4") }
    val settings by lazy { icon("Settings", "M3,7.5 H13 M18,7.5 H21 M3,16.5 H6 M11,16.5 H21", "M15.5,4.7 L18.3,7.5 L15.5,10.3 L12.7,7.5 Z", "M8.5,13.7 L11.3,16.5 L8.5,19.3 L5.7,16.5 Z") }
    val close by lazy { icon("Close", "M6,6 L18,18 M18,6 L6,18") }
    val add by lazy { icon("Add", "M12,5 V19 M5,12 H19") }
    val down by lazy { icon("Down", "M7,10 L12,15 L17,10") }
    val play by lazy { icon("Play", "M8.5,6 V18 L18,12 Z", filled = true) }
    val check by lazy { icon("Chosen", "M4.5,12.5 L9.7,17.7 L19.5,7") }
    val next by lazy { icon("Open", "M9.5,6 L15.5,12 L9.5,18") }
    val back by lazy { icon("Back", "M14.5,5.5 L8,12 L14.5,18.5") }
    val search by lazy { icon("Search", "M10.5,4 A6.5,6.5 0 1,0 10.5,17 A6.5,6.5 0 1,0 10.5,4 Z", "M15.2,15.2 L20.5,20.5") }
    val pen by lazy { icon("Words", "M4,20 L5,15.5 L16.5,4 L20,7.5 L8.5,19 Z", "M14,6.5 L17.5,10") }
    val more by lazy { icon("More", "M4,11.1 H5.8 V12.9 H4 Z M11.1,11.1 H12.9 V12.9 H11.1 Z M18.2,11.1 H20 V12.9 H18.2 Z", filled = true) }
    val move by lazy { icon("Animate", "M3.5,5.5 H15 V18.5 H3.5 Z", "M15,10.5 L20.5,7 V17 L15,13.5") }
    val change by lazy { icon("Edit", "M4,8.5 H17 M13,4.5 L17,8.5 L13,12.5", "M20,15.5 H7 M11,11.5 L7,15.5 L11,19.5") }
    val larger by lazy { icon("Larger", "M4,20 V12 H12 V20 Z", "M9,4 H20 V15", "M20,4 L13.5,10.5") }
    val save by lazy { icon("Save", "M12,4 V15 M7,10.5 L12,15.5 L17,10.5", "M4.5,16 V20 H19.5 V16") }
    val share by lazy { icon("Share", "M12,16 V4.5 M7,9.5 L12,4.5 L17,9.5", "M6.5,12.5 H4.5 V20 H19.5 V12.5 H17.5") }
    val sound by lazy { icon("Sound", "M3.5,9.5 H7.5 L12.5,5 V19 L7.5,14.5 H3.5 Z", "M16,8.5 A5,5 0 0,1 16,15.5", "M18.5,5.8 A8.8,8.8 0 0,1 18.5,18.2") }
    val silent by lazy { icon("No sound", "M3.5,9.5 H7.5 L12.5,5 V19 L7.5,14.5 H3.5 Z", "M16,9 L21,15 M21,9 L16,15") }
    val again by lazy { icon("Again", "M5,12 A7,7 0 1,1 7.2,17.1", "M5,6.5 V12 H10.5") }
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
        modifier.fillMaxWidth().clip(Round).background(back).clickable(enabled, role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 9.dp),
        Arrangement.Center, Alignment.CenterVertically,
    ) {
        Text(text, color = front, style = MaterialTheme.typography.labelLarge)
        if (detail != null) Text("  ·  $detail", color = front.copy(alpha = .75f), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun QuietButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) = Box(
    modifier.defaultMinSize(minHeight = 44.dp).clip(Round).background(Ink.veil).clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
    Alignment.Center,
) { Text(text, color = if (enabled) Ink.text else Ink.soft, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center) }

/** `over` puts shade under it, for a place on a picture. */
@Composable
fun IconButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, tint: Color = Ink.text, over: Boolean = false, onClick: () -> Unit) =
    Box(modifier.size(48.dp).clip(Round).clickable(role = Role.Button, onClickLabel = label, onClick = onClick).padding(5.dp).clip(Small).background(if (over) Ink.shade else Color.Transparent), Alignment.Center) { Icon(icon, label, Modifier.size(22.dp), tint) }

/** A small choice that shows its present value. It looks 34 high and takes touches on 46. */
@Composable
fun Chip(text: String, modifier: Modifier = Modifier, on: Boolean = false, icon: ImageVector? = null, picture: String? = null, onClick: () -> Unit) = Box(
    modifier.clip(Small).clickable(role = Role.Button, onClick = onClick).heightIn(min = 46.dp), Alignment.Center,
) {
    Row(
        Modifier.clip(Small).background(if (on) Ink.light else Ink.veil).heightIn(min = 34.dp).padding(start = if (picture != null) 3.dp else if (icon != null) 9.dp else 12.dp, end = 12.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
    ) {
        if (picture != null) Photo(picture, Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)), 200)
        if (icon != null) Icon(icon, null, Modifier.size(16.dp), if (on) Ink.onLight else Ink.text)
        Text(text, color = if (on) Ink.onLight else Ink.text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Words in a row, of which one is chosen. */
@Composable
fun <T> Tabs(items: List<Pair<T, String>>, chosen: T?, modifier: Modifier = Modifier, space: Dp = 0.dp, onChoose: (T) -> Unit) = Row(modifier, Arrangement.spacedBy(space)) {
    for ((value, title) in items) {
        val on = value == chosen
        Box(Modifier.clip(Round).selectable(on, role = Role.Tab) { onChoose(value) }.heightIn(min = 44.dp).padding(horizontal = 13.dp), Alignment.Center) {
            Text(title, color = if (on) Ink.text else Ink.soft, style = MaterialTheme.typography.titleMedium, fontWeight = if (on) Strong else null, maxLines = 1)
        }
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
    val picture by produceState(source?.let { pictures.ready(it, width) }, source) { value = if (source == null) null else pictures.ready(source, width) ?: pictures.load(source, width) }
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

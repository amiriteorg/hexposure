package run.hexposure.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import run.hexposure.core.Family
import run.hexposure.core.Installed
import run.hexposure.core.Kind
import run.hexposure.core.LoraUse
import run.hexposure.core.Shape
import run.hexposure.engine.JobState
import run.hexposure.engine.Stage

private enum class Pick { MODEL, SHAPE, QUALITY, LENGTH, LORAS, MORE }

@Composable
fun CreateScreen(studio: Studio) {
    val engine by studio.app.engine.state.collectAsStateWithLifecycle()
    val all by studio.app.models.collectAsStateWithLifecycle()
    val form = studio.form
    val model = remember(all, form.model) { studio.model(all) }
    val family = studio.family(model)
    var pick by remember { mutableStateOf<Pick?>(null) }
    var role by remember { mutableStateOf("start") }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? -> if (uri != null) studio.give(role, uri) }
    fun photo(of: String) { role = of; photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    val focus = LocalFocusManager.current

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Easel(studio, engine.now, form.shape)
            Column(Modifier.padding(horizontal = 20.dp)) {
                Field(
                    form.prompt, if (family?.video == true) "What happens? Say what moves, how the camera moves, and what is heard." else "What do you want to see?",
                    Modifier.fillMaxWidth(), lines = 10, minLines = 2,
                ) { studio.change(form.copy(prompt = it)) }
            }
            if (family != null) Given(studio, form, family, ::photo)
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 14.dp), Arrangement.spacedBy(8.dp)) {
                Chip(model?.title ?: "Choose a model", icon = Icons.down, on = model == null) { pick = Pick.MODEL }
                if (family != null) {
                    Chip(form.shape.title, icon = Icons.down) { pick = Pick.SHAPE }
                    Chip(studio.app.planner.quality(family, form.quality).title, icon = Icons.down) { pick = Pick.QUALITY }
                    if (family.video) Chip("${form.seconds.takeIf { it in family.seconds } ?: family.seconds[1]} s", icon = Icons.down) { pick = Pick.LENGTH }
                    if (family.can("lora")) {
                        val used = form.loras.count { use -> all.any { it.file == use.file && it.family == family.id } }
                        Chip(if (used == 0) "LoRAs" else "LoRAs: $used", on = used > 0, icon = Icons.down) { pick = Pick.LORAS }
                    }
                    Chip("More", on = form.seed != null || form.steps != null || form.cfg != null) { pick = Pick.MORE }
                }
            }
        }
        Line()
        Box(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
            val plan = remember(model, family, form, all) { if (model != null && family != null) studio.plan(model, family) else null }
            when {
                model == null -> MainButton("Get a model") { studio.screen = Screen.MODELS }
                family == null -> MainButton("This model can't be used", enabled = false) {}
                plan?.isFailure == true && form.start == null && family.recipe.needs == "start" -> MainButton("Choose a start picture") { photo("start") }
                plan?.isFailure == true -> MainButton(plan.exceptionOrNull()?.message ?: "This does not work", enabled = false) {}
                else -> MainButton(if (engine.now?.over == false) "Add to the queue" else if (family.video) "Make video" else "Make picture", detail = plan?.getOrNull()?.let { studio.expect(it) }, enabled = form.prompt.isNotBlank()) {
                    focus.clearFocus()
                    studio.make()
                }
            }
        }
    }

    val close = { pick = null }
    when (pick) {
        Pick.MODEL -> Sheet("Model", close) {
            val models = all.filter { it.kind == Kind.MODEL }
            for (item in models) {
                val its = studio.family(item)
                Choice(item.title, item.file == model?.file, listOfNotNull(its?.line, if (!studio.ready(item)) "Parts are missing. Open Models." else null).joinToString(" "), enabled = its != null && studio.ready(item)) {
                    studio.change(form.copy(model = item.file, steps = null, cfg = null))
                    close()
                }
            }
            Choice(if (models.isEmpty()) "Get a model" else "Get more models", false) { studio.screen = Screen.MODELS; close() }
        }
        Pick.SHAPE -> Sheet("Shape", close) {
            for (shape in Shape.entries) Choice(shape.title, shape == form.shape, family?.let { f -> studio.app.planner.size(f, studio.app.planner.quality(f, form.quality), shape).let { "${it.width} × ${it.height}" } }, trailing = { Outline(shape) }) {
                studio.change(form.copy(shape = shape)); close()
            }
        }
        Pick.QUALITY -> if (family != null && model != null) Sheet("Quality", close) {
            for (quality in family.qualities) {
                val size = studio.app.planner.size(family, quality, form.shape)
                val time = remember(quality, form) { runCatching { studio.app.planner.plan(studio.wish(model, family).copy(quality = quality.id), studio.app.phone(), studio.app.settings.times.factor(family.id)) }.getOrNull() }
                Choice(quality.title, quality == studio.app.planner.quality(family, form.quality), "${size.width} × ${size.height}" + (time?.let { studio.expect(it) }?.let { " · $it" } ?: "")) { studio.change(form.copy(quality = quality.id)); close() }
            }
            Soft(
                when {
                    studio.app.settings.times.factor(family.id) != null -> "The times come from what this phone did before."
                    studio.app.phone().npu == null -> "This device has no NPU that Hexposure can use, so it will take long."
                    else -> "The times are guesses until this phone has made something with this model."
                },
                Modifier.padding(20.dp),
            )
        }
        Pick.LENGTH -> if (family != null) Sheet("Length", close) {
            for (seconds in family.seconds) Choice("$seconds seconds", seconds == form.seconds, "${studio.app.planner.frames(family, seconds)} pictures") { studio.change(form.copy(seconds = seconds)); close() }
        }
        Pick.LORAS -> if (family != null) Loras(studio, form, family, all.filter { it.kind == Kind.LORA && it.family == family.id }, close)
        Pick.MORE -> if (family != null) More(studio, form, family, close)
        null -> Unit
    }
}

/** The frame in which the picture appears. It always has the shape of what will be made. */
@Composable
private fun Easel(studio: Studio, job: JobState?, shape: Shape) {
    val preview by studio.app.engine.preview.collectAsStateWithLifecycle()
    val made = studio.shown
    val running = job != null && !job.over
    BoxWithConstraints(Modifier.fillMaxWidth().padding(20.dp), Alignment.Center) {
        val ratio = if (made != null && !running) made.width.toFloat() / made.height else shape.ratio.toFloat()
        val height = minOf(maxWidth / ratio, 380.dp)
        val frame = Modifier.width(height * ratio).height(height).clip(Round)
        when {
            running -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(frame.background(Ink.raised).border(1.dp, Ink.line, Round), Alignment.Center) {
                    val picture = preview?.takeIf { it.first == job.id }?.second
                    if (picture != null) Show(picture, Modifier.fillMaxSize(), ContentScale.Crop, "The picture so far")
                }
                Gap(14.dp)
                Status(studio, job)
            }
            made != null -> Box(frame) { Result(studio, made, Modifier.fillMaxSize()) }
            else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(frame.border(1.dp, Ink.line, Round), Alignment.Center) { Icon(Icons.create, null, Modifier.size(34.dp), Ink.line) }
                if (job?.stage == Stage.FAILED) {
                    Gap(14.dp)
                    Text(job.error ?: "It did not work.", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
    if (made != null && !running) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 8.dp), Arrangement.spacedBy(8.dp)) { Actions(studio, made) { studio.shown = null } }
}

@Composable
private fun Status(studio: Studio, job: JobState) {
    val engine by studio.app.engine.state.collectAsStateWithLifecycle()
    // The engine only reports between steps, so the clock runs here.
    var clock by remember(job.id, job.step, job.stage) { mutableDoubleStateOf(0.0) }
    LaunchedEffect(job.id, job.step, job.stage) { while (true) { delay(1000); clock += 1.0 } }
    Column(Modifier.fillMaxWidth()) {
        val part = if (job.steps > 0) ((job.step + if (job.stepSeconds > 0) minOf(0.95, clock / job.stepSeconds) else 0.0) / job.steps).toFloat() else null
        Bar(part)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    when (job.stage) {
                        Stage.LOADING -> "Loading the model" + if (job.steps > 0) ", ${job.step * 100 / job.steps}%" else ""
                        Stage.READING -> "Reading your words"
                        Stage.DRAWING -> if (job.steps > 0) "Drawing, step ${minOf(job.step + 1, job.steps)} of ${job.steps}" else "Drawing"
                        Stage.REFINING -> if (job.steps > 0) "Adding detail, step ${minOf(job.step + 1, job.steps)} of ${job.steps}" else "Adding detail"
                        Stage.DECODING -> if (job.video) "Turning it into a video" else "Turning it into a picture"
                        else -> "Saving"
                    },
                    style = MaterialTheme.typography.titleSmall,
                )
                val passed = job.seconds + clock
                val left = if (job.stepSeconds > 0 && job.steps > 0) job.stepSeconds * (job.steps - job.step) - clock else job.expected - passed
                Soft("${clockText(passed)} so far" + (if (left > 3) " · about ${about(left)} left" else "") + if (engine.waiting.isNotEmpty()) " · ${engine.waiting.size} waiting" else "")
            }
            QuietButton("Stop") { studio.app.engine.stop(job.id) }
        }
    }
}

private fun clockText(seconds: Double): String = "%d:%02d".format(seconds.toInt() / 60, seconds.toInt() % 60)

@Composable
private fun Outline(shape: Shape) = Box(Modifier.size(30.dp), Alignment.Center) {
    val ratio = shape.ratio.toFloat()
    Box(Modifier.size(if (ratio >= 1) 26.dp else 26.dp * ratio, if (ratio >= 1) 26.dp / ratio else 26.dp).border(1.5.dp, Ink.soft))
}

/** The pictures that the user gives to the model. */
@Composable
private fun Given(studio: Studio, form: Form, family: Family, photo: (String) -> Unit) {
    val slots = buildList {
        if (family.can("start")) add(Triple(if (family.video) "Start picture" else "From a picture", "start", form.start))
        if (family.can("end")) add(Triple("End picture", "end", form.end))
        if (family.can("reference")) {
            form.references.forEach { add(Triple("Picture to change", "reference", it)) }
            if (form.references.size < 4) add(Triple(if (form.references.isEmpty()) "Picture to change" else "One more", "reference", null))
        }
    }
    if (slots.isEmpty()) return
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 14.dp), Arrangement.spacedBy(8.dp)) {
        for ((title, role, path) in slots) Row(
            Modifier.clip(Round).border(1.dp, Ink.line, Round).clickable(role = Role.Button) { photo(role) }.heightIn(min = 52.dp).padding(end = if (path == null) 14.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (path != null) Photo(path, Modifier.size(52.dp), 200) else Icon(Icons.add, null, Modifier.padding(start = 12.dp).size(18.dp), Ink.soft)
            Text(title, Modifier.padding(start = 10.dp), color = if (path == null) Ink.soft else Ink.text, style = MaterialTheme.typography.labelMedium)
            if (path != null) IconButton(Icons.close, "Remove", tint = Ink.soft) {
                studio.change(when (role) { "start" -> form.copy(start = null); "end" -> form.copy(end = null); else -> form.copy(references = form.references - path) })
            }
        }
    }
}

@Composable
private fun Loras(studio: Studio, form: Form, family: Family, loras: List<Installed>, close: () -> Unit) = Sheet("LoRAs for ${family.title}", close) {
    if (loras.isEmpty()) Soft("A LoRA teaches a model one more thing: a style, a movement, a person. You have none for this model yet.", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), MaterialTheme.typography.bodyMedium)
    for (item in loras) {
        val use = form.loras.firstOrNull { it.file == item.file }
        Choice(item.title, use != null, item.triggers.takeIf { it.isNotEmpty() }?.let { "Words it knows: " + it.take(4).joinToString(", ") }) {
            val next = if (use == null) form.loras + LoraUse(item.file, item.title) else form.loras - use
            // A LoRA often only works when its own word is in the text.
            val word = item.triggers.firstOrNull()
            val prompt = if (use == null && word != null && item.triggers.none { it in form.prompt }) (form.prompt.trimEnd() + (if (form.prompt.isBlank()) "" else ", ") + word) else form.prompt
            studio.change(form.copy(loras = next, prompt = prompt))
        }
        if (use != null) Turn("Strength", use.weight, 0.0..1.5, Modifier.padding(horizontal = 20.dp)) { weight -> studio.change(form.copy(loras = form.loras.map { if (it.file == item.file) it.copy(weight = weight) else it })) }
    }
    Choice("Find LoRAs", false) { studio.screen = Screen.MODELS; close() }
    Soft("With a LoRA the phone needs about a third more time.", Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
}

@Composable
private fun Turn(title: String, value: Double, range: ClosedRange<Double>, modifier: Modifier = Modifier, onChange: (Double) -> Unit) = Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(title, style = MaterialTheme.typography.bodyMedium)
    Slider(
        value.toFloat(), { onChange(Math.round(it * 20) / 20.0) }, Modifier.weight(1f).padding(horizontal = 14.dp), valueRange = range.start.toFloat()..range.endInclusive.toFloat(),
        colors = SliderDefaults.colors(thumbColor = Ink.light, activeTrackColor = Ink.light, inactiveTrackColor = Ink.line),
    )
    Text("%.2f".format(java.util.Locale.ROOT, value), style = MaterialTheme.typography.labelMedium)
}

@Composable
private fun More(studio: Studio, form: Form, family: Family, close: () -> Unit) = Sheet("More", close) {
    Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(6.dp)) {
        if (family.can("negative")) Field(form.negative, "What should not be in it", lines = 4) { studio.change(form.copy(negative = it)) }
        if (!family.video && family.can("start") && form.start != null) Turn("How much may change", form.strength, 0.1..1.0) { studio.change(form.copy(strength = it)) }
        Number("Seed. The same number and the same settings give the same picture.", form.seed?.toString().orEmpty(), "Random") { studio.change(form.copy(seed = it.toLongOrNull()?.takeIf { n -> n in 0..4294967295L })) }
        Number("Steps. This model was made for ${family.recipe.steps}.", form.steps?.toString().orEmpty(), "${family.recipe.steps}") { studio.change(form.copy(steps = it.toIntOrNull()?.coerceIn(1, 60))) }
        if (family.can("negative")) Number("How strictly it follows your words", form.cfg?.toString().orEmpty(), "${family.recipe.cfg}", KeyboardType.Decimal) { studio.change(form.copy(cfg = it.toDoubleOrNull()?.coerceIn(1.0, 20.0))) }
    }
    Row(Modifier.padding(20.dp), Arrangement.spacedBy(8.dp)) {
        QuietButton("Back to normal") { studio.change(form.copy(seed = null, steps = null, cfg = null, strength = 0.6)) }
        QuietButton("Done", onClick = close)
    }
}

@Composable
private fun Number(title: String, value: String, hint: String, type: KeyboardType = KeyboardType.Number, onChange: (String) -> Unit) {
    var text by remember(value.isEmpty()) { mutableStateOf(value) }
    Column {
        Soft(title, Modifier.padding(top = 10.dp))
        Field(text, hint, keyboard = KeyboardOptions(keyboardType = type)) { text = it; onChange(it) }
    }
}

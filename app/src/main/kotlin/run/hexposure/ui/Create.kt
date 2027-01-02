package run.hexposure.ui

import android.media.Image
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.long
import run.hexposure.App
import run.hexposure.core.Downloader
import run.hexposure.core.Family
import run.hexposure.core.Find
import run.hexposure.core.Half
import run.hexposure.core.Installed
import run.hexposure.core.Kind
import run.hexposure.core.LoraUse
import run.hexposure.core.Quality
import run.hexposure.core.Shape
import run.hexposure.core.Size
import run.hexposure.core.Writer
import run.hexposure.data.Chip
import run.hexposure.data.Download
import run.hexposure.data.Settings
import run.hexposure.engine.JobState
import run.hexposure.engine.Made
import run.hexposure.engine.Stage
import run.hexposure.place.Computer
import run.hexposure.place.Place

private enum class Pick { MODEL, SHAPE, QUALITY, LENGTH, LORAS, MORE, WORDS }

/** One picture that somebody can give, and what it is for. */
private data class Slot(val role: String, val title: String, val path: String?)

/** The first screen: the picture, one sentence, and what it will be made with. The button is below, in the dock. */
@Composable
fun CreateScreen(studio: Studio) {
    val place = studio.place
    val engine by place.state.collectAsStateWithLifecycle()
    val all by place.models.collectAsStateWithLifecycle()
    val preview by place.preview.collectAsStateWithLifecycle()
    val reach = (place as? Computer)?.reach?.collectAsStateWithLifecycle()?.value
    val form = studio.form
    val model = remember(all, form.model) { studio.model(all) }
    val family = studio.family(model)
    val watch = studio.watch(place)
    val job = watch.job?.takeIf { !it.over }
    // While somebody writes the next one, the screen is about that, and the work goes on behind it.
    val busy = job != null && !studio.composing
    val failed = engine.now?.takeIf { it.stage == Stage.FAILED && job == null }
    var pick by remember { mutableStateOf<Pick?>(null) }
    var slot by remember { mutableStateOf<Slot?>(null) }
    var role by rememberSaveable { mutableStateOf("start") }
    var typing by remember { mutableStateOf(false) }
    var sound by remember { mutableStateOf(studio.app.settings.sound) }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? -> if (uri != null) { if (role == "source") studio.edit(uri) else studio.give(role, uri) } }
    val anything = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? -> if (uri != null) studio.larger(uri) }
    val film = studio.film
    fun photo(of: String, old: String? = null) {
        // What is to be changed can be a photo or a video, and the right model comes with it.
        val whole = of == "source" || of == "reference" && film == null && family?.recipe?.needs == "reference" && form.references.firstOrNull() == old && studio.films
        studio.instead = old
        role = if (whole) "source" else of
        photos.launch(PickVisualMediaRequest(if (whole) ActivityResultContracts.PickVisualMedia.ImageAndVideo else ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    val words = remember { FocusRequester() }
    /** A suggestion is on the screen, and nobody has taken one yet. */
    var hint by remember { mutableStateOf(false) }
    LaunchedEffect(studio.ask) {
        when (val ask = studio.ask) { null -> return@LaunchedEffect; Ask.Words -> words.requestFocus(); is Ask.Picture -> photo(ask.role) }
        studio.ask = null
    }
    LaunchedEffect(studio.picking) { if (studio.picking) { anything.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)); studio.picking = false } }
    BackHandler(studio.film != null && studio.shown != null) { studio.shown = null }
    BackHandler(studio.composing) { studio.composing = false }
    LaunchedEffect(studio.canvas?.id, busy) { studio.before = false }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val head = with(density) { WindowInsets.statusBars.getTop(this).toDp() } + 52.dp
        // The picture keeps its place while somebody types or something is drawn.
        var deep by remember { mutableIntStateOf(0) }
        var floor by remember { mutableStateOf(maxHeight * 0.62f) }
        // The keyboard is still on its way out when the typing is over.
        val keyboard = WindowInsets.ime.getBottom(density) > 0
        val still = typing || busy || keyboard
        // Who puts the keyboard away has finished typing. Without one on the screen there is nothing to put away.
        val focus = LocalFocusManager.current
        var came by remember { mutableStateOf(false) }
        LaunchedEffect(keyboard) { if (came && !keyboard) focus.clearFocus(); came = keyboard }
        // Back ends the typing first, also with a keyboard that isn't on the screen.
        BackHandler(typing) { focus.clearFocus() }
        // Whatever began the work, the words are written.
        LaunchedEffect(busy) { if (busy) focus.clearFocus() }
        val longest = film?.let { clip -> family?.takeIf { it.changes }?.let { place.outline.longest(it, clip.film) } ?: clip.film.seconds } ?: 0.0
        LaunchedEffect(deep, still, maxHeight) { if (deep > 0 && !still) floor = maxHeight - with(density) { deep.toDp() } }
        Easel(studio, head, floor, busy || job == null && studio.due != null, job?.step ?: 8, job?.video ?: (family?.video == true), !sound, preview?.takeIf { it.first == (job?.id ?: studio.due) }?.second, longest)
        val veil by animateFloatAsState(if (typing) 1f else 0f, tween(180), label = "veil")
        val ground = LocalGround.current
        // Words and buttons lie on the picture now, so it steps back further behind them than above.
        if (veil > 0f) Box(Modifier.fillMaxSize().drawBehind { drawRect(Brush.verticalGradient(0f to ground.copy(alpha = 0.5f * veil), 0.3f to ground.copy(alpha = 0.84f * veil), 1f to ground.copy(alpha = 0.9f * veil))) })

        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 12.dp, end = 7.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            PlaceChip(studio, over = true)
            Spacer(Modifier.weight(1f))
            val result = studio.result?.takeIf { !busy }
            if (result != null && remember(result.id) { studio.before(result) } != null) Peek(studio.before) { studio.before = it }
            if ((if (film != null && studio.shown == null) film.sound else studio.result?.sound == true) && !busy) IconButton(if (sound) Icons.sound else Icons.silent, if (sound) "Play without sound" else "Play with sound", over = true) { sound = !sound; studio.app.settings.sound = sound }
            IconButton(Icons.settings, "Settings", over = true) { studio.screen = Screen.SETTINGS }
        }

        Column(Modifier.align(Alignment.BottomCenter).widthIn(max = 640.dp).fillMaxWidth().onSizeChanged { deep = it.height }) {
            if (film != null && studio.shown == null && !busy && !typing) Cut(film, longest, { studio.at.floatValue }, Modifier.padding(horizontal = 16.dp).padding(bottom = 2.dp), studio::cut)
            Sentence(form.prompt, if (studio.wanted == Mode.EDIT || family?.mode == Mode.EDIT) "What should change?" else if (family?.video == true) "What happens?" else "What do you want to see?", typing, words, { typing = it; if (it && job != null) studio.composing = true }, studio::goOn, { hint = it }) { studio.change(studio.form.copy(prompt = it)) }
            if (hint && typing) Soft("Tap the grey words to take them.", Modifier.padding(horizontal = 16.dp, vertical = 9.dp))
            else if (form.prompt.isBlank() && !busy && (studio.wanted ?: family?.mode) == Mode.EDIT) Starts { studio.change(studio.form.copy(prompt = it)); words.requestFocus() }
            else Written(studio, family, job) { pick = Pick.WORDS }
            val face = if (job != null && !studio.composing) Face.WORK else if (failed != null) Face.FAILED else if (reach == Computer.Reach.AWAY) Face.AWAY else if (studio.trial != null && !typing) Face.TRIED else Face.SETTINGS
            AnimatedContent(face, Modifier.heightIn(min = 90.dp), { (fadeIn(tween(200, 100)) togetherWith fadeOut(tween(90))).using(SizeTransform(false) { _, _ -> snap() }) }, Alignment.BottomCenter, label = "face") { now ->
                when (now) {
                    Face.WORK -> Work(watch, engine.waiting.size, place)
                    Face.FAILED -> Said(failed?.error ?: "It did not work.", null) {
                        Chip("Try again", on = true) { place.clear(); studio.press() }
                        val less = family?.qualities?.filter { it.pixels < place.outline.quality(family, form.quality).pixels }?.maxByOrNull { it.pixels }
                        if (less != null) Chip("One size smaller") { place.clear(); studio.change(form.copy(quality = less.id)); studio.press() }
                        Chip("Close") { place.clear() }
                    }
                    Face.AWAY -> Said((place as? Computer)?.trouble?.collectAsStateWithLifecycle()?.value ?: "${place.name} doesn't answer.", null) { Chip("Use this phone", on = true) { studio.go(studio.app.here) } }
                    Face.TRIED -> {
                        val time = if (model != null && family != null) studio.plan(model, family).getOrNull()?.let(studio::expect) else null
                        Said("Like this?", "The mark does the whole piece" + (time?.let { ", $it." } ?: ".")) {
                            Chip("Try another one") { studio.make(trial = true) }
                            Chip("Back to the video") { studio.shown = null }
                        }
                    }
                    Face.SETTINGS -> Column {
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(6.dp)) {
                            val wanted = studio.wanted
                            if (wanted != null || model == null) Chip("Get a model for ${if (wanted == Mode.EDIT && film != null) "changing videos" else (wanted ?: Mode.PICTURE).models}", on = true) { studio.shop(Shelf.READY) }
                            else if (family == null) Chip(model.title, icon = Icons.models) { pick = Pick.MODEL }
                            else {
                                if (film != null && form.prompt.isNotBlank() && form.first == null && family.recipe.longest != null) {
                                    val time = remember(model, family, form, all, reach) { studio.plan(model, family, trial = true).getOrNull()?.let(studio::expect) }
                                    Chip("Try one picture" + (time?.let { ", $it" } ?: ""), icon = Icons.gallery) { studio.make(trial = true) }
                                }
                                Chip(studio.name(model, family)) { pick = Pick.MODEL }
                                for (one in slots(family, form)) Chip(one.title, icon = if (one.path == null) Icons.add else null, picture = one.path) { if (one.path == null && (studio.canvas == null || one.role == "end")) photo(one.role) else slot = one }
                                // A video that is changed keeps its shape and its length.
                                if (!family.changes) place.outline.run { size(family, quality(family, form.quality), form) }.let { Chip("${it.shape}, ${it.width} × ${it.height}") { pick = Pick.SHAPE } }
                                if (family.video && !family.changes) Chip("${form.seconds.takeIf { it in family.seconds } ?: family.seconds[1]} s") { pick = Pick.LENGTH }
                                val plan = remember(model, family, form, all, reach) { studio.plan(model, family) }
                                Chip(listOfNotNull(place.outline.quality(family, form.quality).title, plan.getOrNull()?.let(studio::expect)).joinToString(", ")) { pick = Pick.QUALITY }
                                if (family.can("lora")) {
                                    val used = form.loras.filter { use -> all.any { it.file == use.file && it.family == family.id } }
                                    Chip(if (used.isEmpty()) "LoRAs" else if (used.size == 1) used.first().title.take(24) else "${used.size} LoRAs", on = used.isNotEmpty()) { pick = Pick.LORAS }
                                }
                                Chip("More", on = form.seed != null || form.steps != null || form.cfg != null) { pick = Pick.MORE }
                            }
                        }
                        Box(Modifier.fillMaxWidth().heightIn(min = 44.dp), Alignment.Center) {
                            when {
                                typing && family?.recipe?.speech != null -> Soft("Words in \"quotation marks\" are spoken. A line that begins with \"Sound:\" says what else is heard.", Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                                typing && studio.composing -> Soft("Press the mark, and it waits until this one is done.", Modifier.padding(horizontal = 20.dp))
                                !typing -> Tabs(Mode.entries.map { it to it.title }, studio.wanted ?: family?.mode ?: Mode.PICTURE) { studio.choose(it) }
                            }
                        }
                    }
                }
            }
        }
    }

    slot?.let { one ->
        Sheet(one.title, { slot = null }) {
            val made = studio.canvas
            val last: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = { Photo(studio.app.gallery.small(made!!).path, Modifier.size(40.dp).clip(Round), 200) }
            if (one.role == "first") {
                Soft("The whole piece follows this picture.", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), MaterialTheme.typography.bodyMedium)
                Choice("Try another one", false) { studio.make(trial = true); slot = null }
                Choice("Without this picture", false) { studio.leave(one.role, one.path.orEmpty()); slot = null }
                return@Sheet
            }
            if (made?.video == true && one.role == "source") Choice("Your last video", false, trailing = last) { studio.edit(made); slot = null }
            else if (made != null && one.role != "source") Choice(if (made.video) "The end of your last video" else "Your last picture", false, trailing = last) { studio.instead = one.path; studio.take(made, one.role); slot = null }
            Choice("From your photos", false) { photo(one.role, one.path); slot = null }
            if (one.path != null) Choice(if (one.role == "source") "Without this video" else "Without this picture", false) { studio.leave(one.role, one.path); slot = null }
        }
    }
    val close = { pick = null }
    when (pick) {
        Pick.MODEL -> Sheet("Model", close) {
            // The other models are behind the other words: Picture, Video, Edit.
            val models = all.filter { it.kind == Kind.MODEL && (family == null || studio.family(it)?.mode == family.mode) }
            for (item in models) {
                val its = studio.family(item)
                Choice(item.title, item.file == model?.file, listOfNotNull(its?.let { if (studio.ours(item, it)) it.line else "Made from ${it.title}." }, if (!studio.ready(item)) "Parts are missing. Open Models." else null).joinToString(" "), enabled = its != null && studio.ready(item)) {
                    studio.pick(item)
                    close()
                }
            }
            Choice(if (models.isEmpty()) "Get a model" else "Get more models", false) { studio.shop(Shelf.READY); close() }
        }
        Pick.SHAPE -> Sheet("Shape", close) {
            if (family != null) Shapes(form, family, place.outline) { studio.change(it); close() }
        }
        Pick.QUALITY -> if (family != null && model != null) Sheet("Quality", close) {
            for (quality in family.qualities) {
                val size = if (family.changes) place.outline.size(family, quality, form.shape, film?.film?.even) else place.outline.size(family, quality, form)
                val time = remember(quality, form) { runCatching { place.plan(studio.wish(model, family).copy(quality = quality.id)) }.getOrNull() }
                Choice(quality.title, quality == place.outline.quality(family, form.quality), (if (family.changes) "The change is drawn in ${size.width} × ${size.height}" else "${size.width} × ${size.height}") + (time?.let { studio.expect(it) }?.let { " · $it" } ?: "")) { studio.change(form.copy(quality = quality.id, size = null)); close() }
            }
            Soft(
                when {
                    studio.app.settings.times.factor(place.clock(family, form.quality)) != null -> "The times come from what ${if (place.far) place.name else "this phone"} did before."
                    place.far -> "The times are guesses until ${place.name} has made something in this quality."
                    studio.app.phone().npu == null -> "This device has no NPU that Graven can use, so it will take long."
                    else -> "The times are guesses until this phone has made something with this model."
                },
                Modifier.padding(20.dp),
            )
        }
        Pick.LENGTH -> if (family != null) Sheet("Length", close) {
            for (seconds in family.seconds) Choice("$seconds seconds", seconds == form.seconds, "${place.outline.frames(family, seconds)} pictures") { studio.change(form.copy(seconds = seconds)); close() }
        }
        Pick.LORAS -> if (family != null) Loras(studio, form, family, all.filter { it.kind == Kind.LORA && it.family == family.id }, close)
        Pick.MORE -> if (family != null) More(studio, form, family, close)
        Pick.WORDS -> if (family != null) Words(studio, form, family, close)
        null -> Unit
    }
}

/** Whether a picture is given that this model uses. */
private fun gives(form: Form, family: Family?) = family != null && (family.can("start") && form.start != null || family.can("end") && form.end != null || family.can("reference") && form.references.isNotEmpty())

/** The size of the given picture, if the result gets its shape. */
private fun like(form: Form, family: Family?): Size? = form.given?.takeIf { form.follow && gives(form, family) }

private enum class Face { SETTINGS, WORK, FAILED, AWAY, TRIED }

/** The pictures that this model can use. */
private fun slots(family: Family, form: Form): List<Slot> = buildList {
    if (family.changes) {
        add(Slot("source", if (form.film == null) "Video to change" else "Video", form.film?.still))
        form.first?.let { add(Slot("first", "Like this", it.path)) }
        form.references.forEachIndexed { i, path -> add(Slot("reference", "Picture ${i + 1}", path)) }
        if (form.references.size < 3) add(Slot("reference", if (form.references.isEmpty()) "Show it a picture" else "One more", null))
        return@buildList
    }
    if (family.can("start")) add(Slot("start", if (!family.video) "From a picture" else if (form.start == null) "Start picture" else "Start", form.start))
    if (family.can("end") && (form.start != null || form.end != null)) add(Slot("end", if (form.end == null) "End picture" else "End", form.end))
    if (family.can("reference")) {
        form.references.forEachIndexed { i, path -> add(Slot("reference", if (i == 0) "To change" else "Image ${i + 1}", path)) }
        if (form.references.size < 3) add(Slot("reference", if (form.references.isEmpty()) "Picture to change" else "One more", null))
    }
}

/** What somebody wants, in their own words. It is the largest thing on the screen, and can be changed right there. Grey words behind it say how it could go on. */
@Composable
private fun Sentence(
    text: String, hint: String, typing: Boolean, words: FocusRequester, onTyping: (Boolean) -> Unit, goOn: suspend (String) -> String?, onHint: (Boolean) -> Unit, onChange: (String) -> Unit,
) {
    val style = sentence(text.length)
    val settings = (LocalContext.current.applicationContext as App).settings
    // Words that come from elsewhere are gone on with at their end.
    var value by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    if (value.text != text) value = TextFieldValue(text, TextRange(text.length))
    // For which words, and how they could go on. Who types just that keeps what is left of it.
    var guess by remember { mutableStateOf<Pair<String, String>?>(null) }
    val atEnd = value.selection.collapsed && value.selection.end == text.length
    val more = guess?.let { (of, next) -> (of + next).takeIf { text.length >= of.length && it.length > text.length && it.startsWith(text) }?.drop(text.length) }?.takeIf { typing && atEnd }
    LaunchedEffect(text, typing, atEnd) {
        if (!typing || !atEnd || more != null) return@LaunchedEffect
        delay(140)
        guess = goOn(text)?.let { text to it }
    }
    LaunchedEffect(more != null) { onHint(more != null && settings.taken < 2) }
    fun take() { if (more != null) { settings.taken++; onChange(text + more) } }
    BasicTextField(
        value, { value = it; if (it.text != text) onChange(it.text) },
        Modifier.fillMaxWidth().focusRequester(words).onFocusChanged { onTyping(it.isFocused) }.semantics {
            contentDescription = hint
            if (more != null) customActions = listOf(CustomAccessibilityAction("Go on with $more") { take(); true })
        },
        textStyle = style.copy(color = Ink.text), cursorBrush = SolidColor(Ink.light), maxLines = if (typing) 9 else 3, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        decorationBox = { inner ->
            Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 4.dp), Alignment.BottomStart) {
                if (text.isEmpty()) Text(hint, color = Ink.soft, style = style)
                Box {
                    if (more != null) Ghost(text, more, style, ::take)
                    inner()
                }
            }
        },
    )
}

/** Lies under the typed words, in the same places, and shows only what could follow them. A tap on that takes it. */
@Composable
private fun Ghost(text: String, more: String, style: TextStyle, take: () -> Unit) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        buildAnnotatedString { withStyle(SpanStyle(Color.Transparent)) { append(text) }; append(more) },
        Modifier.clearAndSetSemantics {}.pointerInput(text, more) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val seen = layout ?: return@awaitEachGesture
                // A finger is wider than a letter.
                val near = (text.length until text.length + more.length).any { it < seen.layoutInput.text.length && seen.getBoundingBox(it).inflate(10.dp.toPx()).contains(down.position) }
                if (!near) return@awaitEachGesture
                down.consume()
                if (waitForUpOrCancellation(PointerEventPass.Initial) != null) take()
            }
        },
        color = Ink.soft, style = style, onTextLayout = { layout = it },
    )
}

/** The beginnings of sentences that say what should change. */
@Composable
private fun Starts(onChoose: (String) -> Unit) = Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(6.dp)) {
    for ((title, text) in STARTS) Chip(title) { onChoose(text) }
}

private val STARTS = listOf("Remove" to "Remove the ", "Swap" to "Replace the ", "Add" to "Add ", "New place" to "Change the background to ", "New look" to "Make it look like ")

/** Says that the sentence is written out for the model, and leads to the text. */
@Composable
private fun Written(studio: Studio, family: Family?, job: JobState?, open: () -> Unit) {
    if (family == null || studio.wanted != null || !family.can("improve") || studio.place.catalogue.writer == null) return
    val form = studio.form
    val used = form.loras.filter { use -> studio.place.models.value.any { it.file == use.file && it.family == family.id } }
    val name = studio.name(studio.model(studio.place.models.value), family)
    val whom = name + when (used.size) { 0 -> ""; 1 -> " and ${used.first().title}"; else -> " and ${used.size} LoRAs" }
    val line = when {
        studio.writer == null -> "Get help with the words"
        job?.words != null && !studio.composing -> "What $name reads"
        !form.improve -> "$whom reads it as it is"
        form.words != null -> "Your own version for $whom"
        else -> "Written out for $whom"
    }
    Row(Modifier.padding(horizontal = 8.dp).clip(Round).clickable(role = Role.Button, onClick = open).heightIn(min = 36.dp).padding(horizontal = 8.dp), Arrangement.spacedBy(7.dp), Alignment.CenterVertically) {
        Icon(Icons.pen, null, Modifier.size(15.dp), Ink.soft)
        Text(line, Modifier.weight(1f, false), Ink.soft, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(Icons.next, null, Modifier.size(14.dp), Ink.soft)
    }
}

/** What the model reads. Somebody can change it, ask for another one, or send their own words as they are. */
@Composable
private fun Words(studio: Studio, form: Form, family: Family, close: () -> Unit) = Sheet("What ${studio.name(studio.model(studio.place.models.value), family)} reads", close) {
    val place = studio.place
    val writer = place.catalogue.writer
    val downloads by place.downloads.collectAsStateWithLifecycle()
    val job = studio.watch(place).job?.takeIf { !it.over && !studio.composing }
    val scope = rememberCoroutineScope()
    val model = studio.model(place.models.value)
    var text by remember { mutableStateOf(form.words ?: job?.words ?: if (job == null) (form.first?.words ?: studio.read(model, family)).orEmpty() else "") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun write(again: Int) {
        if (model == null) return
        busy = true
        error = null
        if (!place.far) text = ""
        scope.launch {
            try { text = place.write(studio.wish(model, family).copy(words = null, again = again), model, family) { if (busy && it.isNotEmpty()) text = it } ?: form.prompt } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = e.message ?: "That did not work." }
            busy = false
        }
    }
    var turn by remember { mutableIntStateOf(0) }
    val inside = Modifier.padding(horizontal = 20.dp)
    if (studio.writer == null && writer != null) return@Sheet Column(inside, Arrangement.spacedBy(12.dp)) {
        Text("Every model was trained on its own kind of text. The Writer is a language model on ${place.name}. It turns your sentence into what the model knows best, with the word that starts each of your LoRAs.", style = MaterialTheme.typography.bodyMedium)
        if (downloads.any { it.waits && it.sha256 == writer.file.sha256 }) Soft("It is being downloaded.")
        else MainButton("Download to ${place.name}", detail = run.hexposure.core.Downloader.bytes(writer.file.size)) { place.get(writer); close() }
        Soft("Licence: ${writer.licence.name}.")
    }
    LaunchedEffect(Unit) { if (text.isEmpty() && form.improve && form.prompt.isNotBlank() && job == null) write(0) }
    Column(inside, Arrangement.spacedBy(10.dp)) {
        when {
            busy && !place.far -> Text(text.ifEmpty { "Writing." }, Modifier.heightIn(min = 96.dp), Ink.soft, style = MaterialTheme.typography.bodyLarge)
            busy -> Text("Writing. The first time takes half a minute, and then a few seconds.", Modifier.heightIn(min = 96.dp), Ink.soft, style = MaterialTheme.typography.bodyLarge)
            form.prompt.isBlank() -> Text("Write what you want to see, and read here what becomes of it.", color = Ink.soft, style = MaterialTheme.typography.bodyLarge)
            text.isNotEmpty() -> Field(text, "What the model reads", lines = 40, minLines = 3) { text = it }
            !form.improve -> Text(form.prompt, style = MaterialTheme.typography.bodyLarge)
            job != null -> Text("It writes your words out when it's their turn.", color = Ink.soft, style = MaterialTheme.typography.bodyLarge)
        }
        error?.let { Text(it, color = Ink.alarm, style = MaterialTheme.typography.bodyMedium) }
        if (text.isNotEmpty() && !busy) MainButton("Use this text") { studio.change(studio.form.copy(words = text.trim(), improve = true)); close() }
        if (form.improve && form.prompt.isNotBlank() && !busy && job == null) QuietButton(if (text.isEmpty()) "Write it" else "Write another one", Modifier.fillMaxWidth()) { write(++turn) }
        Toggle("Write my words out", "Off, the model reads exactly what you wrote.", form.improve) { studio.change(studio.form.copy(improve = it, words = null)); if (!it) text = "" }
    }
}

/** What goes on while something is made: how long it still takes, and what it does now. */
@Composable
private fun Work(watch: Watch, waiting: Int, place: Place) {
    val reach = (place as? Computer)?.reach?.collectAsStateWithLifecycle()?.value
    val job = watch.job
    if (reach == Computer.Reach.AWAY) return Said("${place.name} is out of reach", "It goes on working. The ${if (job?.video == true) "video" else "picture"} comes when it is back.")
    val stage = job?.let(::stageText).orEmpty()
    val more = if (waiting > 0) ", $waiting more waiting" else ""
    val count = watch.count
    if (count == null || job?.resting == true) return Said(stage, if (waiting > 0) "$waiting more waiting" else null)
    Column(Modifier.fillMaxWidth().heightIn(min = 90.dp).padding(horizontal = 20.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Row(Modifier.clearAndSetSemantics {}) {
            Text("${count.first}", Modifier.alignByBaseline(), style = Count)
            Text(count.second, Modifier.alignByBaseline().padding(start = 4.dp), Ink.soft, style = MaterialTheme.typography.headlineSmall)
        }
        Text(stage + more, Modifier.padding(top = 2.dp).semantics { liveRegion = LiveRegionMode.Polite }, Ink.soft, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
}

/** A short message in the place of the settings, with what can be done about it. */
@Composable
private fun Said(title: String, line: String?, ways: (@Composable () -> Unit)? = null) = Column(
    Modifier.fillMaxWidth().heightIn(min = 90.dp).padding(horizontal = 20.dp).semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.Center, Alignment.CenterHorizontally,
) {
    Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis)
    if (line != null) Text(line, Modifier.padding(top = 2.dp), Ink.soft, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    if (ways != null) Row(Modifier.padding(top = 4.dp).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) { ways() }
}

/** How large it gets with this form. */
private fun run.hexposure.core.Outline.size(family: Family, quality: Quality, form: Form): Size = frame(family, quality, form.shape, like(form, family), form.size.takeIf { form.typed(family) }).size

/** All shapes at a glance, each with the size that it gets here, and a size of one's own. */
@Composable
private fun Shapes(form: Form, family: Family, outline: run.hexposure.core.Outline, take: (Form) -> Unit) {
    val quality = outline.quality(family, form.quality)
    val typed = form.typed(family)
    val changes = family.can("reference") && form.references.isNotEmpty()
    fun text(size: Size) = "${size.width} × ${size.height}"
    if (gives(form, family)) form.given?.let { given ->
        Choice("Like your picture, ${given.shape}", form.follow && !typed, "${text(given)} becomes ${text(outline.size(family, quality, form.shape, given))}", trailing = { Outline(given.ratio) }) { take(form.copy(follow = true, size = null)) }
    }
    val chosen = form.shape.takeIf { !typed && like(form, family) == null }
    Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp), Arrangement.spacedBy(4.dp)) {
        // The tall ones above, and the same ones lying down below them.
        for (row in listOf(listOf(Shape.TALL, Shape.BOOK, Shape.PORTRAIT, Shape.FEED, Shape.SQUARE), listOf(Shape.WIDE, Shape.PHOTO, Shape.LANDSCAPE, Shape.SCREEN, Shape.CINEMA))) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
            for (shape in row) {
                val size = outline.size(family, quality, shape)
                Column(
                    Modifier.weight(1f).clip(Round).background(if (shape == chosen) Ink.line else Color.Transparent).clickable(role = Role.Button) { take(form.copy(shape = shape, follow = false, size = null)) }
                        .semantics { selected = shape == chosen }.padding(vertical = 10.dp),
                    Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
                ) {
                    Outline(shape.ratio, shape == chosen)
                    Text(shape.title, color = if (shape == chosen) Ink.text else Ink.soft, style = MaterialTheme.typography.labelLarge)
                    Text("${size.width}×${size.height}", color = Ink.soft, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }
    }
    if (changes) return
    val now = remember { form.size ?: outline.size(family, quality, form) }
    var wide by remember { mutableStateOf("${now.width}") }
    var tall by remember { mutableStateOf("${now.height}") }
    val wanted = Size(wide.toIntOrNull() ?: 0, tall.toIntOrNull() ?: 0)
    val whole = wanted.width > 0 && wanted.height > 0
    val fits = if (whole) outline.fit(wanted) else now
    Column(Modifier.padding(horizontal = 20.dp).padding(top = 14.dp)) {
        Text("Your own size", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            val keys = KeyboardOptions(keyboardType = KeyboardType.Number)
            Field(wide, "Width", Modifier.weight(1f), keyboard = keys) { wide = it.filter(Char::isDigit).take(5) }
            Text("×", color = Ink.soft)
            Field(tall, "Height", Modifier.weight(1f), keyboard = keys) { tall = it.filter(Char::isDigit).take(5) }
            // The quality with about as many dots has the right number of steps for it.
            Chip("Use it", on = whole) { if (whole) take(form.copy(size = fits, quality = outline.near(family, fits).id)) }
        }
        Soft(
            if (!whole) "Width and height in dots." else listOfNotNull(if (fits == wanted) "Comes out exactly like that, as ${fits.shape}." else "Becomes ${text(fits)}, as ${fits.shape}.", outline.risk(family, fits)).joinToString(" "),
            Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun Outline(shape: Double, on: Boolean = false) = Box(Modifier.size(30.dp), Alignment.Center) {
    val ratio = shape.toFloat()
    Box(Modifier.size(if (ratio >= 1) 26.dp else 26.dp * ratio, if (ratio >= 1) 26.dp / ratio else 26.dp).border(1.5.dp, if (on) Ink.light else Ink.soft))
}

@Composable
private fun Loras(studio: Studio, form: Form, family: Family, loras: List<Installed>, close: () -> Unit) = Sheet("LoRAs for ${family.title}", close) {
    if (loras.isEmpty()) Soft("A LoRA teaches a model one more thing: a style, a movement, a person. You have none for this model yet.", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), MaterialTheme.typography.bodyMedium)
    // The two halves of a LoRA for Wan belong together, so they are one line here.
    fun label(item: Installed) = if (Half.of(item.file) != null) item.file else item.title
    fun twin(item: Installed) = if (family.halves) Half.twin(item, loras.filter { it.page == item.page }, ::label) else null
    for (item in loras) {
        val twin = twin(item)
        if (twin != null && Half.of(label(item)) == Half.LOW && twin(twin) == item) continue
        val both = listOfNotNull(item, twin)
        val use = form.loras.firstOrNull { it.file == item.file }
        Choice(item.title, use != null, listOfNotNull(if (twin != null) "Both halves." else if (family.halves && Half.of(label(item)) != null) "Only one half. It works better with the other one from its page." else null, item.triggers.takeIf { it.isNotEmpty() }?.let { "Words it knows: " + it.take(4).joinToString(", ") }).joinToString(" ").ifEmpty { null }) {
            val without = form.loras.filter { l -> both.none { it.file == l.file } }
            val next = if (use == null) without + both.map { LoraUse(it.file, it.title) } else without
            // A LoRA often only works when its own word is in the text.
            val word = item.triggers.firstOrNull()
            val prompt = if (use == null && word != null && item.triggers.none { it in form.prompt }) (form.prompt.trimEnd() + (if (form.prompt.isBlank()) "" else ", ") + word) else form.prompt
            studio.change(form.copy(loras = next, prompt = prompt))
        }
        if (use != null) Turn("Strength", use.weight, 0.0..1.5, Modifier.padding(horizontal = 20.dp)) { weight -> studio.change(form.copy(loras = form.loras.map { l -> if (both.any { it.file == l.file }) l.copy(weight = weight) else l })) }
    }
    Choice("Find LoRAs", false) { studio.hunt.look(kind = Kind.LORA, familyId = family.id, asked = ""); studio.hunt.text = ""; studio.shop(Shelf.FIND); close() }
    if (!studio.place.far) Soft("With a LoRA the phone needs about a third more time.", Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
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
    // Where there is a Writer, this is beside its text.
    if (family.can("improve") && studio.place.catalogue.writer == null && family.parts.any { it.role == "helper" && studio.place.stock.of(it.file) != null }) Column(Modifier.padding(horizontal = 20.dp)) {
        Toggle("Write my words out", "A small language model turns a short description into the long one that this model works best with.", form.improve) { studio.change(form.copy(improve = it)) }
    }
    Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(6.dp)) {
        if (family.can("negative")) Field(form.negative, "What should not be in it", lines = 4) { studio.change(form.copy(negative = it)) }
        if (!family.video && family.can("start") && form.start != null) Turn("How much may change", form.strength, 0.1..1.0) { studio.change(form.copy(strength = it)) }
        Number("Seed. The same number and the same settings give the same picture.", form.seed?.toString().orEmpty(), "Random") { studio.change(form.copy(seed = it.toLongOrNull()?.takeIf { n -> n in 0..4294967295L })) }
        Number("Steps. This model was made for ${family.recipe.steps}.", form.steps?.toString().orEmpty(), "${studio.place.outline.quality(family, form.quality).steps ?: family.recipe.steps}") { studio.change(form.copy(steps = it.toIntOrNull()?.coerceIn(1, 60))) }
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

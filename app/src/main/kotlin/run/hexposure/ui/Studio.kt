package run.hexposure.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlin.math.abs
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import run.hexposure.App
import run.hexposure.core.CantPlan
import run.hexposure.core.Catalogue
import run.hexposure.core.Family
import run.hexposure.core.Film
import run.hexposure.core.Given
import run.hexposure.core.Installed
import run.hexposure.core.Kind
import run.hexposure.core.Library
import run.hexposure.core.LoraUse
import run.hexposure.core.Plan
import run.hexposure.core.Shape
import run.hexposure.core.Size
import run.hexposure.core.Wish
import run.hexposure.core.Writing
import run.hexposure.data.Clip
import run.hexposure.data.Gallery
import run.hexposure.data.Pictures
import run.hexposure.data.Settings
import run.hexposure.data.Sources
import run.hexposure.engine.EngineState
import run.hexposure.engine.Job
import run.hexposure.engine.Made
import run.hexposure.engine.Source
import run.hexposure.engine.Stage
import run.hexposure.engine.Upscale
import run.hexposure.place.Computer
import run.hexposure.place.ComputerService
import run.hexposure.place.Known
import run.hexposure.place.Place

enum class Screen(val title: String) { CREATE("Create"), GALLERY("Gallery"), MODELS("Models"), SETTINGS("Settings") }

/** What somebody wants to do. Each model is made for one of these, and the last of them is for finished pictures and videos. */
enum class Mode(val title: String, val models: String) { PICTURE("Picture", "pictures"), VIDEO("Video", "videos"), EDIT("Edit", "changing pictures"), LARGER("Larger", "larger pictures") }

val Family.mode: Mode get() = when {
    larger -> Mode.LARGER
    changes || recipe.needs == "reference" || can("reference") && !can("start") -> Mode.EDIT
    video -> Mode.VIDEO
    else -> Mode.PICTURE
}

/** How something was before it changed: a piece of a video, or a picture. */
data class Once(val clip: Clip? = null, val picture: String? = null)

/** What is missing before something can be made. */
sealed interface Ask {
    data object Words : Ask
    data class Picture(val role: String) : Ask
}

/** The first picture of a video, changed as somebody wants to have it, and the words that it was made with. */
@Serializable
data class Tried(val path: String, val words: String? = null)

/** What is filled in on the Create screen. */
@Serializable
data class Form(
    val model: String? = null,
    val prompt: String = "",
    val negative: String = "",
    val shape: Shape = Shape.PORTRAIT,
    val quality: String = "good",
    val seconds: Int = 5,
    val seed: Long? = null,
    val steps: Int? = null,
    val cfg: Double? = null,
    val strength: Double = 0.6,
    val loras: List<LoraUse> = emptyList(),
    val start: String? = null,
    val end: String? = null,
    val references: List<String> = emptyList(),
    val improve: Boolean = true,
    /** How large the first given picture is. */
    val given: Size? = null,
    /** Whether the result gets the shape of that picture. */
    val follow: Boolean = true,
    /** A size that somebody typed. It goes before every shape. */
    val size: Size? = null,
    /** The model that was used last for each of the modes. */
    val models: Map<Mode, String> = emptyMap(),
    /** What the model reads, once somebody has read or changed it. Any change of what it was made from takes it away. */
    val words: String? = null,
    /** The video to change. */
    val film: Clip? = null,
    /** One picture that was tried out first. The video follows it. */
    val first: Tried? = null,
    /** Making something and changing something have a form each, with words and pictures of its own. This is the one for changing. */
    val edits: Boolean = false,
    /** The other form, and what the first screen showed when it was left. */
    val other: Form? = null,
    val seen: String? = null,
) {
    /** What somebody wrote and chose to see in another form. The model and its settings stay. */
    fun with(now: Form) = copy(prompt = now.prompt, negative = now.negative, shape = now.shape, start = now.start, end = now.end, references = now.references, given = now.given, follow = now.follow, size = now.size, film = now.film, seen = now.seen)
    /** A picture that is changed keeps its own shape. */
    fun typed(family: Family): Boolean = size != null && !(family.can("reference") && references.isNotEmpty()) && !family.changes
    /** What the written text depends on. */
    val source: List<Any?> get() = listOf(model, prompt, loras, start, end, references, film, seconds.takeIf { words != null })
    /** What the picture that was tried out depends on. The piece may still become longer or shorter. */
    val trial: List<Any?> get() = listOf(model, prompt, words, loras, references, film?.path, film?.begin)
}

class Studio(application: Application) : AndroidViewModel(application) {
    val app = application as App
    var screen by mutableStateOf(Screen.CREATE)
    /** The part of Models that is open. */
    var shelf by mutableStateOf(Shelf.READY)
    /** Where the work is done, and whose models the screens show. */
    var place by mutableStateOf(app.computers.value.firstOrNull { it.key == app.settings.place } ?: app.here)
        private set
    var form by mutableStateOf(draft(place))
        private set
    var message by mutableStateOf<String?>(null)
    /** The result that the Create screen shows. */
    var shown by mutableStateOf<Made?>(null)
    /** A result that is open over everything else. */
    var open by mutableStateOf<Made?>(null)
    /** A picture or video that isn't a result, over the whole screen. */
    var glass by mutableStateOf<Look?>(null)
    /** How close the one on the whole screen is. */
    val near = Near()
    fun look(made: Made) { near.begin(spot(made.id), made.width.toFloat() / made.height); open = made }
    fun look(one: Look) { near.begin(spot(one.path), one.ratio); glass = one }
    /** Where a picture is on this screen. */
    fun spot(id: String) = near.spots[screen.name + id]
    /** A mode that has no model yet. */
    var wanted by mutableStateOf<Mode?>(null)
    /** Somebody writes the next wish while something is drawn. */
    var composing by mutableStateOf(false)
    /** A result that is finished and not in the gallery yet. Until it is, the screen stays as it was. */
    var due by mutableStateOf<String?>(null)
        private set
    /** What the first screen has to ask before it can begin. */
    var ask by mutableStateOf<Ask?>(null)
    /** The colour behind the first screen. It comes from the picture there. */
    var tint by mutableStateOf(Ink.ground)
    private val watches = HashMap<String, Watch>()
    /** What the user wants to have larger. The sheet about it is open then. */
    var source by mutableStateOf<Source?>(null)
        private set
    /** The first screen shows how a changed video was before. */
    var before by mutableStateOf(false)
    /** Where the video on the first screen plays now, in seconds. */
    val at = mutableFloatStateOf(0f)
    val hunt = Hunt(app, viewModelScope, { place }) { message = it }
    /** A computer that a link offers. The user decides. */
    var offer by mutableStateOf<String?>(null)
    /** A link that somebody shared with the app, for the Models screen. */
    var link by mutableStateOf<String?>(null)

    init {
        app.scope.launch {
            app.gallery.refresh()
            if (app.library.rescan(app.downloads::describe) > 0) app.refresh()
            app.learn()
        }
        viewModelScope.launch {
            var last: String? = null
            app.engine.state.collect { state ->
                hear(app.here, state)
                val now = state.now ?: return@collect
                if (!now.over || now.id == last) return@collect
                last = now.id
                if (now.stage == Stage.DONE) finished(now.id, now.family, now.expected, now.seconds - now.rested)
            }
        }
        viewModelScope.launch {
            val known = HashMap<Computer, kotlinx.coroutines.Job>()
            app.computers.collect { all ->
                (known.keys - all.toSet()).forEach { known.remove(it)?.cancel() }
                for (one in all - known.keys) known[one] = viewModelScope.launch {
                    launch { one.troubles.collect { message = it } }
                    launch { one.state.collect { hear(one, it) } }
                    one.ended.collect { end ->
                        val made = end.made ?: return@collect
                        val family = one.catalogue.family(made.family) ?: return@collect
                        val quality = if (family.larger) one.outline.quality(family, Size(made.width, made.height)).id else made.wish?.pace.orEmpty()
                        finished(made.id, one.clock(family, quality), end.expected, made.seconds)
                    }
                }
            }
        }
    }

    /** Follows the work of a place, for the mark. */
    fun watch(place: Place): Watch = watches.getOrPut(place.key) {
        Watch(place, app.settings) { id -> place.catalogue.family(id)?.let { f -> f.recipe.secondPass != null || f.parts.any { it.role == "hires_model" } } == true }
    }

    private fun hear(from: Place, state: EngineState) {
        val watch = watch(from)
        val before = watch.phase
        watch.hear(state)
        val done = state.now?.takeIf { it.stage == Stage.DONE && before == Watch.Phase.WORKING && from === place && shown?.id != it.id }?.id
        if (done != null) {
            due = done
            viewModelScope.launch { delay(3000); if (due == done) due = null }
        }
        if (watch.phase == Watch.Phase.FAILED && before == Watch.Phase.WORKING && (screen != Screen.CREATE || from !== place)) message = state.now?.error ?: "It did not work."
        if (from === place && state.now?.over != false) composing = false
    }

    private fun finished(id: String, clock: String, expected: Double, seconds: Double) = viewModelScope.launch {
        withContext(Dispatchers.IO) { app.gallery.refresh() }
        val made = app.gallery.items.value.firstOrNull { it.id == id }
        if (made != null) shown = made
        if (made != null && tried(made)) change(form.copy(first = Tried(app.gallery.file(made).path, made.words)))
        if (due == id) due = null
        if (made == null) return@launch
        if (expected > 0) app.settings.times = app.settings.times.run { learn(clock, expected, seconds, factor(clock)) }
        if (app.settings.saveToPhotos) save(made, false)
    }

    /** This picture shows what would become of the video that is being changed now. */
    private fun tried(made: Made): Boolean = made.wish?.let { it.trial && it.prompt == form.prompt && it.begin == form.film?.begin && it.pictures.any { p -> p.role == "source" && p.path == form.film?.path } } == true

    /** The picture that was tried out, while the first screen shows it. */
    val trial: Made? get() = shown?.takeIf { film != null && form.first?.path == app.gallery.file(it).path }

    /** What a changed video or picture was before, as long as it is still there. */
    fun before(made: Made): Once? {
        val wish = made.wish ?: return null
        fun path(vararg roles: String) = wish.pictures.firstOrNull { it.role in roles }?.path?.takeIf { File(it).isFile }
        wish.film?.let { film -> return path("source")?.let { Once(clip = Clip(it, film, wish.begin, if (made.video) made.frames / maxOf(1, made.fps).toDouble() else 0.0)) } }
        // Only where it lies under the new one line by line.
        val shape = wish.like?.takeIf { !made.video } ?: return null
        return path("reference", "start")?.takeIf { abs(shape.ratio / (made.width.toDouble() / made.height) - 1) < 0.04 }?.let { Once(picture = it) }
    }

    private fun draft(of: Place): Form = app.settings.draft(of.key)?.let { runCatching { Catalogue.json.decodeFromString(Form.serializer(), it) }.getOrNull() } ?: Form()

    /** Goes on in another place. What the user wrote and chose to see comes along, the model and its settings are the ones from last time there. */
    fun go(next: Place) {
        if (next === place) return
        val now = form
        place = next
        app.settings.place = next.key
        wanted = null
        composing = false
        val there = draft(next).let { if (it.edits == now.edits) it else (it.other ?: Form()).copy(edits = now.edits, models = it.models, other = it.copy(other = null)) }
        change(there.with(now).copy(other = now.other?.let { (there.other ?: Form(edits = it.edits)).with(it) } ?: there.other))
        hunt.leave()
    }

    fun add(known: Known) {
        val computer = app.add(known).also { it.listen() }
        go(computer)
        viewModelScope.launch {
            withTimeoutOrNull(5000) { computer.reach.first { it == Computer.Reach.THERE } }
            val some = computer.models.value.any { it.kind == Kind.MODEL }
            message = if (some) "${known.name} is ready." else "${known.name} is ready. Get a model for it first."
            if (some) screen = Screen.CREATE else shop(Shelf.READY)
        }
    }

    fun shop(shelf: Shelf) {
        this.shelf = shelf
        screen = Screen.MODELS
    }

    fun forget(computer: Computer) {
        if (place === computer) go(app.here)
        app.forget(computer)
    }

    fun change(next: Form) {
        // No model reads more than about a thousand words, and the engine takes only so much at once.
        val same = next.source == form.source
        val mode = next.model?.let { file -> place.models.value.firstOrNull { it.file == file } }?.let(::family)?.mode
        form = next.copy(
            prompt = next.prompt.take(WORDS), negative = next.negative.take(WORDS), words = next.words.takeIf { same || next.words != form.words },
            models = if (mode != null) next.models + (mode to next.model) else next.models, edits = if (mode != null) mode == Mode.EDIT else next.edits,
        ).let { it.copy(first = it.first.takeIf { _ -> next.first != form.first || it.trial == form.trial }) }
        app.settings.setDraft(place.key, Catalogue.json.encodeToString(Form.serializer(), form))
    }

    private val online = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { app.computers.value.forEach { it.hurry() } }
    }
    init { runCatching { app.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(online) } }
    override fun onCleared() { runCatching { app.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(online) } }

    /** When the app comes to the screen: what was going on without it is shown, and waiting downloads go on. */
    fun wake() {
        app.engine.bind()
        app.computers.value.forEach { it.listen() }
        app.scope.launch { app.downloads.wake(); app.gallery.refresh() }
    }

    /** The app left the screen. */
    fun sleep() {
        // It keeps the line open until everything is here. Android may refuse that, and then the results come the next time.
        if (app.computers.value.any { it.busy }) runCatching { app.startForegroundService(Intent(app, ComputerService::class.java)) }
        app.engine.unbind()
        app.words.rest()
        app.computers.value.forEach { it.quiet() }
    }

    fun model(all: List<Installed>): Installed? = all.firstOrNull { it.file == form.model && it.kind == Kind.MODEL } ?: all.firstOrNull { it.kind == Kind.MODEL && ready(it) }
    fun family(model: Installed?): Family? = place.catalogue.family(model?.family)

    /** One of ours, and not one that somebody found, which has a name of its own. */
    fun ours(model: Installed, family: Family): Boolean = family.variants.any { place.stock.of(it.file)?.file == model.file }
    fun name(model: Installed?, family: Family): String =
        if (model == null || ours(model, family)) family.title.substringBefore(",").substringBefore(" Turbo") else model.title.let { if (it.length <= 26) it else it.take(25).substringBeforeLast(' ').trimEnd(' ', '·', '-', ',') + "…" }

    /** The result that the first screen shows: the one that was just made or opened, or else the last one. */
    val canvas: Made? get() = shown ?: app.gallery.items.value.firstOrNull()

    /** The same, while nothing that somebody gives for the next one lies over it. */
    val result: Made? get() = shown ?: canvas.takeIf { film == null && form.start == null && form.end == null && form.references.isEmpty() }

    /** This place has a model that changes videos, or can get one. */
    val films: Boolean get() = place.catalogue.families.any { it.changes }

    /** The video that is being changed, while that is what the first screen is about. */
    val film: Clip? get() = form.film?.takeIf { films && if (wanted == null) family(model(place.models.value))?.changes == true else wanted == Mode.EDIT }

    private fun best(mode: Mode, fits: (Family) -> Boolean = { true }): Installed? {
        val all = place.models.value.filter { model -> model.kind == Kind.MODEL && ready(model) && family(model)?.let { it.mode == mode && fits(it) } == true }
        return all.firstOrNull { it.file == model(place.models.value)?.file } ?: all.firstOrNull { it.file == form.models[mode] } ?: all.firstOrNull()
    }

    /** The form for changing things, or the one for making them. The one in use is put aside as it is. */
    private fun side(edits: Boolean): Form =
        if (edits == form.edits) form
        else (form.other ?: Form(shape = form.shape)).copy(edits = edits, improve = form.improve, models = form.models, other = form.copy(other = null, seen = shown?.id))

    fun choose(mode: Mode) {
        if (mode == Mode.LARGER) { result?.let(::larger) ?: given(); return }
        if (mode == Mode.EDIT) {
            val next = side(true)
            // Somebody who looks at something new and wants to change it means this one. Otherwise it goes on where it was.
            val new = shown?.takeIf { !form.edits && it.id != next.seen }
            val empty = next.film == null && next.references.isEmpty()
            if (new != null || empty) (new ?: result)?.takeIf { films || !it.video }?.let { return if (it.video) edit(it) else edit(app.gallery.file(it).path, Size(it.width, it.height)) }
            if (empty) form.start?.let { return edit(it, form.given ?: Pictures.size(it) ?: Size(1, 1)) }
            next.film?.takeIf { films }?.let { return edit(it) }
        }
        val next = best(mode) { !it.changes } ?: best(mode)
        wanted = mode.takeIf { next == null }
        if (next == null) return
        val base = side(mode == Mode.EDIT)
        // The screen shows what the form is about.
        if (base.edits != form.edits && (base.start != null || base.end != null || base.references.isNotEmpty())) shown = null
        change(base.on(next))
    }

    private fun Form.on(next: Installed?) = if (next == null || next.file == model) this else copy(model = next.file, steps = null, cfg = null)

    /** Uses this model from now on. */
    fun pick(next: Installed) {
        wanted = null
        change(side(family(next)?.mode == Mode.EDIT).on(next))
    }

    /** A picture to change. */
    private fun edit(path: String, size: Size) {
        val model = best(Mode.EDIT) { !it.changes }
        wanted = Mode.EDIT.takeIf { model == null }
        change(side(true).on(model).copy(prompt = "", film = null, references = emptyList(), given = null, first = null))
        give("reference", path, size)
    }

    private fun clip(made: Made): Clip {
        val rate = maxOf(1, made.fps)
        return Clip(app.gallery.file(made).path, Film(made.width, made.height, made.frames / rate.toDouble(), rate), sound = made.sound)
    }

    /** Changes a result, or a piece of it. */
    fun edit(made: Made) {
        open = null
        screen = Screen.CREATE
        change(side(true).copy(prompt = ""))
        edit(clip(made))
    }

    private fun edit(clip: Clip) {
        shown = null
        val model = best(Mode.EDIT) { it.changes }
        wanted = Mode.EDIT.takeIf { model == null }
        val now = side(true).let { if (it.film?.path == clip.path) it else it.copy(film = clip, references = emptyList(), given = null, follow = true, first = null) }
        change(now.on(model))
    }

    /** A photo or a video to change. Each has its own model. */
    fun edit(uri: Uri) = viewModelScope.launch {
        if (films && Sources.isVideo(app, uri)) return@launch try {
            edit(withContext(Dispatchers.IO) { Sources.clip(app, uri, name()) })
        } catch (e: CantPlan) {
            message = e.message
        } catch (_: Exception) {
            message = "This video could not be opened."
        }
        val model = best(Mode.EDIT) { !it.changes }
        wanted = Mode.EDIT.takeIf { model == null }
        val now = side(true).on(model)
        change(if (now.film != null) now.copy(film = null, references = emptyList(), given = null) else now)
        instead = form.references.firstOrNull()
        give("reference", uri)
    }

    /** Another piece of the same video. */
    fun cut(begin: Double, length: Double) { form.film?.let { change(form.copy(film = it.copy(begin = begin, length = length))) } }

    /** Somebody wants to make something from their photos larger, and has to choose it. */
    var picking by mutableStateOf(false)

    /** The language model that helps with the words in this place, if it is there. */
    val writer: Installed? get() = place.catalogue.writer?.let { place.stock.of(it.file) }

    /** All parts that the model needs are there. */
    fun ready(model: Installed): Boolean = place.catalogue.family(model.family)?.let { place.stock.missing(it, null).isEmpty() } ?: false

    fun wish(model: Installed, family: Family, trial: Boolean = false): Wish = with(form) {
        val pictures = ArrayList<Given>()
        if (family.can("start") && start != null) pictures += Given("start", start)
        if (family.can("end") && end != null) pictures += Given("end", end)
        if (family.can("reference")) references.forEach { pictures += Given("reference", it) }
        val clip = film?.takeIf { family.changes }
        val like = first?.takeIf { clip != null && !trial && File(it.path).isFile }
        if (clip != null) pictures += Given("source", clip.path)
        if (like != null) pictures += Given("first", like.path)
        Wish(
            family.id, model.file, prompt, negative, shape, quality, seconds.takeIf { it in family.seconds } ?: family.seconds.getOrNull(1) ?: 0,
            seed ?: Random.nextLong(0, Int.MAX_VALUE.toLong()), steps, cfg, strength,
            loras.filter { use -> place.models.value.any { it.file == use.file && it.family == family.id } }, pictures, improve, given.takeIf { follow && pictures.isNotEmpty() && !family.changes }, size.takeIf { typed(family) }, words ?: like?.words,
            film = clip?.film, begin = clip?.begin ?: 0.0, length = clip?.length ?: 0.0, trial = trial && clip != null,
        )
    }

    /** How a half-typed wish could go on, from the small language model on this phone. Null when there is no good guess. */
    suspend fun goOn(text: String): String? {
        if (!app.settings.guess || !app.words.ready || text.trim().length < 3 || text.length > 300) return null
        // While the phone draws, it needs all its memory for that.
        if (app.engine.state.value.now?.over == false) return null
        val model = model(place.models.value)
        val family = family(model)
        val changes = (wanted ?: family?.mode) == Mode.EDIT
        val guide = if (changes) (if (film != null || family?.video == true) "edit-video" else "edit-picture") else Writing.guide(family?.guide, model, form.start != null)
        val loras = form.loras.mapNotNull { use -> place.models.value.firstOrNull { it.file == use.file && it.family == family?.id }?.let { Writing.known(it) to use.weight } }
        val about = if (model == null || family == null) null else if (ours(model, family)) Writing.Known(family.title) else Writing.Known(model.title)
        return app.words.ask(Writing.goOn(guide, text, Writing.strong(loras), about), 14, sure = 0.06f)?.let { Writing.guess(it, text) }
    }

    /** What the model read for the picture on the screen, while the wish is still the same one. Nobody has to wait for another text then. */
    fun read(model: Installed?, family: Family): String? {
        val made = shown?.takeIf { it.words != null && it.family == family.id } ?: return null
        val (old, now) = (made.wish ?: return null) to wish(model ?: return null, family)
        fun Wish.about() = listOf(prompt, this.model, loras, improve, begin, pictures.filter { it.role != "first" })
        return made.words.takeIf { old.about() == now.about() }
    }

    /** How long it will take. A guess is called one, and without an NPU there is nothing to base it on. */
    fun expect(plan: Plan): String? = when {
        plan.seconds <= 0 -> null
        plan.from == "this phone" -> "about " + about(plan.seconds)
        !place.far && app.phone().npu == null -> null
        else -> "maybe " + about(plan.seconds)
    }

    /** The plan for the present form, for its size and time; the error says what is missing. */
    fun plan(model: Installed, family: Family, trial: Boolean = false): Result<Plan> = runCatching { place.plan(wish(model, family, trial)) }

    /** The button in the middle. It always does something: begins, or says what is missing and leads there. */
    fun press() {
        if (screen != Screen.CREATE) { screen = Screen.CREATE; return }
        if (watch(place).job?.over == false && !composing) { composing = true; return }
        val model = model(place.models.value)
        val family = family(model)
        val need = family?.recipe?.needs
        when {
            (place as? Computer)?.reach?.value == Computer.Reach.AWAY -> message = (place as Computer).trouble.value ?: "${place.name} doesn't answer."
            wanted != null || model == null -> shop(Shelf.READY)
            family == null -> message = "Graven has no settings for this model's family."
            need == "reference" && form.references.isEmpty() || need == "start" && form.start == null || need == "source" && form.film == null -> ask = Ask.Picture(need)
            form.prompt.isBlank() -> ask = Ask.Words
            else -> plan(model, family).onSuccess { make() }.onFailure { message = it.message ?: "This does not work." }
        }
    }

    /** With `trial`, only the first picture of a video is changed. */
    fun make(trial: Boolean = false) {
        val where = place
        val model = model(where.models.value) ?: run { message = "Choose a model first."; return }
        val family = family(model) ?: run { message = "Graven has no settings for this model's family."; return }
        if (form.prompt.isBlank()) { message = "Write what you want to see."; return }
        val wish = wish(model, family, trial)
        // A video can be on its way for minutes, and the user may close the app in the meantime.
        if (wish.film != null) app.startForegroundService(Intent(app, ComputerService::class.java))
        (if (wish.film != null) app.scope else viewModelScope).launch {
            try {
                val id = name()
                watch(where).orders[id] = where.clock(family, wish.copy(quality = where.outline.quality(family, wish.quality).id).pace)
                composing = false
                withContext(Dispatchers.IO) { where.make(id, wish, model, family) }
                // Keeps the line open when the app is closed.
                if (where.far) app.startForegroundService(Intent(app, ComputerService::class.java))
            } catch (_: CancellationException) {
                // The user stopped it.
            } catch (e: CantPlan) {
                message = e.message
            } catch (e: Exception) {
                message = e.message ?: "That did not work."
            }
        }
    }

    private fun name(): String = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(Date())

    fun stop() {
        val watch = watch(place)
        val id = watch.job?.id ?: return
        watch.stop()
        place.stop(id)
    }

    /** Puts a photo from the phone into the form. */
    fun give(role: String, uri: Uri) = viewModelScope.launch {
        try {
            val (path, size) = withContext(Dispatchers.IO) {
                var size = Size(1, 1)
                val picture = Pictures.open(app, uri) { size = it }
                val out = File(app.filesDir, "given/${name()}.png").apply { parentFile?.mkdirs() }
                out.outputStream().use { picture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                out.path to size
            }
            give(role, path, size)
        } catch (_: Exception) {
            message = "This picture could not be opened."
        }
    }

    /** The first picture decides the shape: the one that changes, or the one that begins to move. */
    fun give(role: String, path: String, size: Size) {
        shown = null
        change(given(role, path, size))
    }

    /** The picture whose place the next one takes. */
    var instead: String? = null

    private fun given(role: String, path: String, size: Size): Form =
        when (role) {
            "start" -> form.copy(start = path, given = size, follow = true)
            "end" -> form.copy(end = path, given = form.given.takeIf { form.start != null } ?: size, follow = form.follow || form.start == null)
            else -> {
                val spot = form.references.indexOf(instead)
                instead = null
                val all = if (spot >= 0) form.references.mapIndexed { i, old -> if (i == spot) path else old } else (form.references + path).takeLast(4)
                form.copy(references = all, given = form.given.takeIf { all.first() != path } ?: size, follow = form.follow || spot == 0 || form.references.isEmpty())
            }
        }

    fun leave(role: String, path: String) {
        // Without the first picture, the last one decides the shape.
        val left = when (role) { "start" -> form.copy(start = null, given = form.end?.let(Pictures::size) ?: form.given); "end" -> form.copy(end = null); "source" -> form.copy(film = null); "first" -> form.copy(first = null); else -> form.copy(references = form.references - path) }
        change(if (left.start == null && left.end == null && left.references.isEmpty()) left.copy(given = null, follow = true) else left)
    }

    /** Uses a result as one of the pictures for the next one. Of a video it is the last picture. */
    fun take(made: Made, role: String) = viewModelScope.launch {
        try {
            val path = withContext(Dispatchers.IO) { if (made.video) app.gallery.lastFrame(made).path else app.gallery.file(made).path }
            give(role, path, Size(made.width, made.height))
        } catch (e: java.io.IOException) {
            message = e.message
        }
    }

    /** Starts a new video or picture from something already made. */
    fun use(made: Made, role: String, video: Boolean) = viewModelScope.launch {
        val all = place.models.value
        fun fits(model: Installed) = place.catalogue.family(model.family)?.let { it.video == video && it.can(role) } == true && ready(model)
        val model = all.firstOrNull { it.file == form.model && it.kind == Kind.MODEL && fits(it) } ?: all.firstOrNull { it.kind == Kind.MODEL && fits(it) }
        if (model == null) {
            val one = place.catalogue.families.firstOrNull { it.video == video && it.can(role) && it.variants.isNotEmpty() }?.title
            message = (if (video) "Get a video model first" else "Get a model that can edit first") + if (one == null) "." else ", such as $one."
            shop(Shelf.READY)
            return@launch
        }
        val path = withContext(Dispatchers.IO) { if (made.video) app.gallery.lastFrame(made).path else app.gallery.file(made).path }
        val quality = place.catalogue.family(model.family)!!.qualities.let { q -> q.firstOrNull { it.id == form.quality } ?: q.first() }.id
        wanted = null
        open = null
        change(side(place.catalogue.family(model.family)!!.mode == Mode.EDIT).copy(model = model.file, prompt = if (made.video) made.wish?.prompt.orEmpty() else "", start = null, end = null, references = emptyList(), film = null, first = null, quality = quality))
        give(role, path, Size(made.width, made.height))
        screen = Screen.CREATE
    }

    /** Fills the form with the settings of a result. */
    fun again(made: Made) {
        val wish = made.wish ?: run { message = "There are no settings kept for this one."; return }
        (listOf(app.here) + app.computers.value).firstOrNull { it.name == (made.place ?: app.here.name) }?.let(::go)
        fun path(role: String) = wish.pictures.firstOrNull { it.role == role }?.path?.takeIf { File(it).isFile }
        val clip = wish.film?.let { film -> path("source")?.let { Clip(it, film, wish.begin, wish.length) } }
        val first = if (wish.trial) Tried(app.gallery.file(made).path, made.words) else path("first")?.let { Tried(it, wish.words) }
        val edits = place.catalogue.family(place.models.value.firstOrNull { it.file == wish.model }?.family)?.mode == Mode.EDIT
        change(
            Form(
                wish.model, wish.prompt, wish.negative, wish.shape, wish.quality, wish.seconds, made.seed.takeIf { it >= 0 }, wish.steps, wish.cfg, wish.strength, wish.loras,
                path("start"), path("end"), wish.pictures.filter { it.role == "reference" && File(it.path).isFile }.map { it.path }, given = wish.like, follow = wish.like != null, size = wish.size, film = clip, first = first.takeIf { clip != null },
                models = form.models, edits = edits, other = side(!edits).copy(other = null),
            ),
        )
        shown = made
        open = null
        wanted = null
        screen = Screen.CREATE
    }

    fun larger(made: Made) { source = Source(app.gallery.file(made), made.video, made.width, made.height, made.frames, maxOf(1, made.fps), made) }

    /** What somebody gave for the next one, while the first screen shows that. */
    private fun given() {
        val clip = film
        val path = clip?.path ?: form.start ?: form.references.firstOrNull() ?: form.end
        // Of a larger photo only a smaller copy is kept, and nobody wants to enlarge that.
        if (path == null || clip == null && (form.given?.let { maxOf(it.width, it.height) } ?: 0) > Pictures.LONGEST) picking = true else larger { Sources.again(app, File(path), clip, name()) }
    }

    /** A photo or video from the phone. */
    fun larger(uri: Uri) = larger { Sources.open(app, uri, name()) }

    private fun larger(open: () -> Source) = viewModelScope.launch {
        try {
            source = withContext(Dispatchers.IO) { open() }
        } catch (e: CantPlan) {
            message = e.message
        } catch (_: Exception) {
            message = "This one could not be opened."
        }
    }

    fun leaveLarger() {
        source?.takeIf { it.made == null }?.file?.delete()
        source = null
    }

    fun larger(from: Source, computer: Computer, tool: Family, size: Size) {
        source = null
        open = null
        screen = Screen.CREATE
        // A video can be on its way for minutes, and the user may close the app in the meantime.
        app.scope.launch {
            try {
                val id = name()
                watch(computer).orders[id] = computer.clock(tool, computer.outline.quality(tool, size).id)
                computer.larger(id, from, tool, size, title(from))
            } catch (_: CancellationException) {
                // The user stopped it.
            } catch (e: Exception) {
                message = e.message ?: "That did not work."
            } finally {
                if (from.made == null) from.file.delete()
            }
        }
        app.startForegroundService(Intent(app, ComputerService::class.java))
    }

    private fun title(from: Source) = "Larger: " + (from.made?.wish?.prompt?.trim()?.take(40)?.ifEmpty { null } ?: if (from.video) "a video" else "a picture")

    fun largerHere(from: Source) {
        source = null
        open = null
        screen = Screen.CREATE
        val tool = app.models.value.firstOrNull { it.kind == Kind.UPSCALER }
        if (tool == null) {
            app.catalogue.upscalers.firstOrNull()?.let(app.downloads::add)
            message = "The tool for larger pictures is being downloaded (70 MB). Try again when it is there."
            return
        }
        val id = name()
        app.engine.add(
            Job(
                id, title(from), false, File(app.gallery.folder, id).path, wish = from.made?.wish, model = tool.title, family = "",
                upscale = Upscale(app.library.path(tool).path, from.file.path, if (app.phone().npu != null) "HTP0" else null),
            ),
        )
    }

    fun save(made: Made, tell: Boolean = true) = viewModelScope.launch {
        try {
            withContext(Dispatchers.IO) { app.gallery.saveToPhotos(made) }
            if (tell) message = "Saved in your photos, album Graven."
        } catch (e: Exception) {
            message = e.message ?: "Saving did not work."
        }
    }

    fun delete(made: Made) = viewModelScope.launch {
        withContext(Dispatchers.IO) { app.gallery.delete(made) }
        if (shown?.id == made.id) shown = null
        if (open?.id == made.id) open = null
    }

    /** Copies a model file from the phone's storage into the library. */
    fun bring(uri: Uri) = viewModelScope.launch {
        message = "Copying the file."
        try {
            val item = withContext(Dispatchers.IO) {
                val name = app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "model.safetensors"
                if (!name.endsWith(".safetensors", true) && !name.endsWith(".gguf", true)) throw java.io.IOException("Graven takes safetensors and GGUF files.")
                val to = File(app.library.folder, "own/" + Library.clean(name)).apply { parentFile?.mkdirs() }
                val part = File(to.path + ".part")
                app.contentResolver.openInputStream(uri)!!.use { input -> part.outputStream().use { input.copyTo(it, 4 * 1024 * 1024) } }
                part.renameTo(to)
                app.downloads.describe(to).also(app.library::add)
            }
            app.refresh()
            message = item.note ?: "${item.title} is ready."
        } catch (e: Exception) {
            message = e.message ?: "The file could not be copied."
        }
    }

    fun remove(item: Installed) = viewModelScope.launch {
        try {
            withContext(Dispatchers.IO) { place.remove(item) }
            change(form.copy(loras = form.loras.filter { it.file != item.file }))
        } catch (e: Exception) {
            message = e.message ?: "It could not be deleted."
        }
    }

    private companion object { const val WORDS = 6000 }
}

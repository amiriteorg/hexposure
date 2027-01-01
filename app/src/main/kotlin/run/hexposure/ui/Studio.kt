package run.hexposure.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import run.hexposure.App
import run.hexposure.core.CantPlan
import run.hexposure.core.Catalogue
import run.hexposure.core.Family
import run.hexposure.core.Given
import run.hexposure.core.Installed
import run.hexposure.core.Kind
import run.hexposure.core.Library
import run.hexposure.core.LoraUse
import run.hexposure.core.Plan
import run.hexposure.core.Shape
import run.hexposure.core.Wish
import run.hexposure.data.Pictures
import run.hexposure.engine.Job
import run.hexposure.engine.JobPicture
import run.hexposure.engine.Made
import run.hexposure.engine.Native
import run.hexposure.engine.Stage
import run.hexposure.engine.Upscale
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

enum class Screen(val title: String) { CREATE("Create"), GALLERY("Gallery"), MODELS("Models"), SETTINGS("Settings") }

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
)

class Studio(application: Application) : AndroidViewModel(application) {
    val app = application as App
    var screen by mutableStateOf(Screen.CREATE)
    var form by mutableStateOf(app.settings.draft?.let { runCatching { Catalogue.json.decodeFromString(Form.serializer(), it) }.getOrNull() } ?: Form())
        private set
    var message by mutableStateOf<String?>(null)
    /** The result that the Create screen shows. */
    var shown by mutableStateOf<Made?>(null)
    /** Something that was finished while another tab was open. */
    var fresh by mutableStateOf<Made?>(null)
    val hunt = Hunt(app, viewModelScope) { message = it }
    /** A link that somebody shared with the app, for the Models screen. */
    var link by mutableStateOf<String?>(null)

    init {
        app.scope.launch {
            app.gallery.refresh()
            if (app.library.rescan(app.downloads::describe) > 0) app.refresh()
        }
        viewModelScope.launch {
            var last: String? = null
            app.engine.state.collect { state ->
                val now = state.now ?: return@collect
                if (!now.over || now.id == last) return@collect
                last = now.id
                finished(now.id, now.stage, now.family, now.expected, now.seconds - now.rested)
            }
        }
    }

    private fun finished(id: String, stage: Stage, family: String, expected: Double, seconds: Double) = viewModelScope.launch {
        if (stage != Stage.DONE) return@launch
        withContext(Dispatchers.IO) { app.gallery.refresh() }
        val made = app.gallery.items.value.firstOrNull { it.id == id } ?: return@launch
        shown = made
        if (screen != Screen.CREATE) fresh = made
        if (expected > 0) app.settings.times = app.settings.times.run { learn(family, expected, seconds, factor(family)) }
        if (app.settings.saveToPhotos) save(made, false)
    }

    fun change(next: Form) {
        // No model reads more than about a thousand words, and the engine takes only so much at once.
        form = next.copy(prompt = next.prompt.take(WORDS), negative = next.negative.take(WORDS))
        app.settings.draft = Catalogue.json.encodeToString(Form.serializer(), form)
    }

    /** When the app comes to the screen: what was going on without it is shown, and waiting downloads go on. */
    fun wake() {
        app.engine.bind()
        app.scope.launch { app.downloads.wake(); app.gallery.refresh() }
    }

    val models: List<Installed> get() = app.models.value.filter { it.kind == Kind.MODEL }
    fun model(all: List<Installed>): Installed? = all.firstOrNull { it.file == form.model && it.kind == Kind.MODEL } ?: all.firstOrNull { it.kind == Kind.MODEL && ready(it) }
    fun family(model: Installed?): Family? = app.catalogue.family(model?.family)

    /** All parts that the model needs are there. */
    fun ready(model: Installed): Boolean = app.catalogue.family(model.family)?.let { app.library.missing(it, null).isEmpty() } ?: false

    fun wish(model: Installed, family: Family): Wish = with(form) {
        val pictures = ArrayList<Given>()
        if (family.can("start") && start != null) pictures += Given("start", start)
        if (family.can("end") && end != null) pictures += Given("end", end)
        if (family.can("reference")) references.forEach { pictures += Given("reference", it) }
        Wish(
            family.id, model.file, prompt, negative, shape, quality, seconds.takeIf { it in family.seconds } ?: family.seconds.getOrNull(1) ?: 0,
            seed ?: Random.nextLong(0, Int.MAX_VALUE.toLong()), steps, cfg, strength,
            loras.filter { use -> app.models.value.any { it.file == use.file && it.family == family.id } }, pictures,
        )
    }

    /** How long it will take. A guess is called one, and without an NPU there is nothing to base it on. */
    fun expect(plan: Plan): String? = when {
        plan.seconds <= 0 -> null
        plan.from == "this phone" -> "about " + about(plan.seconds)
        app.phone().npu == null -> null
        else -> "maybe " + about(plan.seconds)
    }

    /** The plan for the present form, for its size and time; the error says what is missing. */
    fun plan(model: Installed, family: Family): Result<Plan> = runCatching { app.planner.plan(wish(model, family), app.phone(), app.settings.times.factor(family.id)) }

    fun make() {
        val model = model(app.models.value) ?: run { message = "Choose a model first."; return }
        val family = family(model) ?: run { message = "Hexposure has no settings for this model's family."; return }
        if (form.prompt.isBlank()) { message = "Write what you want to see."; return }
        viewModelScope.launch {
            try {
                val wish = wish(model, family)
                val job = withContext(Dispatchers.IO) { job(wish, app.planner.plan(wish, app.phone(), app.settings.times.factor(family.id)), model, family) }
                shown = null
                app.engine.add(job)
            } catch (e: CantPlan) {
                message = e.message
            } catch (e: Exception) {
                message = e.message ?: "That did not work."
            }
        }
    }

    private fun name(): String = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(Date())

    private fun job(wish: Wish, plan: Plan, model: Installed, family: Family): Job {
        val id = name()
        val pictures = wish.pictures.mapIndexed { i, given ->
            val role = when (given.role) { "start" -> Native.START; "end" -> Native.END; "mask" -> Native.MASK; else -> Native.REFERENCE }
            val from = File(given.path)
            if (!from.isFile) throw CantPlan("One of the pictures is gone. Choose it again.")
            if (role == Native.REFERENCE) JobPicture(role, from.path)
            else JobPicture(role, Pictures.fit(from, plan.width, plan.height, File(app.cacheDir, "jobs/$id-$i.png")).path)
        }
        return Job(
            id, wish.prompt.trim().lineSequence().first().take(60), family.video, File(app.gallery.folder, id).path, plan.open, plan.run, plan.width, plan.height, plan.fps,
            plan.steps, plan.secondSteps, pictures, null, wish, model.title, family.id, plan.seconds,
        )
    }

    /** Puts a photo from the phone into the form. */
    fun give(role: String, uri: Uri) = viewModelScope.launch {
        try {
            val path = withContext(Dispatchers.IO) {
                val picture = Pictures.open(app, uri)
                val out = File(app.filesDir, "given/${name()}.png").apply { parentFile?.mkdirs() }
                out.outputStream().use { picture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                Triple(out.path, picture.width, picture.height)
            }
            give(role, path.first, Shape.near(path.second, path.third))
        } catch (_: Exception) {
            message = "This picture could not be opened."
        }
    }

    fun give(role: String, path: String, shape: Shape?) = change(
        when (role) {
            "start" -> form.copy(start = path, shape = shape ?: form.shape)
            "end" -> form.copy(end = path)
            else -> form.copy(references = (form.references + path).takeLast(4), shape = if (form.references.isEmpty() && shape != null) shape else form.shape)
        },
    )

    /** Starts a new video or picture from something already made. */
    fun use(made: Made, role: String, video: Boolean) = viewModelScope.launch {
        val all = app.models.value
        fun fits(model: Installed) = app.catalogue.family(model.family)?.let { it.video == video && it.can(role) } == true && ready(model)
        val model = all.firstOrNull { it.file == form.model && it.kind == Kind.MODEL && fits(it) } ?: all.firstOrNull { it.kind == Kind.MODEL && fits(it) }
        if (model == null) {
            message = if (video) "Get a video model first, such as LTX-2.5." else "Get a model that can edit first, such as FLUX.2 Klein."
            screen = Screen.MODELS
            return@launch
        }
        val path = withContext(Dispatchers.IO) { if (made.video) app.gallery.lastFrame(made).path else app.gallery.file(made).path }
        val quality = app.catalogue.family(model.family)!!.qualities.let { q -> q.firstOrNull { it.id == form.quality } ?: q.first() }.id
        change(form.copy(model = model.file, prompt = if (made.video) made.wish?.prompt.orEmpty() else "", start = null, end = null, references = emptyList(), quality = quality))
        give(role, path, Shape.near(made.width, made.height))
        shown = null
        screen = Screen.CREATE
    }

    /** Fills the form with the settings of a result. */
    fun again(made: Made) {
        val wish = made.wish ?: run { message = "There are no settings kept for this one."; return }
        fun path(role: String) = wish.pictures.firstOrNull { it.role == role }?.path?.takeIf { File(it).isFile }
        change(
            Form(
                wish.model, wish.prompt, wish.negative, wish.shape, wish.quality, wish.seconds, made.seed.takeIf { it >= 0 }, wish.steps, wish.cfg, wish.strength, wish.loras,
                path("start"), path("end"), wish.pictures.filter { it.role == "reference" && File(it.path).isFile }.map { it.path },
            ),
        )
        shown = made
        screen = Screen.CREATE
    }

    fun larger(made: Made) {
        val tool = app.models.value.firstOrNull { it.kind == Kind.UPSCALER }
        if (tool == null) {
            app.catalogue.upscalers.firstOrNull()?.let(app.downloads::add)
            message = "The tool for larger pictures is being downloaded (70 MB). Try again when it is there."
            return
        }
        val id = name()
        app.engine.add(
            Job(
                id, "Larger: " + made.wish?.prompt.orEmpty().take(40), false, File(app.gallery.folder, id).path, wish = made.wish, model = tool.title, family = "",
                upscale = Upscale(app.library.path(tool).path, app.gallery.file(made).path, if (app.phone().npu != null) "HTP0" else null),
            ),
        )
        shown = null
        screen = Screen.CREATE
    }

    fun save(made: Made, tell: Boolean = true) = viewModelScope.launch {
        try {
            withContext(Dispatchers.IO) { app.gallery.saveToPhotos(made) }
            if (tell) message = "Saved in your photos, album Hexposure."
        } catch (e: Exception) {
            message = e.message ?: "Saving did not work."
        }
    }

    fun delete(made: Made) = viewModelScope.launch {
        withContext(Dispatchers.IO) { app.gallery.delete(made) }
        if (shown?.id == made.id) shown = null
    }

    /** Copies a model file from the phone's storage into the library. */
    fun bring(uri: Uri) = viewModelScope.launch {
        message = "Copying the file."
        try {
            val item = withContext(Dispatchers.IO) {
                val name = app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "model.safetensors"
                if (!name.endsWith(".safetensors", true) && !name.endsWith(".gguf", true)) throw java.io.IOException("Hexposure takes safetensors and GGUF files.")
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
        if (app.engine.state.value.now?.over != false) app.engine.rest()
        withContext(Dispatchers.IO) { app.library.remove(item) }
        app.refresh()
        change(form.copy(loras = form.loras.filter { it.file != item.file }))
    }

    private companion object { const val WORDS = 6000 }
}

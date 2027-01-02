package run.hexposure

import android.app.ActivityManager
import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import run.hexposure.core.Catalogue
import run.hexposure.core.Civitai
import run.hexposure.core.Hub
import run.hexposure.core.HuggingFace
import run.hexposure.core.Installed
import run.hexposure.core.Kind
import run.hexposure.core.Library
import run.hexposure.core.Lore
import run.hexposure.core.Phone
import run.hexposure.core.Planner
import run.hexposure.core.Site
import run.hexposure.core.WebHttp
import run.hexposure.data.Chip
import run.hexposure.data.Downloads
import run.hexposure.data.Gallery
import run.hexposure.data.Notes
import run.hexposure.data.Pictures
import run.hexposure.data.Settings
import run.hexposure.engine.EngineLink
import run.hexposure.engine.WordsLink
import run.hexposure.place.Computer
import run.hexposure.place.Known
import run.hexposure.place.PhonePlace
import java.io.File

/** Holds the few things that live as long as the app. The engine process makes its own App, but uses nothing of it. */
class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val catalogue by lazy {
        // The language model isn't published yet, which is when its file has a fixed version. Until then only somebody who brought it here sees it.
        Catalogue.builtIn().let { all -> all.copy(writer = all.writer?.takeIf { WordsLink.able && (it.file.rev != "main" || library.of(it.file) != null) }) }
    }
    val settings by lazy { Settings(this) }
    val http by lazy { WebHttp { settings.keys() } }
    val library by lazy { Library(File(getExternalFilesDir(null) ?: filesDir, "models").apply { mkdirs() }) }
    val planner by lazy { Planner(catalogue, library) }
    val gallery by lazy { Gallery(this) }
    val pictures by lazy { Pictures(this, http) }
    val engine by lazy { EngineLink(this) }
    /** The small language model on this phone. It also helps with wishes that a computer draws. */
    val words by lazy { WordsLink(this, scope) { catalogue.writer?.let { library.of(it.file) }?.let { File(library.folder, it.file) }?.takeIf { it.isFile } } }
    val downloads by lazy { Downloads(this, scope, library, catalogue, http) { refresh(); learn() } }

    private val _models by lazy { MutableStateFlow(library.all()) }
    val models: StateFlow<List<Installed>> get() = _models
    fun refresh() { _models.value = library.all() }

    private val learning = Mutex()

    /** Reads once what the page of each LoRA says, for the small language model. Without that there is nothing to read it for. */
    fun learn() = scope.launch(Dispatchers.IO) {
        if (!words.ready || !learning.tryLock()) return@launch
        try {
            for (item in library.all()) if ((item.kind == Kind.LORA || item.kind == Kind.MODEL) && (item.lore?.way ?: 0) < Lore.WAY) {
                // A site that doesn't answer is asked again when the app opens the next time.
                val lore = try { Lore.ask(http, item) } catch (_: java.io.IOException) { null } ?: continue
                library.tell(item.file, lore)
            }
            refresh()
        } finally {
            learning.unlock()
        }
    }

    fun hub(site: Site, catalogue: Catalogue): Hub = if (site == Site.HUGGING_FACE) HuggingFace(http, catalogue) else Civitai(http, catalogue, site)

    val here by lazy { PhonePlace(this) }
    private val _computers by lazy { MutableStateFlow(settings.computers.map(::computer)) }
    val computers: StateFlow<List<Computer>> get() = _computers

    private fun computer(known: Known): Computer {
        val folder = File(filesDir, "computers/" + known.address.filter { it.isLetterOrDigit() || it == '-' || it == '.' })
        return Computer(known, scope, folder, gallery.folder, settings.device, settings::keys, { settings.times }, learned = { now -> settings.computers = settings.computers.map { if (it.address == now.address) now else it } }).also { one ->
            scope.launch {
                one.ended.collect { end ->
                    gallery.refresh()
                    if (!one.watched) Notes.finished(this@App, end.made != null, end.made?.video == true, if (end.made != null) end.title else end.error, end.made?.let { gallery.small(it).path })
                }
            }
        }
    }

    fun add(known: Known): Computer {
        settings.computers = settings.computers.filter { it.address != known.address } + known
        _computers.value.firstOrNull { it.key == known.address }?.hangUp()
        return computer(known).also { new -> _computers.value = _computers.value.filter { it.key != new.key } + new }
    }

    fun forget(computer: Computer) {
        computer.hangUp()
        settings.computers = settings.computers.filter { it.address != computer.key }
        _computers.value -= computer
    }

    fun phone(): Phone {
        val memory = ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val npu = when (settings.npu) { false -> null; true -> Chip.npu ?: 73; null -> Chip.npu }
        return Phone(memory.totalMem, memory.availMem, npu)
    }
}

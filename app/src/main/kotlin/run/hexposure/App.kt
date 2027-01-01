package run.hexposure

import android.app.ActivityManager
import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import run.hexposure.core.Catalogue
import run.hexposure.core.Civitai
import run.hexposure.core.Hub
import run.hexposure.core.HuggingFace
import run.hexposure.core.Installed
import run.hexposure.core.Library
import run.hexposure.core.Phone
import run.hexposure.core.Planner
import run.hexposure.core.Site
import run.hexposure.core.WebHttp
import run.hexposure.data.Chip
import run.hexposure.data.Downloads
import run.hexposure.data.Gallery
import run.hexposure.data.Pictures
import run.hexposure.data.Settings
import run.hexposure.engine.EngineLink
import java.io.File

/** Holds the few things that live as long as the app. The engine process makes its own App, but uses nothing of it. */
class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val catalogue by lazy { Catalogue.builtIn() }
    val settings by lazy { Settings(this) }
    val http by lazy { WebHttp { settings.keys() } }
    val library by lazy { Library(File(getExternalFilesDir(null) ?: filesDir, "models").apply { mkdirs() }) }
    val planner by lazy { Planner(catalogue, library) }
    val gallery by lazy { Gallery(this) }
    val pictures by lazy { Pictures(this, http) }
    val engine by lazy { EngineLink(this) }
    val downloads by lazy { Downloads(this, scope, library, catalogue, http) { refresh() } }

    private val _models by lazy { MutableStateFlow(library.all()) }
    val models: StateFlow<List<Installed>> get() = _models
    fun refresh() { _models.value = library.all() }

    fun hub(site: Site): Hub = if (site == Site.HUGGING_FACE) HuggingFace(http, catalogue) else Civitai(http, catalogue, site)

    fun phone(): Phone {
        val memory = ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val npu = when (settings.npu) { false -> null; true -> Chip.npu ?: 73; null -> Chip.npu }
        return Phone(memory.totalMem, memory.availMem, npu)
    }
}

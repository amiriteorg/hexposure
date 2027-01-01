package run.hexposure.data

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import run.hexposure.core.Catalogue
import run.hexposure.core.Detect
import run.hexposure.core.Downloader
import run.hexposure.core.Family
import run.hexposure.core.Find
import run.hexposure.core.FindFile
import run.hexposure.core.Fit
import run.hexposure.core.Header
import run.hexposure.core.Http
import run.hexposure.core.Installed
import run.hexposure.core.Kind
import run.hexposure.core.Library
import run.hexposure.core.Part
import run.hexposure.core.RemoteFile
import run.hexposure.core.Site
import run.hexposure.core.Upscaler
import run.hexposure.core.Variant
import java.io.BufferedInputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@Serializable
enum class Progress { WAITING, FETCHING, CHECKING, PAUSED, FAILED }

@Serializable
data class Download(
    val url: String,
    val size: Long,
    val sha256: String?,
    val site: Site,
    /** What goes into the library when the file is there. Its contents decide the rest. */
    val item: Installed,
    val progress: Progress = Progress.WAITING,
    val bytes: Long = 0,
    val speed: Long = 0,
    val error: String? = null,
    /** The user wanted it while the phone was on mobile data. */
    val anyNetwork: Boolean = false,
) {
    val waits: Boolean get() = progress == Progress.WAITING || progress == Progress.FETCHING || progress == Progress.CHECKING
}

@Serializable
private data class Queue(val items: List<Download> = emptyList())

/**
 * The list of downloads, kept on the phone, so that it goes on after a restart. One file at a time, over several connections.
 * `metered` says whether the phone is on mobile data. Models have many gigabytes, so that needs a tap by the user.
 */
class Downloads(
    private val context: Context, private val scope: CoroutineScope, private val library: Library, private val catalogue: Catalogue, private val http: Http,
    private val file: File = File(context.filesDir, "downloads.json"), private val metered: () -> Boolean = { onMobileData(context) },
    private val begin: () -> Unit = { context.startForegroundService(Intent(context, DownloadService::class.java)) }, private val changed: () -> Unit,
) {
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<Download>> = _items
    /** Guards `job`, and the moment in which it finds nothing more to do. */
    private val gate = Any()
    private var job: Job? = null
    /** One for each file, so that nobody deletes what somebody else has just begun again. */
    private val locks = ConcurrentHashMap<String, Mutex>()
    private fun lock(name: String) = locks.getOrPut(name) { Mutex() }

    private fun load(): List<Download> = runCatching {
        Catalogue.json.decodeFromString(Queue.serializer(), file.readText()).items.map { if (it.waits) it.copy(progress = Progress.WAITING, speed = 0) else it }
    }.getOrDefault(emptyList())

    @Synchronized
    private fun save() {
        val next = File(file.path + ".new")
        next.writeText(Catalogue.json.encodeToString(Queue.serializer(), Queue(_items.value)))
        next.renameTo(file)
    }

    /** When the app comes to the screen: what was waiting when it ended goes on by itself, but not on mobile data. */
    fun wake() {
        if (_items.value.none { it.waits } || working) return
        if (metered()) hold() else start()
    }

    val working: Boolean get() = synchronized(gate) { job?.isActive == true }

    private fun hold() {
        _items.update { all -> all.map { if (it.waits && !it.anyNetwork) it.copy(progress = Progress.PAUSED, speed = 0, error = MOBILE) else it } }
        save()
        if (_items.value.any { it.waits }) start()
    }

    /** A catalogue model with everything it needs. Files that are already there are left out. */
    fun add(family: Family, variant: Variant) {
        for (remote in library.missing(family, variant)) {
            val part = family.parts.firstOrNull { it.file == remote }
            add(remote, if (part != null) Library.item(family, part) else Library.item(family, variant))
        }
        start()
    }

    /** An extra of a catalogue model. */
    fun add(family: Family, part: Part) {
        add(part.file, Library.item(family, part))
        start()
    }

    fun add(upscaler: Upscaler) {
        add(upscaler.file, Installed(Library.place(upscaler.file), upscaler.title, Kind.UPSCALER, "upscaler", page = upscaler.licence.url))
        start()
    }

    private fun add(remote: RemoteFile, item: Installed) = put(Download(remote.url, remote.size, remote.sha256, Site.HUGGING_FACE, item.copy(size = remote.size, sha256 = remote.sha256)))

    /** Something from a hub. */
    fun add(find: Find, file: FindFile) {
        val several = find.files.size > 1 && file.version != null
        put(
            Download(
                file.url, file.size, file.sha256, find.site, Installed(
                    Library.place(find, file), find.title + if (several) " · ${file.version}" else "", find.kind,
                    if (find.kind == Kind.LORA) "lora" else "model", file.family ?: find.family, file.size, file.sha256,
                    base = file.base ?: find.base, page = find.page, picture = find.picture, triggers = file.triggers.ifEmpty { find.triggers }, adult = find.adult,
                ),
            ),
        )
        start()
    }

    private fun put(download: Download) {
        val new = download.copy(anyNetwork = metered())
        _items.update { all -> if (all.any { it.item.file == new.item.file && it.waits }) all else all.filter { it.item.file != new.item.file } + new }
        save()
    }

    fun start() {
        if (_items.value.any { it.waits }) begin()
    }

    fun resume(name: String? = null) {
        val any = metered()
        _items.update { all -> all.map { if (!it.waits && (name == null || it.item.file == name)) it.copy(progress = Progress.WAITING, error = null, anyNetwork = any) else it } }
        save()
        start()
    }

    fun pause(name: String? = null) {
        val running = _items.value.any { it.waits && it.progress != Progress.WAITING && (name == null || it.item.file == name) }
        _items.update { all -> all.map { if (it.waits && (name == null || it.item.file == name)) it.copy(progress = Progress.PAUSED, speed = 0) else it } }
        save()
        if (running) { synchronized(gate) { job?.cancel() }; start() }
    }

    fun drop(name: String) {
        pause(name)
        _items.update { all -> all.filter { it.item.file != name } }
        save()
        // Waits until the download has really stopped. If the user has chosen the file again meanwhile, its bytes are still good.
        scope.launch {
            lock(name).withLock {
                if (_items.value.none { it.item.file == name }) listOf(".part", ".marks", ".marks.new").forEach { File(library.folder, name + it).delete() }
            }
        }
    }

    /** Called by the service. Ends when nothing is waiting. */
    fun work(finished: () -> Unit) {
        synchronized(gate) {
            val before = job
            if (before?.isActive == true) return
            job = scope.launch {
                before?.join()
                while (true) {
                    // Somebody may add a file just now. Either it is seen here, or `job` is empty and the next start begins again.
                    val next = synchronized(gate) { _items.value.firstOrNull { it.waits }.also { if (it == null) job = null } } ?: break
                    lock(next.item.file).withLock { one(next) }
                }
                finished()
            }
        }
    }

    private suspend fun one(download: Download) {
        val name = download.item.file
        fun set(change: (Download) -> Download) = _items.update { all -> all.map { if (it.item.file == name && it.waits) change(it) else it } }
        set { it.copy(progress = Progress.FETCHING) }
        val to = File(library.folder, name)
        var mark = System.nanoTime()
        var from = -1L
        var speed = 0.0
        try {
            Downloader(http).fetch(download.url, to, download.size, download.sha256, download.site) { stage, at, total ->
                val now = System.nanoTime()
                synchronized(this) {
                    if (from < 0) from = at
                    if (now - mark > 500_000_000L || at == total) {
                        val present = (at - from) / ((now - mark) / 1e9).coerceAtLeast(0.001)
                        speed = if (speed == 0.0) present else speed * 0.7 + present * 0.3
                        mark = now
                        from = at
                        if (stage == Downloader.Stage.FETCHING && !download.anyNetwork && metered()) throw MobileData()
                        set { it.copy(progress = if (stage == Downloader.Stage.FETCHING) Progress.FETCHING else Progress.CHECKING, bytes = at, size = if (total > 0) total else it.size, speed = speed.toLong()) }
                    }
                }
            }
            library.add(read(to, download.item))
            _items.update { all -> all.filter { it.item.file != name } }
            changed()
        } catch (e: CancellationException) {
            throw e
        } catch (e: MobileData) {
            hold()
        } catch (e: Exception) {
            set { it.copy(progress = Progress.FAILED, error = e.message ?: "The download stopped.", speed = 0) }
        }
        save()
    }

    /** What the file really is counts for more than what the site says about it. */
    private fun read(file: File, item: Installed): Installed {
        val seen = look(file) ?: return item.copy(fit = Fit.NO, note = "This is not a model file.")
        val family = catalogue.byEngineName(seen.engine)?.id ?: item.family
        return when {
            item.kind == Kind.PART || item.kind == Kind.UPSCALER && seen.kind == Kind.OTHER -> item.copy(size = file.length(), formats = seen.formats)
            else -> item.copy(
                kind = if (seen.kind == Kind.OTHER) item.kind else seen.kind, role = seen.role.ifEmpty { item.role }, size = file.length(), family = family,
                fit = seen.fit, formats = seen.formats, note = seen.problem ?: if (family == null && seen.kind != Kind.UPSCALER) "Hexposure has no settings for this family." else null,
            )
        }
    }

    fun look(file: File) = try {
        file.inputStream().use { Detect.look(Header.read(BufferedInputStream(it, 1 shl 16)), file.name) }
    } catch (_: Exception) {
        null
    }

    /** For files that came another way than through the app. */
    fun describe(file: File): Installed {
        val name = file.relativeTo(library.folder).invariantSeparatorsPath
        Library.listed(catalogue, name, file.length())?.let { return read(file, it) }
        return read(file, Installed(name, file.nameWithoutExtension.replace('_', ' '), Kind.MODEL, "model", size = file.length()))
    }

    private class MobileData : RuntimeException()

    companion object {
        const val MOBILE = "Paused, because the phone is on mobile data. Tap Go on to use it anyway."

        fun onMobileData(context: Context): Boolean = context.getSystemService(ConnectivityManager::class.java).run { activeNetwork != null && isActiveNetworkMetered }
    }
}

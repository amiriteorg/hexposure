package run.hexposure.place

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import run.hexposure.core.CantPlan
import run.hexposure.core.Catalogue
import run.hexposure.core.Family
import run.hexposure.core.Find
import run.hexposure.core.FindFile
import run.hexposure.core.Fit
import run.hexposure.core.Installed
import run.hexposure.core.Keys
import run.hexposure.core.Kind
import run.hexposure.core.Library
import run.hexposure.core.Listed
import run.hexposure.core.Outline
import run.hexposure.core.Part
import run.hexposure.core.Plan
import run.hexposure.core.RemoteFile
import run.hexposure.core.Reply
import run.hexposure.core.Site
import run.hexposure.core.Times
import run.hexposure.core.Variant
import run.hexposure.core.Size
import run.hexposure.core.Wish
import run.hexposure.core.Writer
import run.hexposure.data.Download
import run.hexposure.data.Pictures
import run.hexposure.engine.EngineState
import run.hexposure.engine.JobState
import run.hexposure.engine.Made
import run.hexposure.engine.Source
import run.hexposure.engine.Stage
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.MessageDigest

/** A computer that the user added, as it described itself the last time. */
@Serializable
data class Known(val address: String, val name: String, val card: String = "", val vram: Long = 0, val ram: Long = 0)

@Serializable
private data class Hello(val name: String, val version: String = "", val card: String = "", val vram: Long = 0, val ram: Long = 0, val free: Long = 0, val plugged: Boolean = true, val note: String? = null)

/** What the computer says whenever something changes. */
@Serializable
private data class News(
    val now: JobState? = null, val waiting: List<JobState> = emptyList(), val preview: Int = 0, val ready: List<Made> = emptyList(), val library: Int = 0,
    val downloads: List<Download> = emptyList(), val free: Long = 0,
)

@Serializable
private data class OrderPicture(val role: String, val sha: String)

/** One job for a computer. It gets the wish, and chooses its workflow itself. */
@Serializable
private data class Order(
    val id: String, val from: String, val title: String, val video: Boolean, val width: Int, val height: Int, val frames: Int, val fps: Int, val family: String, val model: String,
    val expected: Double, val pictures: List<OrderPicture>, val wish: Wish?,
    /** What is left of it in the end, where the model has to draw a little more. */
    val cut: Size? = null,
)

@Serializable
private data class Fetch(val items: List<Download>, val keys: Map<String, String>)

/** How a job of this phone ended: with a result that the phone now has, or with an error. */
data class Ending(val made: Made?, val expected: Double = 0.0, val title: String = "", val error: String? = null)

/**
 * The app's side of a computer that runs Graven's station (the folder `station`). One connection stays open while it is needed, and brings every change.
 * The computer goes on with its work when the phone is away, and keeps the results until the phone has them.
 */
class Computer(
    val known: Known, private val scope: CoroutineScope, private val folder: File, private val results: File, private val device: String, private val keys: () -> Keys, private val times: () -> Times,
    private val door: Door = WebDoor(known.address), private val learned: (Known) -> Unit = {},
) : Place {
    enum class Reach { LOOKING, THERE, AWAY }

    override val key = known.address
    override val name = known.name
    private val json = Catalogue.json
    private val _models = MutableStateFlow(load("library.json", ListSerializer(Installed.serializer())) ?: emptyList())
    private val _downloads = MutableStateFlow(emptyList<Download>())
    private val _state = MutableStateFlow(EngineState())
    private val _preview = MutableStateFlow<Pair<String, Bitmap>?>(null)
    private val _reach = MutableStateFlow(Reach.LOOKING)
    private val _trouble = MutableStateFlow<String?>(null)
    private val _ended = MutableSharedFlow<Ending>(extraBufferCapacity = 16)
    override val models: StateFlow<List<Installed>> = _models
    override val downloads: StateFlow<List<Download>> = _downloads
    override val state: StateFlow<EngineState> = _state
    override val preview: StateFlow<Pair<String, Bitmap>?> = _preview
    val reach: StateFlow<Reach> = _reach
    /** Why it can't be reached. */
    val trouble: StateFlow<String?> = _trouble
    val ended: SharedFlow<Ending> = _ended

    override var catalogue: Catalogue = load("catalogue.json", Catalogue.serializer()) ?: Catalogue(1, emptyList())
        private set
    override val stock get() = Listed(_models.value)
    override val outline get() = Outline(catalogue, stock)
    override val gigabytes get() = known.vram / 1e9
    override val spare = 13_000_000_000L
    @Volatile override var free: Long = Long.MAX_VALUE / 2
        private set
    @Volatile var plugged = true
        private set
    /** What would make the computer better at this, in its own words. */
    @Volatile var note: String? = null
        private set
    @Volatile private var version = NEEDS
    /** The computer has an older Graven than this app needs. */
    val old: Boolean get() = version.split('.').zip(NEEDS.split('.')).firstOrNull { it.first != it.second }?.let { (it.first.toIntOrNull() ?: 0) < it.second.toInt() } ?: false

    private val gate = Any()
    private var listening: Job? = null
    /** Whether the user looks at the app. */
    @Volatile var watched = false
        private set
    private var news = News()
    private var shelf = -1
    private var seen = 0
    /** Jobs that this phone sent and whose end nobody has seen yet. */
    private val mine = HashSet(load("mine.json", IDS).orEmpty())
    /** Those of them that the computer has talked about. When it stops doing so, they are over. */
    private val met = HashSet(mine)
    private val coming = HashMap<String, Int>()
    /** What is on its way to the computer, which doesn't know of these jobs yet, and who carries it. */
    private val sending = LinkedHashMap<String, Pair<JobState, Job?>>()
    private val here = HashSet<String>()
    private var cleared: String? = null
    private val fetching = Mutex()

    private fun <T> load(name: String, kind: kotlinx.serialization.KSerializer<T>): T? = try { json.decodeFromString(kind, File(folder, name).readText()) } catch (_: Exception) { null }
    private fun keep(name: String, text: String) {
        folder.mkdirs()
        File(folder, "$name.new").apply { writeText(text) }.renameTo(File(folder, name))
    }

    /** Jobs come to this phone or are over. It knows its own ones again after Android ended the app. */
    private fun own(change: HashSet<String>.() -> Boolean): Boolean = synchronized(gate) { mine.change().also { if (it) keep("mine.json", json.encodeToString(IDS, mine)) } }

    // The open line

    fun listen() {
        watched = true
        synchronized(gate) { if (listening?.isActive != true) listening = scope.launch(Dispatchers.IO) { stay() } }
    }

    /** The app left the screen. While a job of this phone is going on, `ComputerService` keeps the line open. */
    fun quiet() {
        watched = false
        if (!busy) hangUp()
    }

    fun hangUp() = synchronized(gate) { listening?.cancel(); listening = null }

    /** Something that this phone asked for isn't here yet. */
    val busy: Boolean get() = synchronized(gate) { mine.isNotEmpty() }

    private suspend fun stay() {
        var tries = 0
        while (currentCoroutineContext().isActive) {
            try {
                hello()
                tries = 0
                follow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A short gap, such as from Wi-Fi to the mobile network, is not worth a word.
                if (++tries > 1 || _reach.value != Reach.THERE) away(e)
            }
            if (withTimeoutOrNull(minOf(20_000L, 1000L shl minOf(tries, 4))) { nudge.receive() } != null) tries = 0
        }
    }

    private val nudge = Channel<Unit>(Channel.CONFLATED)

    /** The phone is online again, so it is worth trying at once. */
    fun hurry() { if (_reach.value != Reach.THERE) nudge.trySend(Unit) }

    private fun away(e: Exception) {
        _trouble.value = why(e)
        _reach.value = Reach.AWAY
    }

    private fun why(e: Exception): String = when (e) {
        is UnknownHostException -> "$name can't be found. Check that this phone is online, with Tailscale turned on."
        is SocketTimeoutException, is java.net.ConnectException -> "$name doesn't answer. Is it switched on and awake?"
        is Refused -> e.message.orEmpty()
        is kotlinx.serialization.SerializationException -> "$name says something that this app doesn't understand. Get the newest Graven for your phone."
        else -> "The connection to $name broke off."
    }

    private class Refused(message: String) : IOException(message)

    private fun ask(method: String, path: String, wait: Int = 30_000, parcel: Parcel? = null): Reply {
        val reply = door.ask(method, path, wait, parcel)
        if (reply.code in 200..299) return reply
        val said = reply.use { it.text(64 * 1024) }
        val why = try { ((json.parseToJsonElement(said) as? JsonObject)?.get("error") as? JsonPrimitive)?.contentOrNull } catch (_: Exception) { null }
        throw Refused(why ?: if (reply.code in 502..504) "Graven isn't running on $name." else "$name answered with error ${reply.code}.")
    }

    private fun post(path: String, body: String = "{}") = ask("POST", path, parcel = Parcel("application/json", body.toByteArray())).close()

    private fun hello() {
        val hello = json.decodeFromString(Hello.serializer(), ask("GET", "/v1/hello").use { it.text() })
        free = hello.free
        plugged = hello.plugged
        version = hello.version
        note = hello.note
        val next = known.copy(card = hello.card, vram = hello.vram, ram = hello.ram)
        if (next != known) learned(next)
        val list = ask("GET", "/v1/catalogue").use { it.text() }
        val read = Catalogue.read(list)
        if (read != catalogue) { catalogue = read; keep("catalogue.json", list) }
    }

    private suspend fun follow() = coroutineScope {
        ask("GET", "/v1/follow?from=$device", wait = 25_000).use { reply ->
            // A read can't be cancelled, but it ends when its connection does.
            val end = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { reply.abort() } }
            try {
                val lines = reply.body.bufferedReader()
                while (true) {
                    val line = lines.readLine() ?: break
                    if (line.isNotBlank()) take(json.decodeFromString(News.serializer(), line))
                    _reach.value = Reach.THERE
                    _trouble.value = null
                }
            } finally {
                end.cancel()
            }
        }
    }

    private suspend fun take(next: News) {
        news = next
        free = next.free
        _downloads.value = next.downloads
        if (next.library != shelf) {
            val text = ask("GET", "/v1/library").use { it.text() }
            _models.value = json.decodeFromString(ListSerializer(Installed.serializer()), text)
            keep("library.json", text)
            shelf = next.library
        }
        val now = next.now
        if (next.preview != seen && watched && now?.over == false) {
            seen = next.preview
            scope.launch(Dispatchers.IO) { look(now.id) }
        }
        for (made in next.ready) if (synchronized(gate) { made.id !in here && coming.putIfAbsent(made.id, 0) == null }) scope.launch(Dispatchers.IO) { bring(made) }
        val failed = synchronized(gate) {
            val talked = (next.waiting.map { it.id } + next.ready.map { it.id } + listOfNotNull(now?.takeIf { !it.over || it.stage == Stage.DONE }?.id)).toSet()
            met += mine intersect talked
            val end = now != null && now.over && now.stage != Stage.DONE && own { remove(now.id) }
            own { removeAll { it in met && it !in talked && it !in coming } }
            end
        }
        if (failed && now?.stage == Stage.FAILED) _ended.emit(Ending(null, title = now.title, error = now.error))
        show()
    }

    private fun look(id: String) = try {
        ask("GET", "/v1/preview").use { reply -> BitmapFactory.decodeStream(reply.body)?.let { _preview.value = id to it } }
    } catch (_: IOException) {
        // The next one comes soon.
    }

    private fun show() = synchronized(gate) {
        val now = news.now?.let {
            when {
                it.id == cleared -> null
                it.stage != Stage.DONE -> it.takeIf { _ -> !it.over || it.id in told }
                it.id in here -> it
                it.id in mine || it.id in coming -> it.copy(stage = Stage.FETCHING, step = coming[it.id] ?: 0, steps = 100, stepSeconds = 0.0)
                else -> null
            }
        }
        // The screens show one thing at a time: what the computer draws, or else what is still on its way there. Behind it, that one waits too.
        val known = news.waiting.map { it.id } + listOfNotNull(news.now?.id)
        val leaving = sending.values.map { it.first }.filter { it.id !in known }
        _state.value = EngineState(now?.takeIf { !it.over } ?: leaving.firstOrNull() ?: now, news.waiting + if (now?.over == false) leaving else leaving.drop(1))
    }

    /** Jobs that began while the app was open. How older ones ended is no news. */
    private val told = HashSet<String>()

    /** Fetches a result and its small picture, and tells the computer when both are safe. */
    private suspend fun bring(made: Made) = fetching.withLock {
        // The names come from another machine, so only the plain ones that the app itself gave are used.
        if (!Regex("[A-Za-z0-9-]{1,60}").matches(made.id) || made.file !in setOf("${made.id}.mp4", "${made.id}.png")) return@withLock
        try {
            val note = File(results, "${made.id}.json")
            if (!note.isFile) {
                results.mkdirs()
                copy("/v1/made/${made.id}/small", File(results, "${made.id}.jpg")) {}
                copy("/v1/made/${made.id}/file", File(results, made.file)) { bytes ->
                    val part = if (made.bytes > 0) (bytes * 100 / made.bytes).toInt().coerceAtMost(99) else 0
                    if (coming[made.id] != part) { synchronized(gate) { coming[made.id] = part }; show() }
                }
                note.writeText(json.encodeToString(Made.serializer(), made.copy(place = name)))
            }
            val expected = news.now?.takeIf { it.id == made.id }?.expected ?: 0.0
            synchronized(gate) { here += made.id; coming -= made.id; own { remove(made.id) } }
            show()
            _ended.emit(Ending(made, expected, made.wish?.prompt.orEmpty().take(60)))
            post("/v1/made/${made.id}/got")
        } catch (e: IOException) {
            // It stays on the computer. The next news, or the next connection, tries again.
            delay(2000)
            synchronized(gate) { coming -= made.id }
        }
    }

    private fun copy(path: String, to: File, tell: (Long) -> Unit) {
        val part = File(to.path + ".part")
        ask("GET", path).use { reply ->
            part.outputStream().use { out ->
                val buffer = ByteArray(256 * 1024)
                var all = 0L
                while (true) {
                    val n = reply.body.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    all += n
                    tell(all)
                }
                val size = reply.header("content-length")?.toLongOrNull() ?: -1
                if (size >= 0 && all != size) throw IOException("The file ended too early.")
            }
        }
        if (!part.renameTo(to)) throw IOException("The file could not be kept.")
    }

    // What the user wants

    override fun plan(wish: Wish): Plan {
        if (_reach.value == Reach.AWAY) throw CantPlan(_trouble.value ?: "$name doesn't answer.")
        return outline.order(wish, catalogue.family(wish.family)?.let { times().factor(clock(it, wish.pace)) })
    }

    override suspend fun make(id: String, wish: Wish, model: Installed, family: Family) = withContext(Dispatchers.IO) {
        if (wish.pictures.none { it.role == "source" }) begin(id) { order(id, wish, model, family) }
        else send(id, title(wish), !wish.trial) { tell -> begin(id) { order(id, wish, model, family, tell) } }
    }

    /** A video can be on its way for minutes. The screens show how far it is, and it can be stopped. */
    private suspend fun send(id: String, title: String, video: Boolean, work: suspend ((Int) -> Unit) -> Unit) {
        val carrier = currentCoroutineContext()[Job]
        fun tell(part: Int) { synchronized(gate) { sending[id] = JobState(id, title, video, Stage.SENDING, part, 100) to carrier }; show() }
        try {
            tell(0)
            work(::tell)
        } finally {
            synchronized(gate) { sending -= id }
            show()
        }
    }

    override suspend fun write(wish: Wish, model: Installed, family: Family, seen: ((String) -> Unit)?): String? = withContext(Dispatchers.IO) {
        val order = json.encodeToString(Order.serializer(), order("words", wish, model, family))
        // The first time, the language model has to be read from the disk.
        val said = ask("POST", "/v1/words", 180_000, Parcel("application/json", order.toByteArray())).use { it.text(256 * 1024) }
        ((json.parseToJsonElement(said) as? JsonObject)?.get("words") as? JsonPrimitive)?.contentOrNull
    }

    private suspend fun order(id: String, wish: Wish, model: Installed, family: Family, tell: (Int) -> Unit = {}): Order {
        val plan = plan(wish)
        val pictures = wish.pictures.map { given ->
            val from = File(given.path)
            if (given.role == "source") {
                if (!from.isFile) throw CantPlan("The video is gone. Choose it again.")
                return@map OrderPicture(given.role, give(from, true, tell))
            }
            if (!from.isFile) throw CantPlan("One of the pictures is gone. Choose it again.")
            val ready = if (given.role == "reference") from else Pictures.fit(from, plan.size, Size(plan.width, plan.height), File(folder, "send.png"))
            OrderPicture(given.role, give(ready, false))
        }
        return Order(id, device, title(wish), family.video && !wish.trial, plan.width, plan.height, plan.frames, plan.fps, family.id, model.title, plan.seconds, pictures, wish, plan.size.takeIf { it != Size(plan.width, plan.height) })
    }

    /** Draws something finished again. What the computer made itself is often still there, so nothing has to go back. */
    suspend fun larger(id: String, source: Source, tool: Family, size: Size, title: String) = withContext(Dispatchers.IO) {
        if (_reach.value == Reach.AWAY) throw CantPlan(_trouble.value ?: "$name doesn't answer.")
        val seconds = outline.larger(tool, size, source.frames, times().factor(clock(tool, outline.quality(tool, size).id)))
        send(id, title, source.video) { tell ->
            begin(id) {
                val picture = OrderPicture("source", give(source.file, source.video, tell))
                Order(id, device, title, source.video, size.width, size.height, source.frames, source.fps.coerceIn(1, 240), tool.id, tool.title, seconds, listOf(picture), source.made?.wish)
            }
        }
    }

    private suspend fun begin(id: String, order: suspend () -> Order) {
        synchronized(gate) { own { add(id) }; told += id }
        try {
            post("/v1/jobs", json.encodeToString(Order.serializer(), order()))
        } catch (e: Exception) {
            own { remove(id) }
            throw if (e is IOException) IOException(why(e)) else e
        }
    }

    /** Brings a picture or video to the computer, if it doesn't have it. Its checksum is its name there. */
    private suspend fun give(file: File, video: Boolean, tell: (Int) -> Unit = {}): String {
        val work = currentCoroutineContext()
        fun read(each: (ByteArray, Int) -> Unit) = file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                work.ensureActive()
                each(buffer, n)
            }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        read { bytes, n -> digest.update(bytes, 0, n) }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        val path = (if (video) "/v1/videos/" else "/v1/pictures/") + sha
        if (ask("GET", path).use { "true" in it.text() }) return sha
        var all = 0L
        var last = 0
        val size = file.length()
        ask("PUT", path, 180_000, Parcel("application/octet-stream", size) { out ->
            read { bytes, n ->
                out.write(bytes, 0, n)
                all += n
                val part = (all * 100 / size).toInt().coerceAtMost(99)
                if (part > last) { last = part; tell(part) }
            }
        }).close()
        return sha
    }

    private fun tell(path: String, body: String = "{}") {
        scope.launch(Dispatchers.IO) { try { post(path, body) } catch (e: IOException) { _troubles.emit(e.message ?: "$name doesn't answer.") } }
    }

    private val _troubles = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** Something that the computer didn't do. */
    val troubles: SharedFlow<String> = _troubles

    override fun stop(id: String) {
        val way = synchronized(gate) { sending[id] }
        if (way != null) way.second?.cancel() else tell("/v1/jobs/$id/stop")
    }
    override fun clear() { cleared = _state.value.now?.takeIf { it.over }?.id ?: cleared; show() }
    override fun rest() = tell("/v1/rest")

    override fun get(family: Family, variant: Variant) = fetch(
        stock.missing(family, variant).map { remote ->
            val part = family.parts.firstOrNull { it.file == remote }
            one(remote, if (part != null) Library.item(family, part) else Library.item(family, variant))
        },
    )

    override fun get(family: Family, part: Part) = fetch(listOf(one(part.file, Library.item(family, part))))

    override fun get(writer: Writer) = fetch(listOf(one(writer.file, Library.item(writer))))

    private fun one(remote: RemoteFile, item: Installed) = Download(remote.url, remote.size, remote.sha256, Site.HUGGING_FACE, item.copy(size = remote.size, sha256 = remote.sha256))

    override fun get(find: Find, file: FindFile, role: String?) {
        val item = Library.item(find, file)
        fetch(listOf(Download(file.url, file.size, file.sha256, find.site, item.copy(role = role?.takeIf { find.kind != Kind.LORA && it.isNotEmpty() } ?: item.role, fit = Fit.FAST))))
    }

    private fun fetch(items: List<Download>) = tell("/v1/downloads", json.encodeToString(Fetch.serializer(), Fetch(items, keysFor(items))))

    /** Each key only when the computer needs it. It uses them for this and writes them nowhere. */
    private fun keysFor(items: List<Download>): Map<String, String> = keys().let { all ->
        buildMap {
            if (items.any { it.site == Site.HUGGING_FACE }) all.huggingFace?.let { put("huggingface", it) }
            if (items.any { it.site != Site.HUGGING_FACE }) all.civitai?.let { put("civitai", it) }
        }
    }

    private fun named(name: String?) = if (name == null) "{}" else JsonObject(mapOf("file" to JsonPrimitive(name))).toString()
    override fun pause(name: String?) = tell("/v1/downloads/pause", named(name))
    override fun drop(name: String) = tell("/v1/downloads/drop", named(name))
    override fun resume(name: String?) {
        val some = _downloads.value.filter { name == null || it.item.file == name }
        tell("/v1/downloads/resume", JsonObject(mapOf("file" to JsonPrimitive(name), "keys" to JsonObject(keysFor(some).mapValues { JsonPrimitive(it.value) }))).toString())
    }

    override suspend fun remove(item: Installed) = withContext(Dispatchers.IO) { ask("DELETE", "/v1/library?file=" + URLEncoder.encode(item.file, "UTF-8"), 60_000).close() }

    /** Larger sizes work in another way than small ones on a computer, so each has its own time. */
    override fun clock(family: Family, quality: String) = "$key ${family.id} $quality"

    fun update() = tell("/v1/update")

    fun report(): String = try { ask("GET", "/v1/log").use { it.text(200_000) } } catch (e: IOException) { e.message.orEmpty() }

    companion object {
        /** The station that this app was made for. */
        const val NEEDS = "0.3.8"
        private val IDS = SetSerializer(String.serializer())

        /** Asks a computer who it is, before the user adds it. */
        fun meet(address: String, door: Door = WebDoor(address)): Known = door.ask("GET", "/v1/hello", 15_000, null).use { reply ->
            val said = reply.text(64 * 1024)
            if (reply.code != 200) {
                val why = try { ((Catalogue.json.parseToJsonElement(said) as? JsonObject)?.get("error") as? JsonPrimitive)?.contentOrNull } catch (_: Exception) { null }
                throw IOException(why ?: if (reply.code in 502..504) "Graven isn't running on this computer." else "This is not a computer with Graven.")
            }
            try { Catalogue.json.decodeFromString(Hello.serializer(), said).run { Known(address, name.take(30), card, vram, ram) } } catch (_: Exception) { throw FileNotFoundException("This is not a computer with Graven.") }
        }
    }
}

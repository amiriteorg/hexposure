package run.hexposure.place

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import run.hexposure.core.CantPlan
import run.hexposure.core.Catalogue
import run.hexposure.core.Given
import run.hexposure.core.Installed
import run.hexposure.core.Keys
import run.hexposure.core.Library
import run.hexposure.core.Quality
import run.hexposure.core.Reply
import run.hexposure.core.Times
import run.hexposure.core.Wish
import run.hexposure.engine.Source
import run.hexposure.engine.Stage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** The line to a computer, with a stand-in for the computer and the troubles of a real line. */
class ComputerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "computer-test")
    private val results = File(folder, "results")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tool = Catalogue.builtIn().family("zimage")!!.copy(id = "enlarge_video", title = "RelayVSR", makes = "larger", takes = "video", qualities = listOf(Quality("hd", "Full HD", 2_073_600)))
    private val catalogue = Catalogue.json.encodeToString(Catalogue.serializer(), Catalogue.builtIn().copy(tools = listOf(tool)))
    private val library = Catalogue.builtIn().family("zimage")!!.let { f -> listOf(Library.item(f, f.variants.first())) + f.parts.map { Library.item(f, it) } }
    private val file = Random(5).nextBytes(700_000)
    private val asked = CopyOnWriteArrayList<String>()
    private val sent = CopyOnWriteArrayList<Pair<String, ByteArray>>()
    private val news = LinkedBlockingQueue<String>()
    private val ended = CopyOnWriteArrayList<Ending>()
    @Volatile private var hello: () -> String = { """{"name":"PC","version":"9.0.0","card":"RTX","vram":12000000000,"free":50000000000}""" }
    @Volatile private var short = 0
    @Volatile private var hold = false

    /** What the computer says, line by line, until somebody hangs up. An empty line in the queue is a broken connection. */
    private inner class Line : InputStream() {
        private var now = ByteArray(0)
        private var at = 0
        @Volatile var closed = false
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            while (at == now.size) {
                if (closed) throw IOException("closed")
                val next = news.poll(20, TimeUnit.MILLISECONDS) ?: continue
                if (next.isEmpty()) return -1
                now = (next + "\n").toByteArray()
                at = 0
            }
            val n = minOf(len, now.size - at)
            now.copyInto(b, off, at, at + n)
            at += n
            return n
        }
    }

    /** A slow line on the way up. */
    private inner class Up : ByteArrayOutputStream() {
        override fun write(b: ByteArray, off: Int, len: Int) { super.write(b, off, len); while (hold && size() > 256 * 1024) Thread.sleep(5) }
    }

    private val door = Door { method, path, _, parcel ->
        parcel?.let { p -> sent += path to Up().also(p.write).toByteArray().also { assertEquals(p.size, it.size.toLong()) } }
        asked += "$method $path"
        fun reply(bytes: ByteArray, said: Int = bytes.size) = Reply(200, mapOf("content-length" to "$said"), bytes.inputStream())
        when {
            path == "/v1/hello" -> reply(hello().toByteArray())
            path == "/v1/catalogue" -> reply(catalogue.toByteArray())
            path == "/v1/library" -> reply(Catalogue.json.encodeToString(ListSerializer(Installed.serializer()), library).toByteArray())
            path.startsWith("/v1/follow") -> Line().let { Reply(200, emptyMap(), it, { it.closed = true }) }
            method == "GET" && (path.startsWith("/v1/pictures/") || path.startsWith("/v1/videos/")) -> reply("""{"here": false}""".toByteArray())
            path.endsWith("/file") -> if (short-- > 0) reply(file.copyOf(300_000), file.size) else reply(file)
            path.endsWith("/small") -> reply(ByteArray(50))
            else -> reply("{}".toByteArray())
        }
    }

    private lateinit var computer: Computer

    private fun wait(what: String, until: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!until()) {
            assertTrue("$what: ${computer.state.value}, ${computer.reach.value}, ${computer.trouble.value}, $asked", System.currentTimeMillis() < end)
            Thread.sleep(5)
        }
    }

    private fun say(now: String = "null", ready: String = "", waiting: String = "") = news.put("""{"now":$now,"waiting":[$waiting],"preview":0,"ready":[$ready],"library":1,"downloads":[],"free":5}""")
    private fun job(id: String, stage: String, more: String = "") = """{"id":"$id","title":"a cat","video":false,"stage":"$stage"$more}"""
    private fun made(id: String, name: String = "$id.png") = """{"id":"$id","file":"$name","video":false,"width":64,"height":64,"time":1,"seconds":2.0,"model":"Z","family":"zimage","bytes":${file.size}}"""

    private fun make(id: String, vararg pictures: Given) = runBlocking {
        val model = library.first()
        computer.make(id, Wish("zimage", model.file, "a cat", pictures = pictures.toList()), model, computer.catalogue.family("zimage")!!)
    }

    @Before fun start() {
        folder.deleteRecursively()
        folder.mkdirs()
        computer = Computer(Known("https://pc.example.ts.net:4390", "PC"), scope, File(folder, "pc"), results, "phone", { Keys() }, { Times() }, door)
        scope.launch(Dispatchers.Unconfined) { computer.ended.collect { ended += it } }
        computer.listen()
        say()
        wait("connects") { computer.reach.value == Computer.Reach.THERE && computer.models.value.isNotEmpty() }
    }

    @After fun end() {
        scope.cancel()
        folder.deleteRecursively()
    }

    @Test fun aResultArrivesWholeAfterAnInterruption() {
        val picture = File(folder, "start.png").also { f -> f.outputStream().use { Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) } }
        make("j1", Given("start", picture.path))
        assertTrue(computer.busy)
        val upload = sent.first { it.first.startsWith("/v1/pictures/") }
        assertTrue(upload.first.substringAfterLast('/') in String(sent.first { it.first == "/v1/jobs" }.second))
        say(job("j1", "DRAWING", ""","step":3,"steps":8"""))
        wait("draws") { computer.state.value.now?.step == 3 }
        // The line breaks, and the job ends while nobody listens. The first try to fetch the result breaks off as well.
        short = 1
        news.put("")
        say(job("j1", "DONE"), made("j1"))
        wait("is told") { "POST /v1/made/j1/got" !in asked && asked.count { it == "GET /v1/made/j1/file" } == 1 || "POST /v1/made/j1/got" in asked }
        Thread.sleep(2500)
        say(job("j1", "DONE"), made("j1"))
        wait("arrives") { "POST /v1/made/j1/got" in asked }
        assertArrayEquals(file, File(results, "j1.png").readBytes())
        assertEquals(setOf("j1.png", "j1.jpg", "j1.json"), results.list()!!.toSet())
        assertEquals("j1", ended.single().made!!.id)
        wait("is over") { computer.state.value.now?.stage == Stage.DONE && !computer.busy }
    }

    @Test fun theComputerCannotChooseWhereFilesGo() {
        say(ready = listOf(made("../x"), made("j2", "../../j2.png"), made("j3", "j3.apk")).joinToString(","))
        say(ready = made("j4"))
        wait("the good one arrives") { "POST /v1/made/j4/got" in asked }
        assertEquals(setOf("j4.png", "j4.jpg", "j4.json"), results.list()!!.toSet())
        assertFalse(asked.any { "x/" in it || "j2" in it || "j3" in it })
    }

    @Test fun failuresAndStoppedJobsLeaveTheList() {
        make("j5")
        say(job("j5", "DRAWING"))
        say(job("j5", "FAILED", ""","error":"The computer ran out of memory.""""))
        wait("is told") { ended.isNotEmpty() }
        assertEquals("The computer ran out of memory.", ended.single().error)
        assertEquals(Stage.FAILED, computer.state.value.now?.stage)
        make("j6")
        say(waiting = job("j6", "WAITING"))
        wait("waits") { computer.state.value.waiting.size == 1 }
        say()
        wait("is forgotten") { !computer.busy }
    }

    private fun larger(id: String): kotlinx.coroutines.Job {
        val film = File(folder, "own.mp4").apply { writeBytes(file) }
        val found = computer.catalogue.larger(true)!!
        val (_, size) = computer.outline.larger(found, 1024, 576).single()
        return scope.launch { computer.larger(id, Source(film, true, 1024, 576, 121, 24), found, size, "Larger: a video") }
    }

    @Test fun aVideoGoesThereAndComesBackLarger() {
        hold = true
        val way = larger("j8")
        wait("is on its way") { computer.state.value.now?.let { it.id == "j8" && it.stage == Stage.SENDING && it.step > 0 } == true }
        assertTrue(computer.busy)
        hold = false
        wait("is ordered") { way.isCompleted && sent.any { it.first == "/v1/jobs" } }
        val (path, bytes) = sent.first { it.first.startsWith("/v1/videos/") }
        assertArrayEquals(file, bytes)
        val order = Catalogue.json.parseToJsonElement(String(sent.first { it.first == "/v1/jobs" }.second)).jsonObject
        assertEquals(listOf("1920", "1080", "121", "24", "enlarge_video", null), listOf("width", "height", "frames", "fps", "family", "wish").map { order[it]?.jsonPrimitive?.content })
        assertTrue(path.substringAfterLast('/') in order["pictures"].toString())
        assertTrue("the computer has not said anything yet, but it will", computer.busy)
    }

    @Test fun anUploadCanBeStopped() {
        hold = true
        val way = larger("j9")
        wait("is on its way") { computer.state.value.now?.stage == Stage.SENDING }
        computer.stop("j9")
        hold = false
        wait("ends") { way.isCompleted && !computer.busy && computer.state.value.now == null }
        assertFalse(asked.any { it == "POST /v1/jobs" || "stop" in it })
    }

    @Test fun saysWhyItIsAwayAndComesBack() {
        hello = { throw UnknownHostException() }
        news.put("")
        wait("is away") { computer.reach.value == Computer.Reach.AWAY }
        assertTrue(computer.trouble.value!!, "Tailscale" in computer.trouble.value!!)
        try { make("j7"); assertTrue("should not plan", false) } catch (e: CantPlan) { assertTrue("Tailscale" in e.message!!) }
        hello = { throw SocketTimeoutException() }
        wait("does not answer") { "awake" in computer.trouble.value.orEmpty() }
        hello = { """{"name":"PC","version":"0.1.0","free":1}""" }
        say()
        wait("is back") { computer.reach.value == Computer.Reach.THERE }
        assertTrue(computer.old)
    }
}

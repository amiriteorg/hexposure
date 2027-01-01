package run.hexposure.data

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import run.hexposure.core.Catalogue
import run.hexposure.core.Find
import run.hexposure.core.FindFile
import run.hexposure.core.Http
import run.hexposure.core.Kind
import run.hexposure.core.Library
import run.hexposure.core.Reply
import run.hexposure.core.Site
import java.io.File
import java.io.InputStream
import kotlin.random.Random

/** The download list with a slow pretend server, and the changes of mind that people really make. */
class DownloadsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "downloads-test")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val data = Random(3).nextBytes(6_000_000)
    @Volatile private var pause = 2L
    @Volatile private var mobile = false
    private lateinit var library: Library
    private lateinit var downloads: Downloads

    private val server = Http { _, headers ->
        val (from, to) = headers["Range"]!!.removePrefix("bytes=").split('-').map { it.toInt() }
        val body = object : InputStream() {
            var at = from
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (at > to) return -1
                if (pause > 0) Thread.sleep(pause)
                val n = minOf(len, to - at + 1, 16_000)
                data.copyInto(b, off, at, at + n)
                at += n
                return n
            }
        }
        Reply(206, mapOf("content-range" to "bytes $from-$to/${data.size}"), body)
    }

    private fun open() = Downloads(context, scope, library, Catalogue.builtIn(), server, File(folder, "list.json"), { mobile }, { downloads.work {} }) {}

    private fun find(id: String) = Find(Site.CIVITAI, id, "Style $id", kind = Kind.LORA, page = "https://civitai.com/models/$id")
    private fun file(id: String) = FindFile("style.safetensors", "https://civitai.com/api/download/models/$id", data.size.toLong())
    private fun add(id: String) = downloads.add(find(id), file(id))
    private fun place(id: String) = Library.place(find(id), file(id))

    private fun wait(what: String, seconds: Int = 20, until: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!until()) {
            assertTrue("$what: ${downloads.items.value}", System.currentTimeMillis() < end)
            Thread.sleep(5)
        }
    }

    @Before fun start() {
        folder.deleteRecursively()
        folder.mkdirs()
        library = Library(File(folder, "models").apply { mkdirs() })
        downloads = open()
    }

    @After fun end() {
        scope.cancel()
        folder.deleteRecursively()
    }

    @Test fun aFileThatIsDroppedAndChosenAgainArrivesWhole() {
        for (round in 1..6) {
            val id = "1$round"
            add(id)
            wait("begins") { File(library.folder, place(id) + ".part").length() > 0 && downloads.items.value.any { it.bytes > 0 } }
            downloads.drop(place(id))
            Thread.sleep(round * 90L)
            add(id)
            wait("arrives") { downloads.items.value.isEmpty() }
            assertArrayEquals(data, File(library.folder, place(id)).readBytes())
        }
        assertEquals(6, library.all().size)
    }

    @Test fun aDroppedFileLeavesNothingBehind() {
        add("2")
        wait("begins") { downloads.items.value.any { it.bytes > 0 } }
        downloads.drop(place("2"))
        wait("is cleaned") { File(library.folder, place("2")).parentFile!!.list().isNullOrEmpty() }
        assertTrue(library.all().isEmpty())
    }

    @Test fun nobodyIsForgottenAtTheLastMoment() {
        pause = 0
        // Each new one comes at about the moment in which the one before is finished.
        for (i in 100..139) {
            add("$i")
            if (i % 4 > 0) wait("$i") { downloads.items.value.none { it.item.file == place("$i") } }
        }
        wait("all arrive") { downloads.items.value.isEmpty() }
        assertEquals(40, library.all().size)
    }

    @Test fun waitsWhenThePhoneMovesToMobileData() {
        add("3")
        wait("begins") { downloads.items.value.any { it.bytes > 0 } }
        mobile = true
        wait("stops") { downloads.items.value.single().run { progress == Progress.PAUSED && error == Downloads.MOBILE } }
        // A tap by the user is a yes.
        downloads.resume()
        wait("arrives") { downloads.items.value.isEmpty() }
        assertArrayEquals(data, File(library.folder, place("3")).readBytes())
    }

    @Test fun goesOnAfterTheAppWasEnded() {
        add("4")
        wait("begins") { downloads.items.value.any { it.bytes > 0 } }
        downloads.pause()
        val text = File(folder, "list.json").readText().replace("PAUSED", "FETCHING")
        wait("stops") { !downloads.working }
        File(folder, "list.json").writeText(text)
        mobile = true
        downloads = open()
        downloads.wake()
        assertEquals(Progress.PAUSED, downloads.items.value.single().progress)
        File(folder, "list.json").writeText(text)
        mobile = false
        downloads = open()
        downloads.wake()
        wait("arrives") { downloads.items.value.isEmpty() }
        assertArrayEquals(data, File(library.folder, place("4")).readBytes())
    }
}

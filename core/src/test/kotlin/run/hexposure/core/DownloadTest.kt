package run.hexposure.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random

class DownloadTest {
    @get:Rule val folder = TemporaryFolder()
    private val data = Random(5).nextBytes(3_000_017)
    private val sum = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    private val quiet = { _: Downloader.Stage, _: Long, _: Long -> }

    private fun fetch(server: Http, to: File, sha: String? = sum) = runBlocking {
        Downloader(server, 4, 200_000).fetch("https://x/y", to, data.size.toLong(), sha, Site.HUGGING_FACE, quiet)
    }

    private fun clean(to: File) = to.parentFile!!.list()!!.toList()

    @Test fun fetchesInPiecesOverBrokenConnections() {
        val to = File(folder.root, "a/model.gguf")
        fetch(FileServer(data, breakEvery = 120_000), to)
        assertArrayEquals(data, to.readBytes())
        assertEquals(listOf("model.gguf"), clean(to))
    }

    @Test fun worksWithServersThatOnlySendWholeFiles() {
        val to = File(folder.root, "b/model.gguf")
        fetch(FileServer(data, ranges = false), to)
        assertArrayEquals(data, to.readBytes())
        assertEquals(listOf("model.gguf"), clean(to))
    }

    @Test fun goesOnWhereItStopped() = runBlocking {
        val to = File(folder.root, "c/model.gguf")
        lateinit var job: Job
        val first = FileServer(data, onRead = { if (it > 1_800_000) job.cancel(CancellationException("stop")) })
        job = async(Dispatchers.IO) { Downloader(first, 4, 200_000).fetch("https://x/y", to, data.size.toLong(), sum, Site.HUGGING_FACE, quiet) }
        job.join()
        job.cancelAndJoin()
        assertFalse(to.exists())
        val second = FileServer(data)
        Downloader(second, 4, 200_000).fetch("https://x/y", to, data.size.toLong(), sum, Site.HUGGING_FACE, quiet)
        assertArrayEquals(data, to.readBytes())
        assertTrue("sent ${second.sent} again", second.sent in 1..2_200_000)
    }

    @Test fun throwsAwayAFileWithAWrongChecksum() {
        val to = File(folder.root, "d/model.gguf")
        assertThrows(Downloader.Damaged::class.java) { fetch(FileServer(data), to, "0".repeat(64)) }
        assertEquals(emptyList<String>(), clean(to))
    }

    @Test fun takesNoBytesFromAnotherPlaceInTheFile() {
        val to = File(folder.root, "g/model.gguf")
        val honest = FileServer(data)
        // Some caches answer every request with the first part of a file. Without a checksum nobody would notice.
        val wrong = Http { url, headers -> honest.get(url, if (headers["Range"] == null) headers else mapOf("Range" to "bytes=0-199999")) }
        fetch(wrong, to, null)
        assertArrayEquals(data, to.readBytes())
    }

    @Test fun doesNotMixTwoFilesWithTheSameName() = runBlocking {
        val to = File(folder.root, "h/model.gguf")
        val other = Random(6).nextBytes(data.size)
        lateinit var job: Job
        val first = FileServer(other, onRead = { if (it > 1_500_000) job.cancel(CancellationException("stop")) })
        job = async(Dispatchers.IO) { Downloader(first, 4, 200_000).fetch("https://x/one", to, data.size.toLong(), null, Site.CIVITAI, quiet) }
        job.join()
        Downloader(FileServer(data), 4, 200_000).fetch("https://x/two", to, data.size.toLong(), null, Site.CIVITAI, quiet)
        assertArrayEquals(data, to.readBytes())
    }

    @Test fun stopsAtOnceWhenTheConnectionHangs() = runBlocking {
        val to = File(folder.root, "i/model.gguf")
        val closed = java.util.concurrent.CountDownLatch(1)
        val hanging = Http { _, _ ->
            val body = object : java.io.InputStream() {
                override fun read(): Int = -1
                override fun read(b: ByteArray, off: Int, len: Int): Int { closed.await(); throw java.io.IOException("closed") }
            }
            Reply(206, mapOf("content-range" to "bytes 0-9/10"), body, abort = { closed.countDown() })
        }
        val job = async(Dispatchers.IO) { Downloader(hanging, 1, 200_000).fetch("https://x/y", to, 10, null, Site.CIVITAI, quiet) }
        kotlinx.coroutines.delay(200)
        val start = System.nanoTime()
        kotlinx.coroutines.withTimeout(5_000) { job.cancelAndJoin() }
        assertTrue((System.nanoTime() - start) / 1e9 < 2)
    }

    @Test fun saysWhyTheSiteRefuses() {
        val to = File(folder.root, "e/model.gguf")
        val error = assertThrows(SiteError::class.java) { fetch(FakeHttp { Triple(401, "", emptyMap()) }, to) }
        assertTrue(error.message!!, "access token" in error.message!!)
    }

    @Test fun refusesWhenTheDiskIsTooSmall() {
        val to = File(folder.root, "f/model.gguf")
        val error = assertThrows(java.io.IOException::class.java) {
            runBlocking { Downloader(FileServer(data)).fetch("https://x/y", to, Long.MAX_VALUE / 4, null, Site.HUGGING_FACE, quiet) }
        }
        assertTrue(error.message!!, "free space" in error.message!!)
    }

    /** Fetches a real file of 336 MB: HEXPOSURE_ONLINE=1 ./gradlew :core:test */
    @Test fun fetchesARealFile() = runBlocking {
        org.junit.Assume.assumeTrue(System.getenv("HEXPOSURE_ONLINE") != null)
        val file = Catalogue.builtIn().family("klein4")!!.parts.first { it.role == "vae" }.file
        val to = File(folder.root, "real/" + file.name)
        for (connections in listOf(1, 4)) {
            val start = System.nanoTime()
            Downloader(WebHttp { Keys() }, connections).fetch(file.url, to, file.size, file.sha256, Site.HUGGING_FACE, quiet)
            println("$connections connections: ${Downloader.bytes((file.size / ((System.nanoTime() - start) / 1e9)).toLong())} per second, with the check")
            assertEquals(file.size, to.length())
            to.delete()
        }
    }
}

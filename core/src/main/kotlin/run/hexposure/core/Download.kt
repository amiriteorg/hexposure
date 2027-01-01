package run.hexposure.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.BitSet
import java.util.concurrent.atomic.AtomicLong

/**
 * Fetches one large file in pieces, over several connections at once. Finished pieces are remembered next to
 * the file, so a download goes on where it stopped, also after the phone was switched off. The file gets its
 * real name only after its checksum was right.
 */
class Downloader(private val http: Http, private val connections: Int = 4, private val piece: Long = 32L * 1024 * 1024) {
    enum class Stage { FETCHING, CHECKING }

    class Damaged(message: String) : IOException(message)

    suspend fun fetch(url: String, to: File, size: Long, sha256: String?, site: Site, onProgress: (Stage, Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        to.parentFile?.mkdirs()
        val part = File(to.path + ".part")
        val marks = File(to.path + ".marks")
        val total = if (size > 0) size else measure(url, site)
        // Marks count only for the same contents, or the same address when nobody says what the contents are.
        val what = sha256?.lowercase() ?: url.substringBefore('?')
        // The unfinished file already has its full length, but only the finished pieces take up space.
        val free = to.absoluteFile.parentFile.usableSpace + if (total > 0) read(marks, total, what, sha256 != null, ((total + piece - 1) / piece).toInt()).cardinality() * piece else 0
        if (total > 0 && free in 1 until total + SPARE) {
            throw IOException("There is not enough free space: ${bytes(total + SPARE - free)} more is needed.")
        }
        if (total > 0 && pieces(url, part, marks, total, what, sha256 != null, site, onProgress)) {
            // done in pieces
        } else {
            marks.delete()
            whole(url, part, total, site, onProgress)
        }
        if (total > 0 && part.length() != total) throw Damaged("The file has the wrong size. Try again.")
        if (sha256 != null) {
            val found = sha256(part) { onProgress(Stage.CHECKING, it, part.length()) }
            if (!found.equals(sha256, true)) {
                part.delete()
                marks.delete()
                throw Damaged("The file was damaged on the way, or it was replaced on ${site.title}. Try again.")
            }
        }
        if (!part.renameTo(to)) throw IOException("The finished file could not be given its name.")
        marks.delete()
    }

    private fun measure(url: String, site: Site): Long = http.get(url, mapOf("Range" to "bytes=0-0")).use { reply ->
        if (reply.code !in 200..299) throw SiteError(reply.code, site.explain(reply.code))
        reply.header("content-range")?.substringAfterLast('/')?.toLongOrNull() ?: reply.header("content-length")?.toLongOrNull()?.takeIf { reply.code == 200 } ?: 0
    }

    /** Returns false when the server can't send parts of a file. */
    private suspend fun pieces(
        url: String, part: File, marks: File, total: Long, what: String, checked: Boolean, site: Site, onProgress: (Stage, Long, Long) -> Unit,
    ): Boolean = coroutineScope {
        val count = ((total + piece - 1) / piece).toInt()
        val done = read(marks, total, what, checked, count)
        if (!part.exists() || part.length() != total) {
            // A file that was begun in one go has no marks; its bytes are not trusted.
            done.clear()
            RandomAccessFile(part, "rw").use { it.setLength(total) }
        }
        fun length(i: Int) = minOf(piece, total - i * piece)
        val have = AtomicLong((0 until count).filter { done[it] }.sumOf(::length))
        val waiting = ArrayDeque((0 until count).filter { !done[it] })
        var splittable = true
        val open = Open()
        onProgress(Stage.FETCHING, have.get(), total)

        suspend fun work() {
            val buffer = ByteArray(256 * 1024)
            RandomAccessFile(part, "rw").use { file ->
                val channel = file.channel
                while (splittable) {
                    val i = synchronized(waiting) { waiting.removeFirstOrNull() } ?: return
                    val start = i * piece
                    val need = length(i)
                    var got = 0L
                    var tries = 0
                    while (got < need) {
                        currentCoroutineContext().ensureActive()
                        try {
                            open.use(http.get(url, mapOf("Range" to "bytes=${start + got}-${start + need - 1}"))) { reply ->
                                if (reply.code == 200) {
                                    if (count == 1 && got == 0L) Unit else { splittable = false; return }
                                } else if (reply.code != 206) throw SiteError(reply.code, site.explain(reply.code))
                                // Some caches answer every request with the same part. Then only the whole file in one go is safe.
                                else if (!fits(reply.header("content-range"), start + got, total)) { splittable = false; return }
                                while (got < need) {
                                    val n = reply.body.read(buffer, 0, minOf(buffer.size.toLong(), need - got).toInt())
                                    if (n < 0) throw IOException("The connection ended too early.")
                                    val bytes = ByteBuffer.wrap(buffer, 0, n)
                                    var at = start + got
                                    while (bytes.hasRemaining()) at += channel.write(bytes, at)
                                    got += n
                                    tries = 0
                                    onProgress(Stage.FETCHING, have.addAndGet(n.toLong()), total)
                                    currentCoroutineContext().ensureActive()
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: SiteError) {
                            if (e.code !in setOf(408, 429) && e.code < 500 || ++tries > 6) throw e
                            delay(2000L * tries * tries)
                        } catch (e: IOException) {
                            if (++tries > 8) throw e
                            delay(1000L * tries * tries)
                        }
                    }
                    synchronized(done) {
                        done.set(i)
                        // The bytes first, then the mark: the phone may be switched off between the two.
                        channel.force(false)
                        write(marks, total, what, done)
                    }
                }
            }
        }
        val guard = launch(Dispatchers.IO) { open.closeWhenCancelled() }
        coroutineScope { repeat(minOf(connections, count)) { launch(Dispatchers.IO) { work() } } }
        guard.cancel()
        splittable
    }

    private suspend fun whole(url: String, part: File, total: Long, site: Site, onProgress: (Stage, Long, Long) -> Unit) = coroutineScope {
        val open = Open()
        val guard = launch(Dispatchers.IO) { open.closeWhenCancelled() }
        open.use(http.get(url, emptyMap())) { reply ->
            if (reply.code != 200) throw SiteError(reply.code, site.explain(reply.code))
            val size = reply.header("content-length")?.toLongOrNull() ?: total
            var got = 0L
            part.outputStream().use { out ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = reply.body.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    got += n
                    onProgress(Stage.FETCHING, got, size)
                }
            }
            if (size > 0 && got != size) throw IOException("The connection ended too early.")
        }
        guard.cancel()
    }

    /** The connections in use. A read can't be interrupted, so a stopped download closes them from outside. */
    private class Open {
        private val replies = HashSet<Reply>()
        private var closed = false

        inline fun use(reply: Reply, work: (Reply) -> Unit) {
            val late = synchronized(replies) { replies += reply; closed }
            try {
                if (late) throw IOException("stopped")
                reply.use(work)
            } finally {
                synchronized(replies) { replies -= reply }
            }
        }

        suspend fun closeWhenCancelled() {
            try {
                awaitCancellation()
            } finally {
                synchronized(replies) { closed = true; replies.toList() }.forEach { runCatching(it.abort) }
            }
        }
    }

    /** "bytes 100-199/1000". A server that leaves it out is trusted; a wrong one is not. */
    private fun fits(header: String?, from: Long, total: Long): Boolean {
        val (first, size) = Regex("bytes (\\d+)-\\d+/(\\d+|\\*)").find(header ?: return true)?.destructured ?: return false
        return first.toLong() == from && (size == "*" || size.toLong() == total)
    }

    private fun write(marks: File, total: Long, what: String, done: BitSet) {
        val next = File(marks.path + ".new")
        next.writeText("$total $piece $what\n" + done.toLongArray().joinToString(" "))
        next.renameTo(marks)
    }

    private fun read(marks: File, total: Long, what: String, checked: Boolean, count: Int): BitSet = try {
        val lines = marks.readLines()
        // The first test version wrote no contents; its marks are good enough when a checksum follows.
        if (lines[0] == "$total $piece $what" || checked && lines[0] == "$total $piece") {
            BitSet.valueOf(lines.getOrElse(1) { "" }.split(' ').filter { it.isNotEmpty() }.map { it.toLong() }.toLongArray())
                .also { if (it.length() > count) it.clear() }
        } else BitSet()
    } catch (_: Exception) {
        BitSet()
    }

    companion object {
        /** Left free for the system and for the videos that come later. */
        const val SPARE = 1_500_000_000L

        suspend fun sha256(file: File, onProgress: (Long) -> Unit = {}): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(4 * 1024 * 1024)
            var at = 0L
            file.inputStream().use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    at += n
                    onProgress(at)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /** A short name for an address, without what follows a question mark. */
        fun short(url: String): String =
            MessageDigest.getInstance("SHA-256").digest(url.substringBefore('?').toByteArray()).take(4).joinToString("") { "%02x".format(it) }

        fun bytes(value: Long): String = when {
            value >= 1_000_000_000 -> String.format(java.util.Locale.ROOT, "%.1f GB", value / 1e9)
            value >= 1_000_000 -> "${value / 1_000_000} MB"
            else -> "${maxOf(1, value / 1000)} kB"
        }
    }
}

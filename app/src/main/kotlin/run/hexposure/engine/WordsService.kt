package run.hexposure.engine

import android.app.Service
import android.content.Intent
import android.os.IBinder
import java.io.File

/** Holds the small language model in a process of its own, so that its memory is free the moment nobody types any more, and a fault in it ends nothing else. */
class WordsService : Service() {
    @Volatile private var handle = 0L
    private var path: String? = null

    private val words = object : IWords.Stub() {
        @Synchronized
        override fun open(path: String): Boolean {
            if (handle != 0L && path == this@WordsService.path) return true
            close()
            if (!File(path).isFile) return false
            // Half of the cores: the rest draws the screen. More threads wait for the slowest one.
            handle = WordsNative.open(path, (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4), ROOM)
            this@WordsService.path = path
            return handle != 0L
        }

        override fun write(head: ByteArray, tail: ByteArray, most: Int, warmth: Float, seed: Int, sure: Float): ByteArray? =
            handle.takeIf { it != 0L }?.let { WordsNative.write(it, head, tail, most, warmth, seed, sure) }

        override fun soFar(): ByteArray = handle.takeIf { it != 0L }?.let { WordsNative.soFar(it) } ?: ByteArray(0)
        override fun stop() { handle.takeIf { it != 0L }?.let { WordsNative.stop(it) } }
    }

    override fun onBind(intent: Intent): IBinder = words

    private fun close() {
        val old = handle
        handle = 0L
        if (old != 0L) { WordsNative.stop(old); WordsNative.close(old) }
    }

    override fun onDestroy() {
        close()
        super.onDestroy()
        // Android would keep the empty process, and its memory with it.
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    private companion object {
        /** Tokens for the question and the answer together. */
        const val ROOM = 3072
    }
}

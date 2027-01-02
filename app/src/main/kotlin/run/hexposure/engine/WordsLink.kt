package run.hexposure.engine

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import run.hexposure.core.Writing
import java.io.File

/** The app's side of the small language model. It is loaded when somebody types, and put away when nobody has for a while. */
class WordsLink(private val context: Context, private val scope: CoroutineScope, private val file: () -> File?) {
    private val one = Mutex()
    private var link = CompletableDeferred<IWords>()
    private var bound = false
    private var away: Job? = null
    @Volatile private var now: IWords? = null

    /** The model is on the phone, and the phone's processor is new enough for it. */
    val ready: Boolean get() = able && file() != null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) { IWords.Stub.asInterface(service).let { now = it; link.complete(it) } }
        override fun onServiceDisconnected(name: ComponentName) = lost()
        override fun onBindingDied(name: ComponentName) = rest()
        override fun onNullBinding(name: ComponentName) = rest()
    }

    private fun lost() { now = null; link = CompletableDeferred() }

    private suspend fun get(): IWords? = withContext(Dispatchers.Main.immediate) {
        away?.cancel()
        away = scope.launch(Dispatchers.Main) { delay(IDLE); rest() }
        if (!bound) bound = context.bindService(Intent(context, WordsService::class.java), connection, Context.BIND_AUTO_CREATE)
        withTimeoutOrNull(5_000) { link.await() }
    }

    /**
     * Asks the model. Null when it has no answer, and when a newer question came, which is why nobody waits for an old one.
     * `seen` gets what is there of the answer, a few times a second.
     */
    suspend fun ask(question: Writing.Question, most: Int, warmth: Float = 0f, seed: Int = 0, sure: Float = 0f, seen: ((String) -> Unit)? = null): String? {
        val path = (if (able) file() else null)?.path ?: return null
        return one.withLock {
            val words = get() ?: return null
            try {
                if (!runInterruptible(Dispatchers.IO) { words.open(path) }) return null
                val watcher = seen?.let { scope.launch(Dispatchers.IO) { while (true) { delay(120); runCatching { words.soFar().decodeToString() }.getOrNull()?.let(it) } } }
                val done = CompletableDeferred<ByteArray?>()
                // The call itself can't be cancelled, so it is told to stop and then ends by itself.
                val call = scope.launch(Dispatchers.IO) { done.complete(try { words.write(question.head.toByteArray(), question.tail.toByteArray(), most, warmth, seed, sure) } catch (_: Exception) { null }) }
                try {
                    done.await()?.decodeToString()
                } catch (e: CancellationException) {
                    runCatching { words.stop() }
                    withContext(kotlinx.coroutines.NonCancellable) { call.join() }
                    throw e
                } finally {
                    watcher?.cancel()
                }
            } catch (_: RemoteException) {
                null
            }
        }
    }

    /** Gives its memory back. */
    fun rest() {
        away?.cancel()
        runCatching { now?.stop() }
        if (bound) runCatching { context.unbindService(connection) }
        bound = false
        lost()
    }

    companion object {
        private const val IDLE = 120_000L

        /**
         * The library is built for processors since about 2022, which can multiply small matrices at once. An emulator on a Mac can too, but
         * doesn't say so: adb shell setprop log.tag.graven-words VERBOSE
         */
        val able: Boolean by lazy {
            runCatching { File("/proc/cpuinfo").useLines { lines -> lines.any { it.startsWith("Features") && " i8mm" in it } } }.getOrDefault(false) || Log.isLoggable("graven-words", Log.VERBOSE)
        }
    }
}

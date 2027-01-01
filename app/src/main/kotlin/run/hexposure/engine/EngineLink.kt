package run.hexposure.engine

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.DeadObjectException
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import run.hexposure.core.Catalogue

/** The app's side of the engine process. */
class EngineLink(private val context: Context) {
    private val json = Catalogue.json
    private val sent = ArrayList<Job>()
    private var engine: IEngine? = null
    private var bound = false

    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state
    private val _preview = MutableStateFlow<Pair<String, Bitmap>?>(null)
    val preview: StateFlow<Pair<String, Bitmap>?> = _preview

    private val listener = object : IEngineListener.Stub() {
        override fun changed(state: String) {
            val next = json.decodeFromString(EngineState.serializer(), state)
            // A new engine process knows nothing about a job that ended with the old one; keep showing that.
            _state.update { old -> if (next.now == null && old.now != null) next.copy(now = if (old.now.over) old.now else old.now.copy(stage = Stage.FAILED, error = why())) else next }
        }

        override fun preview(id: String, jpeg: ByteArray) {
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.let { _preview.value = id to it }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            val link = IEngine.Stub.asInterface(service)
            val jobs = synchronized(sent) { engine = link; sent.toList().also { sent.clear() } }
            try {
                link.listen(listener)
            } catch (_: Exception) {
                return lost()
            }
            jobs.forEach { send(link, it) }
        }

        override fun onServiceDisconnected(name: ComponentName) = lost()
        override fun onBindingDied(name: ComponentName) {
            lost()
            unbind()
        }
    }

    private fun lost() {
        synchronized(sent) { engine = null }
        val why = why()
        _state.update { old ->
            val now = old.now
            EngineState(now = if (now == null || now.over) now else now.copy(stage = Stage.FAILED, error = why), devices = old.devices, version = old.version)
        }
    }

    /** Android keeps a short record of why a process ended. */
    private fun why(): String {
        val last = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 8)
            .firstOrNull { it.processName.endsWith(":engine") }
        return when (last?.reason) {
            ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE ->
                "The phone ran out of memory. Close other apps, or choose a smaller size."
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "The engine crashed. Settings has the engine's report."
            ApplicationExitInfo.REASON_SIGNALED -> if (last.status == 9) "The phone ended the engine, most likely because memory ran out. Close other apps, or choose a smaller size." else "The engine crashed (signal ${last.status})."
            else -> "The engine stopped unexpectedly."
        }
    }

    /** Only looks: the engine process starts, but it loads no model. */
    fun bind() {
        if (bound) return
        bound = context.bindService(Intent(context, EngineService::class.java), connection, Context.BIND_AUTO_CREATE)
    }

    fun unbind() {
        if (!bound) return
        bound = false
        val link = synchronized(sent) { engine.also { engine = null } }
        // While the app sleeps, calls to it would pile up until Android ends it.
        try { link?.unlisten(listener) } catch (_: Exception) {}
        try { context.unbindService(connection) } catch (_: IllegalArgumentException) {}
    }

    fun add(job: Job) {
        // Started as well as bound, so that it goes on working when the app is closed.
        context.startForegroundService(Intent(context, EngineService::class.java))
        bind()
        val link = synchronized(sent) { engine.also { if (it == null) sent += job } } ?: return
        send(link, job)
    }

    private fun send(link: IEngine, job: Job) {
        try {
            link.add(json.encodeToString(Job.serializer(), job))
        } catch (_: DeadObjectException) {
            lost()
        } catch (e: Exception) {
            // The engine lives, but this job could not be handed over.
            Log.e("hexposure", "job", e)
            _state.update { it.copy(now = it.now?.takeIf { now -> !now.over } ?: JobState(job.id, job.title, job.video, Stage.FAILED, error = "This could not be sent to the engine. Use a shorter description.")) }
        }
    }

    fun stop(id: String) = call { it.stop(id) }
    fun rest() = call { it.rest() }
    fun log(): String = try { engine?.log() ?: "The engine is not running." } catch (_: Exception) { "The engine is not running." }

    private fun call(block: (IEngine) -> Unit) {
        try { engine?.let(block) } catch (_: Exception) { lost() }
    }

    /** Forgets a finished job on the screen. */
    fun clear() = _state.update { if (it.now?.over == true) it.copy(now = null) else it }
}

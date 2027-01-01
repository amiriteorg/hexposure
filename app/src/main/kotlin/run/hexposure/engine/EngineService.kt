package run.hexposure.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.RemoteCallbackList
import android.os.SystemClock
import android.system.Os
import android.util.Log
import run.hexposure.MainActivity
import run.hexposure.R
import run.hexposure.core.Catalogue
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The engine in a process of its own. If a model needs more memory than the phone has, Android ends only this
 * process: the app stays open and says what happened. Ending it also gives all memory of the AI processor back.
 */
class EngineService : Service() {
    private val json = Catalogue.json
    private val listeners = RemoteCallbackList<IEngineListener>()
    private val queue = ArrayDeque<Job>()
    private val thread = HandlerThread("engine", Process.THREAD_PRIORITY_FOREGROUND)
    private lateinit var work: Handler
    private val main by lazy { Handler(mainLooper) }
    private val stop = AtomicBoolean()
    private var broken: String? = null

    @Volatile private var state = EngineState()
    @Volatile private var handle = 0L
    private var loaded: List<String> = emptyList()
    private lateinit var wake: PowerManager.WakeLock

    private val binder = object : IEngine.Stub() {
        override fun listen(listener: IEngineListener) {
            listeners.register(listener)
            listener.changed(json.encodeToString(EngineState.serializer(), state))
        }

        override fun add(job: String) {
            val task = json.decodeFromString(Job.serializer(), job)
            synchronized(queue) { queue += task }
            tell { it.copy(waiting = waiting()) }
            work.post(::next)
        }

        override fun stop(id: String) {
            val waited = synchronized(queue) { queue.removeAll { it.id == id } }
            if (waited) return tell { it.copy(waiting = waiting()) }
            if (state.now?.id != id || state.now?.over == true) return
            stop.set(true)
            Native.cancel(handle)
            // The engine looks for the signal between steps. When it hangs, ending the process is the only way.
            main.postDelayed({ if (stop.get() && state.now?.id == id && state.now?.over == false) Process.killProcess(Process.myPid()) }, 90_000)
        }

        override fun rest() {
            work.post { if (state.now?.over != false) close() }
        }

        override fun log(): String = if (broken == null) Native.log(false) else broken.orEmpty()
    }

    override fun onCreate() {
        super.onCreate()
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hexposure:engine")
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_engine), NotificationManager.IMPORTANCE_LOW))
        thread.start()
        work = Handler(thread.looper)
        work.post {
            try {
                val folder = applicationInfo.nativeLibraryDir
                // The driver looks for its programs here. It reads this only once, so it comes before everything else.
                Os.setenv("ADSP_LIBRARY_PATH", "$folder;/vendor/lib/rfsa/adsp;/vendor/dsp/cdsp;/vendor/dsp", true)
                System.loadLibrary("hexposure")
                Native.start(Native.bytes(listOf("ADSP_LIBRARY_PATH=$folder;/vendor/lib/rfsa/adsp;/vendor/dsp/cdsp;/vendor/dsp")))
                tell { it.copy(devices = Native.devices(), version = Native.version()) }
            } catch (e: Throwable) {
                Log.e(TAG, "engine", e)
                broken = "The engine could not start: ${e.message}"
            }
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        show(state.now?.takeIf { !it.over })
        work.post(::next)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // Nothing may run any more that holds the AI processor, so the whole process goes.
        Process.killProcess(Process.myPid())
    }

    private fun waiting() = synchronized(queue) { queue.map { JobState(it.id, it.title, it.video, Stage.WAITING, family = it.family, expected = it.expected) } }

    private fun tell(change: (EngineState) -> EngineState) {
        val text = synchronized(this) {
            state = change(state)
            json.encodeToString(EngineState.serializer(), state)
        }
        each { it.changed(text) }
    }

    private fun each(call: (IEngineListener) -> Unit) = synchronized(listeners) {
        repeat(listeners.beginBroadcast()) { i -> try { call(listeners.getBroadcastItem(i)) } catch (_: Exception) {} }
        listeners.finishBroadcast()
    }

    private val leave = Runnable {
        if (state.now?.over != false && synchronized(queue) { queue.isEmpty() }) {
            work.post {
                close()
                main.post { stopForeground(STOP_FOREGROUND_DETACH); stopSelf() }
            }
        }
    }

    private fun next() {
        val job = synchronized(queue) { queue.removeFirstOrNull() } ?: return
        main.removeCallbacks(leave)
        stop.set(false)
        wake.acquire(6 * 60 * 60 * 1000L)
        val run = Run(job)
        tell { it.copy(now = run.now, waiting = waiting()) }
        try {
            broken?.let { throw EngineError(it) }
            Native.log(true)
            val result = if (job.upscale != null) run.upscale(job.upscale) else run.make()
            run.end(Stage.DONE, result = result)
        } catch (e: Stopped) {
            run.end(Stage.STOPPED)
        } catch (e: Throwable) {
            Log.e(TAG, "job", e)
            run.end(if (stop.get()) Stage.STOPPED else Stage.FAILED, error = e.message ?: e.javaClass.simpleName)
        } finally {
            wake.release()
        }
        show(run.now)
        // The model stays ready for a while: the next picture then starts at once.
        if (synchronized(queue) { queue.isEmpty() }) main.postDelayed(leave, READY) else work.post(::next)
    }

    private fun close() {
        if (handle != 0L) Native.close(handle)
        handle = 0
        loaded = emptyList()
        tell { it.copy(loaded = null) }
    }

    private class Stopped : Exception()
    private class EngineError(message: String) : Exception(message)

    private inner class Run(private val job: Job) : Native.Target {
        private val begin = SystemClock.elapsedRealtime()
        private var stepBegin = begin
        @Volatile var now = JobState(job.id, job.title, job.video, Stage.LOADING, family = job.family, expected = job.expected)
        private var passes = 0
        private var writer: VideoWriter? = null
        private var sound = false
        private var count = 0
        private var error: Throwable? = null
        private var width = 0
        private var height = 0
        private val file = File(job.out + if (job.video) ".mp4" else ".png")

        private fun seconds() = (SystemClock.elapsedRealtime() - begin) / 1000.0

        private fun set(change: (JobState) -> JobState) {
            val before = now
            now = change(now).copy(seconds = seconds())
            tell { it.copy(now = now) }
            if (before.stage != now.stage || before.step != now.step) show(now)
        }

        fun end(stage: Stage, result: String? = null, error: String? = null) {
            writer?.let { if (stage != Stage.DONE) it.drop() }
            if (stage != Stage.DONE) file.delete()
            set { it.copy(stage = stage, result = result, error = error) }
        }

        private fun check() {
            error?.let { throw it }
            if (stop.get()) throw Stopped()
        }

        fun make(): String {
            File(job.out).parentFile?.mkdirs()
            val files = job.open.filter { it.substringAfter('=').startsWith("/") }
            if (handle == 0L || files != loaded) {
                close()
                handle = Native.open(Native.bytes(job.open), this)
                check()
                if (handle == 0L) throw EngineError(reason("The model could not be opened."))
                loaded = files
                tell { it.copy(loaded = job.family) }
            }
            set { it.copy(stage = Stage.READING) }
            val pictures = job.pictures.map { it.role to rgb(File(it.path)) }
            val made = Native.run(
                handle, Native.bytes(job.run), Array(pictures.size) { pictures[it].second.bytes },
                pictures.flatMap { listOf(it.second.width, it.second.height) }.toIntArray(), pictures.map { it.first }.toIntArray(), this,
            )
            check()
            if (made <= 0) throw EngineError(reason("The engine gave nothing back."))
            return finish()
        }

        fun upscale(task: Upscale): String {
            File(job.out).parentFile?.mkdirs()
            close()
            set { it.copy(stage = Stage.DRAWING) }
            val picture = rgb(File(task.picture))
            val made = Native.upscale(task.model, task.backend, 4, 128, picture.bytes, picture.width, picture.height, this)
            check()
            if (made <= 0) throw EngineError(reason("The picture could not be made larger."))
            return finish()
        }

        private fun finish(): String {
            set { it.copy(stage = Stage.SAVING) }
            writer?.finish(file)
            writer = null
            val made = Made(
                job.id, file.name, job.video, width, height, count, if (job.video) job.fps else 0, sound, System.currentTimeMillis(),
                seconds(), job.model, job.family, job.wish, job.wish?.seed ?: -1,
            )
            File(job.out + ".json").writeText(json.encodeToString(Made.serializer(), made))
            return file.path
        }

        override fun onProgress(kind: Int, step: Int, steps: Int, seconds: Float) {
            when (kind) {
                1 -> if (now.stage == Stage.LOADING) set { it.copy(step = step, steps = steps) }
                2 -> set { it.copy(stage = if (job.upscale != null) Stage.DRAWING else Stage.DECODING, step = step, steps = steps) }
                else -> {
                    if (step == 0) { passes++; stepBegin = SystemClock.elapsedRealtime() }
                    val second = passes > 1 && job.secondSteps > 0
                    val took = if (step > 0) (SystemClock.elapsedRealtime() - stepBegin) / 1000.0 / step else 0.0
                    val last = steps in 1..step
                    set {
                        it.copy(
                            stage = if (last && (second || job.secondSteps == 0)) Stage.DECODING else if (second) Stage.REFINING else Stage.DRAWING,
                            step = if (last) 0 else step, steps = if (last) 0 else steps, stepSeconds = took,
                        )
                    }
                }
            }
        }

        override fun onPreview(step: Int, width: Int, height: Int, rgb: ByteArray) {
            val jpeg = ByteArrayOutputStream()
            bitmap(rgb, width, height).compress(Bitmap.CompressFormat.JPEG, 88, jpeg)
            if (jpeg.size() < 700_000) each { it.preview(job.id, jpeg.toByteArray()) }
        }

        override fun onSound(rate: Int, channels: Int, samples: FloatArray) = guard {
            if (job.video) {
                writer = VideoWriter(job.width, job.height, job.fps)
                writer?.sound(rate, channels, samples)
                sound = true
            }
        }

        override fun onFrame(index: Int, count: Int, width: Int, height: Int, rgb: ByteArray) = guard {
            if (now.stage != Stage.SAVING) set { it.copy(stage = Stage.SAVING, step = 0, steps = 0) }
            this.count = count
            this.width = width
            this.height = height
            if (job.video) {
                if (writer == null) writer = VideoWriter(width, height, job.fps)
                writer?.frame(rgb)
            } else if (index == 0) {
                file.outputStream().use { bitmap(rgb, width, height).compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            if (index == count / 2) {
                val picture = bitmap(rgb, width, height)
                val scale = minOf(1.0, 640.0 / maxOf(width, height))
                val small = Bitmap.createScaledBitmap(picture, maxOf(1, (width * scale).toInt()), maxOf(1, (height * scale).toInt()), true)
                File(job.out + ".jpg").outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            }
        }

        /** Errors must not travel through the C++ code; they are thrown again when it has returned. */
        private fun guard(block: () -> Unit) {
            if (error != null) return
            try { block() } catch (e: Throwable) { error = e; Native.cancel(handle) }
        }
    }

    /** The engine's own last error lines say more than any text here could. */
    private fun reason(text: String): String {
        val lines = Native.log(false).lines().filter { it.contains("ERROR") || it.contains("error", true) || it.contains("fail", true) }.takeLast(2)
        return if (lines.isEmpty()) text else text + " " + lines.joinToString(" ") { it.substringAfter(" - ").trim() }
    }

    private class Pixels(val bytes: ByteArray, val width: Int, val height: Int)

    private fun rgb(file: File): Pixels {
        val picture = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
            ?: throw EngineError("The picture ${file.name} could not be read.")
        val dots = IntArray(picture.width * picture.height)
        picture.getPixels(dots, 0, picture.width, 0, 0, picture.width, picture.height)
        val out = ByteArray(dots.size * 3)
        for (i in dots.indices) {
            out[i * 3] = (dots[i] shr 16).toByte()
            out[i * 3 + 1] = (dots[i] shr 8).toByte()
            out[i * 3 + 2] = dots[i].toByte()
        }
        return Pixels(out, picture.width, picture.height)
    }

    private fun bitmap(rgb: ByteArray, width: Int, height: Int): Bitmap {
        val dots = IntArray(width * height) { i ->
            (255 shl 24) or ((rgb[i * 3].toInt() and 255) shl 16) or ((rgb[i * 3 + 1].toInt() and 255) shl 8) or (rgb[i * 3 + 2].toInt() and 255)
        }
        return Bitmap.createBitmap(dots, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun show(job: JobState?) {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val text = when (job?.stage) {
            null, Stage.WAITING -> getString(R.string.engine_ready)
            Stage.LOADING -> getString(R.string.stage_loading)
            Stage.READING -> getString(R.string.stage_reading)
            Stage.DRAWING -> if (job.steps > 0) getString(R.string.stage_drawing_step, job.step, job.steps) else getString(R.string.stage_drawing)
            Stage.REFINING -> if (job.steps > 0) getString(R.string.stage_refining_step, job.step, job.steps) else getString(R.string.stage_refining)
            Stage.DECODING -> getString(R.string.stage_decoding)
            Stage.SAVING -> getString(R.string.stage_saving)
            Stage.DONE -> getString(R.string.stage_done)
            Stage.STOPPED -> getString(R.string.stage_stopped)
            Stage.FAILED -> getString(R.string.stage_failed)
        }
        val note = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_note).setContentTitle(job?.title ?: getString(R.string.app_name))
            .setContentText(text).setContentIntent(open).setOnlyAlertOnce(true).setOngoing(job?.over == false)
            .apply { if (job != null && !job.over) setProgress(job.steps, job.step, job.steps == 0) }
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(1, note)
    }

    private companion object {
        const val TAG = "hexposure"
        const val CHANNEL = "engine"
        const val READY = 3 * 60 * 1000L
    }
}

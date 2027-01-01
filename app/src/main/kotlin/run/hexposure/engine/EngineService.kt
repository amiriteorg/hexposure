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
import run.hexposure.core.Pace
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

    @Volatile private var ready = false
    @Volatile private var state = EngineState()
    /** The loaded model. Guarded by `gate`: a stop comes from another thread and must never reach a model that is being closed. */
    private var handle = 0L
    private val gate = Any()
    /** Whether the app is on the screen. When it isn't, a notification says that something is finished. */
    @Volatile private var watched = false
    private var lastStart = 0
    private val unseen by lazy { File(filesDir, "unseen.json") }
    private var loaded: List<String> = emptyList()
    private lateinit var wake: PowerManager.WakeLock
    private lateinit var heat: HeatGuard
    @Volatile private var run: Run? = null

    private val binder = object : IEngine.Stub() {
        override fun listen(listener: IEngineListener) = synchronized(this@EngineService) {
            watched = true
            listeners.register(listener)
            // What ended while nobody looked is told once, also when this process has started again since.
            if (state.now == null) seen()?.let { state = state.copy(now = it) }
            unseen.delete()
            notes.cancel(FINISHED)
            listener.changed(json.encodeToString(EngineState.serializer(), state))
        }

        override fun unlisten(listener: IEngineListener) {
            listeners.unregister(listener)
            watched = false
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
            main.post { halt(id, SystemClock.elapsedRealtime()) }
        }

        override fun rest() {
            work.post { if (state.now?.over != false) close() }
        }

        override fun log(): String = broken ?: if (ready) Native.log(false) else "The engine is still starting."
    }

    override fun onCreate() {
        super.onCreate()
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hexposure:engine").apply { setReferenceCounted(false) }
        notes.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_engine), NotificationManager.IMPORTANCE_LOW))
        notes.createNotificationChannel(NotificationChannel(CHANNEL_FINISHED, getString(R.string.channel_finished), NotificationManager.IMPORTANCE_DEFAULT))
        heat = HeatGuard(this, ::warmth) { state.now?.takeIf { !it.over }?.run { "$stage $step/$steps" } ?: "nothing" }
        thread.start()
        work = Handler(thread.looper)
        work.post {
            try {
                val folder = applicationInfo.nativeLibraryDir
                // The driver looks for its programs here. It reads this only once, so it comes before everything else.
                Os.setenv("ADSP_LIBRARY_PATH", "$folder;/vendor/lib/rfsa/adsp;/vendor/dsp/cdsp;/vendor/dsp", true)
                System.loadLibrary("hexposure")
                // At rest until there is work: otherwise the AI processor would run at its highest clock from the first video until the app is closed.
                Native.start(Native.bytes(listOf("ADSP_LIBRARY_PATH=$folder;/vendor/lib/rfsa/adsp;/vendor/dsp/cdsp;/vendor/dsp", "GGML_HEXAGON_POWER=0", "GGML_HEXAGON_PROFILE=4")))
                ready = true
                val (devices, version) = Native.devices() to Native.version()
                tell { it.copy(devices = devices, version = version) }
            } catch (e: Throwable) {
                Log.e(TAG, "engine", e)
                broken = "The engine could not start: ${e.message}"
            }
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        lastStart = id
        val note = note(state.now?.takeIf { !it.over })
        if (Build.VERSION.SDK_INT >= 34) startForeground(WORKING, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(WORKING, note)
        work.post(::next)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // Nothing may run any more that holds the AI processor, so the whole process goes.
        Process.killProcess(Process.myPid())
    }

    private fun waiting() = synchronized(queue) { queue.map { JobState(it.id, it.title, it.video, Stage.WAITING, family = it.family, expected = it.expected) } }

    /** Sent inside the lock, so that an older state can't arrive after a newer one. The calls don't wait for the app. */
    private fun tell(change: (EngineState) -> EngineState) = synchronized(this) {
        state = change(state)
        val text = json.encodeToString(EngineState.serializer(), state)
        each { it.changed(text) }
    }

    private fun seen(): JobState? = try { json.decodeFromString(JobState.serializer(), unseen.readText()) } catch (_: Exception) { null }

    /** The engine forgets a signal that comes before it begins to draw, and looks for it only between steps. So it is asked until it has ended. */
    private fun halt(id: String, since: Long) {
        if (!stop.get() || state.now?.id != id || state.now?.over != false) return
        // While it waits for the phone to cool, going on to the end of the step would only make more heat.
        if (state.now?.resting == true) return quit { it.copy(stage = Stage.STOPPED, resting = false) }
        synchronized(gate) { if (handle != 0L) Native.cancel(handle) }
        if (SystemClock.elapsedRealtime() - since < STUCK) { main.postDelayed({ halt(id, since) }, 300); return }
        // It hangs. Ending the process is the only way.
        quit { it.copy(stage = Stage.STOPPED) }
    }

    /** Ends the whole process, which also ends all work of the AI processor at once. The app is told first that this was wanted. */
    private fun quit(change: (JobState) -> JobState) {
        tell { it.copy(now = it.now?.let(change), waiting = emptyList()) }
        main.postDelayed({ Process.killProcess(Process.myPid()) }, 500)
    }

    /** From the heat guard, every few seconds while there is work. */
    private fun warmth(pace: Pace, degrees: Double?) {
        if (pace == Pace.STOP) {
            val now = state.now?.takeIf { !it.over } ?: return
            heat.last("too hot, the engine ends itself")
            val text = getString(R.string.too_hot)
            try { unseen.writeText(json.encodeToString(JobState.serializer(), now.copy(stage = Stage.FAILED, error = text))) } catch (e: Exception) { Log.e(TAG, "unseen", e) }
            return quit { it.copy(stage = Stage.FAILED, error = text, resting = false) }
        }
        run?.warm(pace == Pace.PAUSE, degrees)
    }

    private fun each(call: (IEngineListener) -> Unit) = synchronized(listeners) {
        repeat(listeners.beginBroadcast()) { i -> try { call(listeners.getBroadcastItem(i)) } catch (_: Exception) {} }
        listeners.finishBroadcast()
    }

    private val leave = Runnable {
        if (state.now?.over != false && synchronized(queue) { queue.isEmpty() }) {
            work.post {
                close()
                main.post {
                    // A new job may have come meanwhile; then its start has a higher number and the service stays.
                    if (state.now?.over != false && synchronized(queue) { queue.isEmpty() } && stopSelfResult(lastStart)) stopForeground(STOP_FOREGROUND_REMOVE)
                }
            }
        }
    }

    private fun next() {
        val job = synchronized(queue) { queue.removeFirstOrNull() } ?: return
        main.removeCallbacks(leave)
        stop.set(false)
        wake.acquire(6 * 60 * 60 * 1000L)
        val run = Run(job)
        this.run = run
        tell { it.copy(now = run.now, waiting = waiting()) }
        try {
            broken?.let { throw EngineError(it) }
            Native.log(true)
            heat.begin()
            // The last video may have left the phone hot.
            while (heat.pace <= Pace.PAUSE) { Thread.sleep(500); if (stop.get()) throw Stopped() }
            val result = if (job.upscale != null) run.upscale(job.upscale) else run.make()
            run.end(Stage.DONE, result = result)
        } catch (e: Stopped) {
            run.end(Stage.STOPPED)
        } catch (e: Throwable) {
            Log.e(TAG, "job", e)
            run.end(if (stop.get()) Stage.STOPPED else Stage.FAILED, error = e.message ?: e.javaClass.simpleName)
        } finally {
            this.run = null
            heat.end()
            wake.release()
        }
        finished(job, run.now)
        // The model stays ready for a while: the next picture then starts at once.
        if (synchronized(queue) { queue.isEmpty() }) main.postDelayed(leave, READY) else work.post(::next)
    }

    private fun close() {
        val old = synchronized(gate) { handle.also { handle = 0 } }
        if (old != 0L) Native.close(old)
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
        private var sound: Sound? = null
        private var count = 0
        private var error: Throwable? = null
        private var width = 0
        private var height = 0
        private val file = File(job.out + if (job.video) ".mp4" else ".png")

        private fun seconds() = (SystemClock.elapsedRealtime() - begin) / 1000.0

        private fun set(change: (JobState) -> JobState) = put { change(it).copy(seconds = seconds(), rested = rested()) }

        /** The heat guard calls this from a thread of its own. */
        private fun put(change: (JobState) -> JobState) = synchronized(this) {
            val before = now
            now = change(now)
            tell { it.copy(now = now) }
            if (!now.over && (before.stage != now.stage || before.step != now.step || before.resting != now.resting)) notes.notify(WORKING, note(now))
        }

        private var restBegin = 0L
        private var restSum = 0L
        private fun rested() = (restSum + if (restBegin > 0) SystemClock.elapsedRealtime() - restBegin else 0) / 1000.0

        fun warm(resting: Boolean, degrees: Double?) = synchronized(this) {
            if (now.over || resting == now.resting && (!resting || degrees?.toInt() == now.degrees?.toInt())) return
            val time = SystemClock.elapsedRealtime()
            if (resting && restBegin == 0L) restBegin = time
            if (!resting && restBegin > 0) { restSum += time - restBegin; stepBegin += time - restBegin; restBegin = 0 }
            // Without new seconds, because the clock on the screen counts from the last step.
            put { it.copy(resting = resting, degrees = degrees) }
        }

        fun end(stage: Stage, result: String? = null, error: String? = null) {
            writer?.let { if (stage != Stage.DONE) it.drop() }
            if (stage != Stage.DONE) file.delete()
            set { it.copy(stage = stage, result = result, error = error, resting = false) }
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
                val opened = Native.open(Native.bytes(job.open), this)
                synchronized(gate) { handle = opened }
                check()
                if (opened == 0L) throw EngineError(reason("The model could not be opened."))
                loaded = files
                tell { it.copy(loaded = job.family) }
            }
            set { it.copy(stage = Stage.READING) }
            val pictures = job.pictures.map { it.role to rgb(File(it.path)) }
            check()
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
                job.id, file.name, job.video, width, height, count, if (job.video) job.fps else 0, sound != null, System.currentTimeMillis(),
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
            // All calls to the app that it hasn't read yet share about half a megabyte.
            if (jpeg.size() < 300_000) each { it.preview(job.id, jpeg.toByteArray()) }
        }

        override fun onSound(rate: Int, channels: Int, samples: FloatArray) = guard {
            if (job.video && samples.isNotEmpty()) sound = Sound(rate, channels, samples)
        }

        override fun onFrame(index: Int, count: Int, width: Int, height: Int, rgb: ByteArray) = guard {
            if (now.stage != Stage.SAVING) set { it.copy(stage = Stage.SAVING, step = 0, steps = 0) }
            this.count = count
            this.width = width
            this.height = height
            if (job.video) {
                // The engine may round the size, so the first frame decides it.
                val film = writer ?: VideoWriter(width, height, job.fps).also { film ->
                    writer = film
                    sound?.let { film.sound(it.rate, it.channels, it.samples) }
                }
                film.frame(rgb)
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
            try { block() } catch (e: Throwable) { error = e; synchronized(gate) { if (handle != 0L) Native.cancel(handle) } }
        }
    }

    /** The engine's own last error lines say more than any text here could. */
    private fun reason(text: String): String {
        val lines = Native.log(false).lines().filter { it.contains("ERROR") || it.contains("error", true) || it.contains("fail", true) }.takeLast(2)
        return if (lines.isEmpty()) text else text + " " + lines.joinToString(" ") { it.substringAfter(" - ").trim() }
    }

    private class Sound(val rate: Int, val channels: Int, val samples: FloatArray)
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

    private val notes by lazy { getSystemService(NotificationManager::class.java) }

    private fun finished(job: Job, now: JobState) {
        // The model stays in memory for a few minutes, in case another one is wanted.
        notes.notify(WORKING, note(null))
        if (watched || now.stage == Stage.STOPPED) return
        try { unseen.writeText(json.encodeToString(JobState.serializer(), now)) } catch (e: Exception) { Log.e(TAG, "unseen", e) }
        val done = now.stage == Stage.DONE
        val picture = if (done) BitmapFactory.decodeFile(job.out + ".jpg") else null
        val title = getString(if (!done) R.string.stage_failed else if (job.video) R.string.video_ready else R.string.picture_ready)
        notes.notify(
            FINISHED,
            Notification.Builder(this, CHANNEL_FINISHED).setSmallIcon(R.drawable.ic_note).setContentTitle(title)
                .setContentText(if (done) job.title else now.error).setContentIntent(open()).setAutoCancel(true)
                .apply { if (picture != null) setLargeIcon(picture).setStyle(Notification.BigPictureStyle().bigPicture(picture).bigLargeIcon(null as Bitmap?)) }.build(),
        )
    }

    private fun open() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    private fun note(job: JobState?): Notification {
        val text = if (job?.resting == true) getString(R.string.resting) else when (job?.stage) {
            null, Stage.WAITING -> getString(R.string.engine_ready)
            Stage.LOADING -> getString(R.string.stage_loading)
            Stage.READING -> getString(R.string.stage_reading)
            Stage.DRAWING -> if (job.steps > 0) getString(R.string.stage_drawing_step, minOf(job.step + 1, job.steps), job.steps) else getString(R.string.stage_drawing)
            Stage.REFINING -> if (job.steps > 0) getString(R.string.stage_refining_step, minOf(job.step + 1, job.steps), job.steps) else getString(R.string.stage_refining)
            Stage.DECODING -> getString(R.string.stage_decoding)
            Stage.SAVING -> getString(R.string.stage_saving)
            Stage.DONE -> getString(R.string.stage_done)
            Stage.STOPPED -> getString(R.string.stage_stopped)
            Stage.FAILED -> getString(R.string.stage_failed)
        }
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_note).setContentTitle(job?.title ?: getString(R.string.app_name))
            .setContentText(text).setContentIntent(open()).setOnlyAlertOnce(true).setOngoing(job?.over == false)
            .apply { if (job != null && !job.over) setProgress(job.steps, job.step, job.steps == 0) }
            .build()
    }

    private companion object {
        const val TAG = "hexposure"
        const val CHANNEL = "engine"
        const val CHANNEL_FINISHED = "finished"
        const val WORKING = 1
        const val FINISHED = 3
        /** One step of a large video can take a few minutes. */
        const val STUCK = 4 * 60 * 1000L
        const val READY = 3 * 60 * 1000L
    }
}

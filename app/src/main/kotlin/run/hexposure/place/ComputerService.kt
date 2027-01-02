package run.hexposure.place

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import run.hexposure.App
import run.hexposure.data.Notes
import run.hexposure.engine.JobState

/** Keeps the line to a computer open while it makes something for this phone, so that the result arrives even with a dark screen. */
class ComputerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val app get() = application as App
    private lateinit var wake: PowerManager.WakeLock
    private var watching: Job? = null
    private var last = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notes.prepare(this)
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hexposure:computer").apply { setReferenceCounted(false) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        last = id
        val note = note()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(NOTE, note)
        wake.acquire(LONGEST)
        val end = System.currentTimeMillis() + LONGEST
        watching?.cancel()
        watching = scope.launch {
            do {
                getSystemService(NotificationManager::class.java).notify(NOTE, note())
                delay(1000)
            } while (app.computers.value.any { it.busy } && System.currentTimeMillis() < end)
            // The computer goes on by itself. What it makes arrives when the app is opened.
            app.computers.value.forEach { if (!it.watched) it.hangUp() }
            if (stopSelfResult(last)) stopForeground(STOP_FOREGROUND_REMOVE)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        wake.release()
        super.onDestroy()
    }

    private var news: JobState? = null
    private var heard = 0L

    private fun note(): Notification {
        val computer = app.computers.value.firstOrNull { it.busy }
        val job = computer?.state?.value?.now
        if (job != news) { news = job; heard = SystemClock.elapsedRealtime() }
        return Notes.working(this, job, computer?.name, (SystemClock.elapsedRealtime() - heard) / 1000.0)
    }

    private companion object {
        const val NOTE = 4
        const val LONGEST = 3 * 60 * 60 * 1000L
    }
}

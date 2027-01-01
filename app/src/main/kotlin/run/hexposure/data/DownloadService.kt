package run.hexposure.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import run.hexposure.App
import run.hexposure.MainActivity
import run.hexposure.R
import run.hexposure.core.Downloader

/** Keeps downloads alive while the app is closed, and shows how far they are. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val downloads get() = (application as App).downloads
    private lateinit var wake: PowerManager.WakeLock
    private lateinit var wifi: WifiManager.WifiLock
    private var watching: Job? = null
    private var lastStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_downloads), NotificationManager.IMPORTANCE_LOW))
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hexposure:download").apply { setReferenceCounted(false) }
        // Without this some phones slow their Wi-Fi down when the screen is dark.
        wifi = getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "hexposure:download").apply { setReferenceCounted(false) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        lastStart = id
        val note = note()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(NOTE, note)
        wake.acquire(12 * 60 * 60 * 1000L)
        wifi.acquire()
        downloads.work { scope.launch { stop() } }
        if (watching?.isActive != true) watching = scope.launch {
            while (downloads.items.value.any { it.waits }) {
                getSystemService(NotificationManager::class.java).notify(NOTE, note())
                delay(1000)
            }
            stop()
        }
        return START_NOT_STICKY
    }

    /** A start that is still on its way has a higher number, and then the service stays. */
    private fun stop() {
        if (downloads.working || downloads.items.value.any { it.waits }) return
        if (stopSelfResult(lastStart)) stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        scope.cancel()
        wake.release()
        wifi.release()
        super.onDestroy()
    }

    private fun note(): Notification {
        val all = downloads.items.value.filter { it.waits }
        val now = all.firstOrNull { it.progress != Progress.WAITING } ?: all.firstOrNull()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_note).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setContentTitle(now?.item?.title ?: getString(R.string.channel_downloads))
            .apply {
                if (now != null && now.size > 0) {
                    setProgress(1000, (now.bytes * 1000 / now.size).toInt(), false)
                    val left = all.sumOf { it.size - it.bytes }
                    setContentText(getString(R.string.download_left, Downloader.bytes(left), Downloader.bytes(now.speed)))
                }
            }.build()
    }

    private companion object {
        const val CHANNEL = "downloads"
        const val NOTE = 2
    }
}

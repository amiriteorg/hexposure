package run.hexposure.engine

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.util.Log
import run.hexposure.core.Heat
import run.hexposure.core.Pace
import run.hexposure.core.Warmth
import java.io.File
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/**
 * Looks every few seconds how hot the phone is while the engine works, and slows the engine down, lets it wait or ends it. It has a thread
 * of its own, so that nothing else can hold it up. What it sees goes into a file, which outlives the engine: after a crash it tells why.
 */
class HeatGuard(private val context: Context, private val changed: (Pace, Double?) -> Unit, private val doing: () -> String) {
    private val thread = HandlerThread("heat").apply { start() }
    private val handler = Handler(thread.looper)
    private val power = context.getSystemService(PowerManager::class.java)
    private val memory = context.getSystemService(ActivityManager::class.java)
    private val heat = Heat()
    private val file = File(context.filesDir, FILE)
    private var working = false
    private var written = 0L
    private var line = ""

    @Volatile var pace = Pace.FAST
        private set

    private val look = object : Runnable {
        override fun run() {
            look()
            if (working) handler.postDelayed(this, EVERY)
        }
    }

    /** Work begins. Comes back when the first look is done, so a hot phone doesn't start. */
    fun begin() {
        val ready = java.util.concurrent.CountDownLatch(1)
        handler.post { working = true; handler.removeCallbacks(look); note("begins"); look.run(); ready.countDown() }
        ready.await(5, java.util.concurrent.TimeUnit.SECONDS)
    }

    fun end() {
        handler.post { working = false; handler.removeCallbacks(look); note("ends"); save() }
    }

    private fun look() {
        val now = read()
        val before = pace
        pace = heat.next(now)
        val text = "battery ${now.battery ?: "?"} °C, system ${now.status}, forecast ${now.headroom?.let { "%.2f".format(it) } ?: "?"}, pace $pace, " +
            "free ${free()} MB, ${doing()}"
        val time = System.currentTimeMillis()
        if (pace != before || time - written > 15_000) { note(text); save(); written = time }
        try {
            if (pace.power > 0) Native.power(pace.power)
            Native.pause(pace <= Pace.PAUSE)
        } catch (e: UnsatisfiedLinkError) { Log.e(TAG, "pace", e) }
        changed(pace, now.battery)
    }

    private fun read(): Warmth {
        // Android keeps the last message about the battery, and it is renewed whenever the temperature changes.
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val forecast = power.getThermalHeadroom(10)
        return Warmth(if (battery > 0) battery / 10.0 else null, power.currentThermalStatus, if (forecast.isNaN() || forecast <= 0f) null else forecast.toDouble())
    }

    private fun free() = ActivityManager.MemoryInfo().also { memory.getMemoryInfo(it) }.availMem / 1_000_000

    private fun note(text: String) {
        if (text == line) return
        line = text
        try {
            if (file.length() > 200_000) file.writeText(file.readText().takeLast(100_000).substringAfter('\n'))
            file.appendText("${LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS)}  $text\n")
        } catch (e: Exception) { Log.e(TAG, "heat", e) }
    }

    /** The engine's own report is only in its memory, so without this it would be lost with the engine. */
    private fun save() {
        try { File(context.filesDir, LOG).writeText(Native.log(false)) } catch (e: Throwable) { Log.e(TAG, "log", e) }
    }

    /** The phone is too hot to go on. */
    fun last(text: String) { note(text); save() }

    companion object {
        const val FILE = "heat.txt"
        const val LOG = "engine.txt"
        private const val TAG = "hexposure"
        private const val EVERY = 3000L
    }
}

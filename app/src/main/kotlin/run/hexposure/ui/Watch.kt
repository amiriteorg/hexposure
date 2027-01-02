package run.hexposure.ui

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlinx.coroutines.flow.first
import run.hexposure.core.Countdown
import run.hexposure.core.Follow
import run.hexposure.core.Leg
import run.hexposure.core.Meter
import run.hexposure.core.Point
import run.hexposure.core.Progress
import run.hexposure.core.Tempo
import run.hexposure.data.Settings
import run.hexposure.engine.EngineState
import run.hexposure.engine.JobState
import run.hexposure.engine.Stage
import run.hexposure.place.Computer
import run.hexposure.place.Place

/**
 * Follows the work of one place for the mark: how far it is, and how long it will still take. It hears what the place says, and the screen
 * asks it for every frame. What it shows only ever goes forward, whatever the news is.
 */
class Watch(private val place: Place, private val settings: Settings, private val twice: (String) -> Boolean) {
    enum class Phase { IDLE, WORKING, CLOSING, BACK, FAILED }

    var phase by mutableStateOf(Phase.IDLE)
        private set
    /** How much of the mark is cut. */
    var part by mutableFloatStateOf(0f)
        private set
    /** From the button, 0, to the mark alone, 1. */
    var work by mutableFloatStateOf(0f)
        private set
    var press by mutableFloatStateOf(0f)
        private set
    var fail by mutableFloatStateOf(0f)
        private set
    var dim by mutableFloatStateOf(0f)
        private set
    /** What is left, as a number and its unit. Null while nothing sensible can be said. */
    var count by mutableStateOf<Pair<Int, String>?>(null)
        private set
    var down by mutableStateOf(false)
    /** Called when the line has closed, and when it turns red. */
    var felt: (Boolean) -> Unit = {}

    /** Under which name the times of a job are kept. */
    val orders = HashMap<String, String>()
    private val follow = Follow()
    private val countdown = Countdown()
    /** What the mark stands for. */
    var job by mutableStateOf<JobState?>(null)
        private set
    private var stopped: String? = null
    private var id: String? = null
    private var key = ""
    private var progress: Progress? = null
    private var meter: Meter? = null
    private var point = Point(Leg.BEFORE)
    /** When the job began, and when the last news came. Waiting for the phone to cool down moves both. */
    private var began = 0.0
    private var heard = 0.0
    private var hold = 0.0
    private var late = 0.0
    /** How much of a video has reached the computer, from 0 to 1, or null when nothing has to. */
    private var sending: Double? = null
    /** Nobody has an idea how long it takes. The first step tells. */
    private var blind = false
    /** What was made last, because its model is probably still in memory. */
    private var last: Pair<String, Double>? = null

    private fun clock() = SystemClock.elapsedRealtime() / 1000.0
    private val running: JobState? get() = job?.takeIf { !it.over }

    /** Something moves, or may move soon. */
    val busy: Boolean get() = phase != Phase.IDLE || work > 0f || press > 0f || down || running != null

    fun hear(state: EngineState) {
        // Somebody stopped this one. It may need a while to end, but nobody waits for it any more, only for the one behind it.
        val next = state.now?.takeIf { it.id != stopped || it.over } ?: state.waiting.firstOrNull { it.id != stopped }
        job = next
        if (next == null) { if (phase == Phase.WORKING) phase = Phase.BACK; return }
        if (!next.over) {
            if (next.id == id && phase == Phase.WORKING) news(next)
            else if (phase == Phase.IDLE || phase == Phase.FAILED) begin(next)
            // The one before is over, and this one follows at once. The line closes first.
            else if (phase == Phase.WORKING) phase = Phase.CLOSING
            return
        }
        if (next.id != id || phase != Phase.WORKING) return
        when (next.stage) {
            Stage.DONE -> {
                learn()
                last = next.family to clock()
                phase = Phase.CLOSING
            }
            Stage.FAILED -> { phase = Phase.FAILED; hold = 0.0; felt(false) }
            else -> phase = Phase.BACK
        }
    }

    /** The mark runs back at once, and not only when the work has really ended. */
    fun stop() {
        stopped = id
        job = null
        phase = Phase.BACK
    }

    private fun begin(next: JobState) {
        id = next.id
        key = orders[next.id].orEmpty()
        hold = 0.0
        follow.begin()
        phase = Phase.WORKING
        time(next)
        news(next)
    }

    /** Begins to count. While something is still on its way to the computer, nobody knows yet how long the work itself takes. */
    private fun time(next: JobState) {
        val so = next.seconds - next.rested
        began = clock() - so
        heard = clock()
        point = Point(Leg.BEFORE)
        late = 0.0
        val size = next.expected / (settings.times.factor(key) ?: 1.0)
        val cold = last.let { it == null || it.first != next.family || clock() - it.second > 480 }
        val known = settings.tempos[key]?.sized(size)
        progress = Progress(known ?: Tempo.guess(next.expected, if (next.steps > 0) next.steps else 8, twice(next.family)), cold)
        // Somebody who comes late can't say how long the beginning took.
        meter = if (key.isNotEmpty() && so < 3) Meter(cold, size) else null
        sending = if (next.stage == Stage.SENDING) next.step / 100.0 else null
        blind = known == null && next.expected <= 0
        countdown.begin()
        count = null
    }

    private fun news(next: JobState) {
        if (sending != null) {
            if (next.stage != Stage.SENDING) time(next) else { sending = next.step / 100.0; return }
        }
        val leg = when (next.stage) {
            Stage.DRAWING -> Leg.DRAW
            Stage.REFINING -> Leg.REFINE
            Stage.DECODING, Stage.SAVING, Stage.FETCHING -> Leg.AFTER
            else -> Leg.BEFORE
        }
        // Loading something for the next part belongs to the part that is going on.
        if (leg < point.leg) return
        val drawing = leg == Leg.DRAW || leg == Leg.REFINE
        val (step, steps) = if (drawing) next.step to next.steps else 0 to 0
        if (leg == point.leg && step <= point.step) { if (drawing && steps != point.steps) point = point.copy(steps = steps); return }
        meter?.hear(leg, step, clock() - began)
        point = Point(leg, step, steps)
        heard = clock()
    }

    private fun learn() {
        val tempo = meter?.end(clock() - began) ?: return
        settings.tempos = settings.tempos.let { it + (key to tempo.mixed(it[key])) }
    }

    /** Moves everything by the time since the last frame. */
    fun frame(seconds: Double, calm: Boolean = false) {
        fun near(now: Float, to: Float, time: Double) = (now + (to - now) * (1 - exp(-seconds / if (calm) 0.001 else time))).toFloat().let { if (kotlin.math.abs(it - to) < 0.004f) to else it }
        press = near(press, if (down) 1f else 0f, 0.04)
        when (phase) {
            Phase.WORKING -> {
                val away = (place as? Computer)?.reach?.value == Computer.Reach.AWAY
                work = near(work, 1f, 0.07)
                dim = near(dim, if (away) 1f else 0f, 0.2)
                val resting = job?.resting == true
                if (resting) { began += seconds; heard += seconds }
                val all = progress ?: return
                val sent = sending
                follow.on(seconds, if (away || resting) follow.part else if (sent != null) sent * SENDING else all.part(point.copy(since = clock() - heard), clock() - began))
                // It takes longer than it ever did. A "1" that stands still would be no help.
                late = if (all.left < 2) late + seconds else 0.0
                if (!away) count = if (resting || sent != null || late > 2.5 || blind && point.step == 0) null else countdown.show(all.left)
            }
            Phase.CLOSING -> {
                work = near(work, 1f, 0.07)
                dim = near(dim, 0f, 0.05)
                if (follow.close(seconds)) {
                    hold += seconds
                    if (hold > 0.16) { hold = 0.0; felt(true); phase = if (running != null) Phase.BACK else Phase.IDLE }
                }
            }
            Phase.BACK -> if (follow.back(seconds)) { val next = running; if (next != null && next.id != id) begin(next) else phase = Phase.IDLE }
            Phase.FAILED -> {
                hold += seconds
                if (hold < 1.1) { work = near(work, 1f, 0.07); fail = near(fail, 1f, 0.08) } else work = near(work, 0f, 0.08)
            }
            Phase.IDLE -> work = near(work, 0f, 0.08)
        }
        if (work == 0f) { fail = 0f; dim = 0f; if (phase == Phase.IDLE || phase == Phase.FAILED) { follow.begin(); phase = Phase.IDLE } }
        part = follow.part.toFloat()
    }

    /** How long the next frame can wait. A long job moves so slowly that more frames would only cost power. */
    fun pause(dots: Float): Long {
        if (phase != Phase.WORKING || work < 1f || down || press > 0f || dim > 0f && dim < 1f) return 0
        return min(0.25, 0.4 / (follow.speed * dots).coerceAtLeast(0.1)).let { if (it < 0.02) 0 else (it * 1000).toLong() }
    }

    private companion object {
        /** How much of the mark is for the way to the computer. */
        const val SENDING = 0.04
    }
}

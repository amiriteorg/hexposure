package run.hexposure.core

import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/** What every job goes through, in this order: getting ready, drawing, drawing again in a larger size, and putting it together. */
enum class Leg { BEFORE, DRAW, REFINE, AFTER }

/**
 * How many seconds each part of a job usually takes. It is learned from the last run, step by step, so that the progress moves evenly:
 * the first step is often slower, and the steps of a second pass take much longer than those of the first.
 */
@Serializable
data class Tempo(
    /** Getting ready when the model is still in memory, and when it has to be read first. */
    val warm: Double, val cold: Double,
    /** Each step, and last what comes after them, such as making room for the next model. */
    val draw: List<Double>, val refine: List<Double>,
    val after: Double,
    /** What the plan expected at the time, without what was learned. A longer video is drawn in proportion. */
    val size: Double = 0.0,
) {
    /** The same work in another size. Getting ready takes as long as before. */
    fun sized(next: Double): Tempo {
        if (size <= 0 || next <= 0) return this
        val by = (next / size).coerceIn(0.05, 20.0)
        return copy(draw = draw.map { it * by }, refine = refine.map { it * by }, after = after * by, size = next)
    }

    /** What is new counts half, so that one strange run doesn't change much. */
    fun mixed(old: Tempo?): Tempo {
        if (old == null) return this
        fun half(a: Double, b: Double) = if (a <= 0) b else if (b <= 0) a else (a + b) / 2
        fun half(a: List<Double>, b: List<Double>) = if (a.size == b.size) a.zip(b) { x, y -> (x + y) / 2 } else a
        val same = old.sized(size)
        return Tempo(half(warm, same.warm), half(cold, same.cold), half(draw, same.draw), half(refine, same.refine), (after + same.after) / 2, size)
    }

    companion object {
        /** Before anything is learned. `seconds` is what the plan expects for all of it. */
        fun guess(seconds: Double, steps: Int, twice: Boolean): Tempo {
            val all = if (seconds > 0) seconds else 60.0
            val before = min(all * 0.15, 12.0)
            val drawing = all * if (twice) 0.45 else 0.75
            val n = max(1, steps)
            return Tempo(before, before, List(n) { drawing / n } + 0.0, if (twice) List(3) { all * 0.1 } + 0.0 else emptyList(), all * 0.1)
        }
    }
}

/** Where a job is, in the terms of its tempo. `step` counts the finished steps of this part, and `since` the seconds after the last news. */
data class Point(val leg: Leg, val step: Int = 0, val steps: Int = 0, val since: Double = 0.0)

/**
 * How far one job is, and how long it will still take. It starts with the usual times and then goes by what really happens: when the steps take
 * twice as long as usual, everything that is still to come is expected to do so too. What is done stays done, so the part never falls.
 */
class Progress(private val tempo: Tempo, private val cold: Boolean) {
    private val before = (if (cold) tempo.cold.takeIf { it > 0 } ?: (tempo.warm + 6) else tempo.warm.takeIf { it > 0 } ?: 1.5).coerceAtLeast(0.3)
    private val after = tempo.after.coerceAtLeast(0.2)
    private val drawing = tempo.draw.sum()
    private var refining = tempo.refine.sum()
    private var leg = Leg.BEFORE
    private var step = 0
    /** When the last step ended, and how long the finished steps took and usually take. */
    private var mark = 0.0
    private var real = 0.0
    private var usual = 0.0
    private var best = 0.0

    /** What is still to come, in seconds. */
    var left = before + drawing + refining + after
        private set

    /** From 0 to 1, without ever reaching 1: only the finished result does that. `gone` is how long the job has been worked on. */
    fun part(at: Point, gone: Double): Double {
        // Nobody knew of a second pass. It gets as much time as the first one had.
        if (at.leg == Leg.REFINE && refining == 0.0) refining = drawing
        if (at.leg > leg) {
            val late = leg == Leg.BEFORE && at.step > 1
            leg = at.leg
            step = at.step
            mark = gone - at.since
            // Somebody who comes late never saw the first steps, but knows how long all of them took.
            if (late && mark > before) { real = mark - before; usual = (if (leg == Leg.REFINE) drawing else 0.0) + (0 until step).sumOf { one(it, at.steps) } }
        } else if (at.leg == leg && at.step > step) {
            val news = gone - at.since
            real += news - mark
            usual += (step until at.step).sumOf { one(it, at.steps) }
            mark = news
            step = at.step
        }
        val here = if (at.leg < leg) Point(leg, step, at.steps, gone - mark) else at
        val pace = if (usual > 0) (real / usual).coerceIn(0.1, 40.0) else 1.0
        left = when (leg) {
            Leg.BEFORE -> before * (1 - soft(here.since / before)) + drawing + refining + after
            Leg.DRAW -> steps(drawing, pace, here) + (refining + after) * pace
            Leg.REFINE -> steps(refining, pace, here) + after * pace
            Leg.AFTER -> after * pace * (1 - soft(here.since / (after * pace)))
        }
        best = max(best, (gone / (gone + left)).coerceIn(0.0, MOST))
        return best
    }

    /** How long one step usually takes. The last entry is what comes after the steps. */
    private fun one(i: Int, steps: Int): Double {
        val (usual, sum) = if (leg == Leg.REFINE) tempo.refine to refining else tempo.draw to drawing
        val n = if (steps > 0) steps else max(1, usual.size - 1)
        return if (usual.size == n + 1) usual[i] else if (i < n) sum / n else 0.0
    }

    private fun steps(sum: Double, pace: Double, at: Point): Double {
        val n = if (at.steps > 0) at.steps else max(1, (if (leg == Leg.REFINE) tempo.refine else tempo.draw).size - 1)
        val done = min(at.step, n)
        val now = one(done, at.steps) * pace
        // A step that takes much longer than it should says something about the next ones as well.
        val slow = if (done < n && now > 0) max(1.0, at.since / now / 1.5) else 1.0
        return max(0.0, sum - (0..done).sumOf { one(it, at.steps) }) * pace * slow + if (now > 0) now * (1 - soft(at.since / now)) else 0.0
    }

    companion object {
        const val MOST = 0.985

        /** Runs with the clock at first, and slows down when something takes longer than usual. */
        fun soft(part: Double): Double = if (part < 0.8) max(0.0, part) else 0.8 + 0.18 * (1 - exp(-(part - 0.8) / 0.18))
    }
}

/** Listens to a job and writes down how long its parts take. */
class Meter(private val cold: Boolean, private val size: Double) {
    private val times = Leg.entries.associateWith { ArrayList<Double>() }
    private var leg = Leg.BEFORE
    private var step = 0
    private var last = 0.0

    /** `at` counts the seconds of work since the job began. */
    fun hear(next: Leg, done: Int, at: Double) {
        if (next < leg || next == leg && done <= step) return
        val gone = max(0.0, at - last)
        if (next > leg) {
            close(gone)
            leg = next
            repeat(done) { times.getValue(leg) += 0.0 }
        } else {
            // News can be skipped when much happens at once. Then the steps between share the time.
            repeat(done - step) { times.getValue(leg) += gone / (done - step) }
        }
        step = done
        last = at
    }

    private fun close(gone: Double) { times.getValue(leg) += gone }

    fun end(at: Double): Tempo? {
        if (times.getValue(Leg.DRAW).isEmpty() && leg != Leg.DRAW) return null
        close(max(0.0, at - last))
        val (before, draw, refine, after) = Leg.entries.map { times.getValue(it).toList() }
        return Tempo(if (cold) 0.0 else before.sum(), if (cold) before.sum() else 0.0, draw, refine, after.sum(), size)
    }
}

/** What the mark shows. It follows the work on a soft spring: it speeds up and slows down, and only ever goes forward. */
class Follow {
    var part = 0.0
        private set
    /** In parts of the line per second. */
    var speed = 0.0
        private set

    fun begin() { part = 0.0; speed = 0.0 }

    fun on(seconds: Double, to: Double) {
        val want = ((to - part) / 0.32).coerceIn(0.0, 0.9)
        speed += (want - speed) * (1 - exp(-seconds / 0.12))
        part = min(Progress.MOST, part + speed * seconds)
    }

    /** The result is here: the line closes. True when it has. */
    fun close(seconds: Double): Boolean {
        part = min(1.0, part + max(0.9 * seconds, (1 - part) * (1 - exp(-seconds / 0.09))))
        return part >= 1
    }

    /** Somebody stopped it: the line runs back to where it began. */
    fun back(seconds: Double): Boolean {
        part = max(0.0, part - 3.2 * seconds)
        return part <= 0
    }
}

/** The time that is left, as a number that falls. It only rises when the work turns out to be much slower than it looked. */
class Countdown {
    private var shown = Double.MAX_VALUE

    fun begin() { shown = Double.MAX_VALUE }

    /** Whole seconds, and whole minutes while there are more than 99 seconds. */
    fun show(left: Double): Pair<Int, String> {
        if (left < shown || left > shown * 1.4 + 6) shown = max(1.0, left)
        val seconds = ceil(shown).toInt()
        return if (seconds > 99) ceil(shown / 60).toInt() to "min" else seconds to "s"
    }
}

package run.hexposure.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class TempoTest {
    private fun area(part: Float): Double {
        val at = FloatArray(Mark.room)
        val n = Mark.cut(part, at) / 2
        return abs((0 until n).sumOf { i -> val j = (i + 1) % n; at[i * 2].toDouble() * at[j * 2 + 1] - at[j * 2].toDouble() * at[i * 2 + 1] }) / 2
    }

    @Test fun theLineGrowsIntoTheWholeMark() {
        assertEquals(3215.93, area(1f), 0.5)
        assertEquals(0, Mark.cut(0f, FloatArray(Mark.room)))
        var last = 0.0
        for (i in 1..2000) { val now = area(i / 2000f); assertTrue("part $i", now >= last - 1e-3); last = now }
    }

    @Test fun theLineNeverJumps() {
        // Each thousandth of the way uncovers about a thousandth of the mark.
        for (i in 1..1000) assertTrue("part $i", area(i / 1000f) - area((i - 1) / 1000f) < 3215.93 * 0.0045)
    }

    private fun run(tempo: Tempo, cold: Boolean, news: List<Triple<Double, Leg, Int>>, steps: Int, end: Double): List<Double> {
        val progress = Progress(tempo, cold)
        val follow = Follow()
        val seen = ArrayList<Double>()
        var t = 0.0
        while (t < end) {
            val (at, leg, step) = news.last { it.first <= t }
            follow.on(1 / 60.0, progress.part(Point(leg, step, steps, t - at), t))
            seen += follow.part
            t += 1 / 60.0
        }
        while (!follow.close(1 / 60.0)) seen += follow.part
        seen += follow.part
        return seen
    }

    @Test fun neverGoesBackAndNeverJumps() {
        val tempo = Tempo(1.0, 10.0, List(8) { 0.7 } + 0.1, emptyList(), 1.0, 10.0)
        // A step takes twice as long as usual, two come at once, and the work goes back to getting ready in between.
        val news = listOf(Triple(0.0, Leg.BEFORE, 0), Triple(1.2, Leg.DRAW, 0), Triple(1.9, Leg.DRAW, 1), Triple(3.3, Leg.DRAW, 2), Triple(4.0, Leg.BEFORE, 0), Triple(4.4, Leg.DRAW, 4), Triple(7.0, Leg.AFTER, 0))
        val seen = run(tempo, false, news, 8, 8.2)
        for ((a, b) in seen.zipWithNext()) assertTrue("$a then $b", b >= a && b - a < 0.06)
        assertEquals(1.0, seen.last(), 0.0)
        assertTrue(seen[seen.size / 2] in 0.3..0.8)
    }

    @Test fun aSecondPassThatNobodyExpectedDoesntTurnItBack() {
        val progress = Progress(Tempo.guess(40.0, 8, false), true)
        val before = progress.part(Point(Leg.DRAW, 8, 8), 34.0)
        val then = progress.part(Point(Leg.REFINE, 0, 3), 35.0)
        assertTrue(then >= before && progress.part(Point(Leg.REFINE, 3, 3), 60.0) > then)
        assertTrue(progress.part(Point(Leg.AFTER, since = 1000.0), 1070.0) <= Progress.MOST)
    }

    @Test fun goesByWhatReallyHappens() {
        // Usually 2 s to get ready, four steps of 5 s and 3 s at the end. This time each step takes 50 s.
        val progress = Progress(Tempo(2.0, 2.0, List(4) { 5.0 } + 0.0, emptyList(), 3.0, 20.0), false)
        progress.part(Point(Leg.BEFORE), 0.0)
        assertEquals(25.0, progress.left, 0.01)
        progress.part(Point(Leg.DRAW, 0, 4), 2.0)
        assertEquals(23.0, progress.left, 0.01)
        // Even before the first step is over, it looks slower than usual.
        progress.part(Point(Leg.DRAW, 0, 4, 30.0), 32.0)
        assertTrue("${progress.left}", progress.left > 50)
        val one = progress.part(Point(Leg.DRAW, 1, 4), 52.0)
        assertEquals(180.0, progress.left, 0.01)
        val two = progress.part(Point(Leg.DRAW, 2, 4), 102.0)
        assertEquals(130.0, progress.left, 0.01)
        assertTrue("$one then $two", two >= one)
        assertEquals(202.0 / 232, progress.part(Point(Leg.AFTER), 202.0), 0.01)
    }

    @Test fun whoComesLateKnowsWhatWasDone() {
        // The app was closed for a while. It hears of the eleventh step late, so the twelfth seems to come after 5 seconds and not after 47.
        val progress = Progress(Tempo.guess(513.0, 16, false), true)
        progress.part(Point(Leg.DRAW, 11, 16), 530.0)
        assertTrue("${progress.left}", progress.left in 235.0..350.0)
        progress.part(Point(Leg.DRAW, 12, 16), 535.0)
        assertTrue("${progress.left}", progress.left in 190.0..320.0)
    }

    @Test fun learnsHowLongEachPartTakes() {
        val meter = Meter(true, 20.0)
        meter.hear(Leg.BEFORE, 0, 0.0)
        meter.hear(Leg.DRAW, 0, 9.0)
        meter.hear(Leg.DRAW, 1, 11.0)
        meter.hear(Leg.DRAW, 3, 13.0)
        meter.hear(Leg.REFINE, 0, 15.0)
        meter.hear(Leg.BEFORE, 0, 15.5)
        meter.hear(Leg.REFINE, 1, 20.0)
        meter.hear(Leg.AFTER, 0, 21.0)
        val tempo = meter.end(24.0)!!
        assertEquals(Tempo(0.0, 9.0, listOf(2.0, 1.0, 1.0, 2.0), listOf(5.0, 1.0), 3.0, 20.0), tempo)
        // Twice as long a video takes twice as long to draw, and as long as before to get ready.
        assertEquals(listOf(4.0, 2.0, 2.0, 4.0), tempo.sized(40.0).draw)
        assertEquals(9.0, tempo.sized(40.0).cold, 0.0)
        // A run with the model in memory adds what the first one didn't know.
        val both = Tempo(1.0, 0.0, listOf(2.0, 1.0, 1.0, 2.0), listOf(4.0, 1.0), 1.0, 20.0).mixed(tempo)
        assertEquals(1.0, both.warm, 0.0)
        assertEquals(9.0, both.cold, 0.0)
        assertEquals(listOf(4.5, 1.0), both.refine)
        assertNull(Meter(false, 1.0).end(3.0))
    }

    @Test fun theTimeFalls() {
        val count = Countdown()
        assertEquals(3 to "min", count.show(170.0))
        assertEquals(99 to "s", count.show(98.2))
        assertEquals(99 to "s", count.show(140.0))
        // Three times as long is news that nobody should keep back.
        assertEquals(5 to "min", count.show(300.0))
        assertEquals(1 to "s", count.show(0.0))
    }

    @Test fun cornersStayInsideTheMark() {
        val at = FloatArray(Mark.room)
        for (i in 1..500) { val n = Mark.cut(i / 500f, at); for (j in 0 until n step 2) assertTrue(hypot(at[j], at[j + 1]) <= 50.01f) }
    }
}

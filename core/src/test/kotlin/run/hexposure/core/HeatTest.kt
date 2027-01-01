package run.hexposure.core

import org.junit.Assert.assertEquals
import org.junit.Test

class HeatTest {
    private val heat = Heat()
    private fun at(battery: Double?, status: Int = 0, headroom: Double? = null) = heat.next(Warmth(battery, status, headroom))

    @Test fun `gets slower as the battery warms, rests at 42 and ends at 46`() {
        assertEquals(listOf(Pace.FAST, Pace.STEADY, Pace.COOL, Pace.PAUSE, Pace.STOP), listOf(30.0, 37.0, 40.0, 42.0, 46.0).map { at(it) })
    }

    @Test fun `rests until it has lost three degrees`() {
        at(42.0)
        assertEquals(Pace.PAUSE, at(41.0))
        assertEquals(Pace.PAUSE, at(39.0))
        assertEquals(Pace.COOL, at(38.9))
        assertEquals(Pace.COOL, at(38.5))
        assertEquals(Pace.STEADY, at(38.4))
        assertEquals(Pace.STEADY, at(36.0))
        assertEquals(Pace.FAST, at(35.4))
    }

    @Test fun `does not jump between two levels`() {
        at(37.0)
        assertEquals(Pace.STEADY, at(36.8))
        assertEquals(Pace.STEADY, at(37.1))
    }

    @Test fun `listens to what Android says, also when the battery is cool`() {
        assertEquals(Pace.STEADY, at(30.0, status = 1))
        assertEquals(Pace.COOL, at(30.0, status = 2))
        assertEquals(Pace.PAUSE, at(30.0, status = 3))
        assertEquals(Pace.PAUSE, at(30.0, status = 2))
        assertEquals(Pace.COOL, at(30.0, status = 1))
        assertEquals(Pace.STOP, at(30.0, status = 4))
    }

    @Test fun `listens to the forecast`() {
        assertEquals(Pace.FAST, at(30.0, headroom = 0.8))
        assertEquals(Pace.STEADY, at(30.0, headroom = 0.9))
        assertEquals(Pace.COOL, at(30.0, headroom = 0.97))
        assertEquals(Pace.COOL, at(30.0, headroom = 1.2))
        assertEquals(Pace.COOL, at(30.0, status = 1, headroom = 1.0))
        assertEquals(Pace.PAUSE, at(30.0, status = 2, headroom = 1.0))
        assertEquals(Pace.COOL, at(30.0, headroom = 0.9))
        assertEquals(Pace.FAST, at(30.0, headroom = 0.79))
    }

    @Test fun `goes on after a rest on a phone whose forecast always says the same`() {
        for (always in listOf(0.9, 1.0, 3.0)) {
            val heat = Heat()
            assertEquals(Pace.PAUSE, heat.next(Warmth(25.0, 3, always)))
            assert(heat.next(Warmth(25.0, 0, always)) >= Pace.COOL)
        }
    }

    @Test fun `a phone that tells nothing is not slowed down`() = assertEquals(Pace.FAST, at(null))

    @Test fun `heat from the last video counts for the next one`() {
        at(43.0)
        assertEquals(Pace.PAUSE, at(40.0))
    }
}

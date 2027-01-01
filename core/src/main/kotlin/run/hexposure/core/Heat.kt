package run.hexposure.core

/** What the phone says about its heat. Each number can be missing, because not every phone tells it. */
data class Warmth(
    /** Degrees Celsius of the battery, which lies under the hand. */
    val battery: Double? = null,
    /** Android's own level: 0 none, 1 light, 2 moderate, 3 severe, 4 critical, 5 emergency, 6 shutdown. */
    val status: Int = 0,
    /** Android's forecast. At 1.0 the phone slows everything down; 0.1 is about three degrees. */
    val headroom: Double? = null,
)

/** How hard the AI processor may work. `power` is the engine's level, see ggml-hexagon.h. */
enum class Pace(val power: Int) { STOP(0), PAUSE(0), COOL(1), STEADY(2), FAST(3) }

/**
 * Keeps the phone from getting too hot. It slows down at once, and becomes faster again only when the phone has really cooled, so that it
 * doesn't jump between two levels. One of these lives as long as the engine: heat from the last video counts for the next one.
 */
class Heat {
    var pace = Pace.FAST
        private set

    fun next(now: Warmth): Pace {
        val allowed = allowed(now)
        pace = if (allowed <= pace) allowed else {
            val rest = pace <= Pace.PAUSE
            val sure = allowed(
                Warmth(
                    now.battery?.plus(if (rest) 3.0 else 1.5),
                    if (rest) now.status + 1 else now.status,
                    now.headroom?.plus(0.05),
                ),
            )
            maxOf(pace, sure)
        }
        return pace
    }

    private fun allowed(now: Warmth): Pace = minOf(
        when {
            now.battery == null -> Pace.FAST
            now.battery < 37 -> Pace.FAST
            now.battery < 40 -> Pace.STEADY
            now.battery < 42 -> Pace.COOL
            now.battery < 46 -> Pace.PAUSE
            else -> Pace.STOP
        },
        when (now.status) {
            0 -> Pace.FAST
            1 -> Pace.STEADY
            2 -> Pace.COOL
            3 -> Pace.PAUSE
            else -> Pace.STOP
        },
        // The forecast alone never stops the work: each maker calibrates it, and a phone that always says 1.0 would wait forever.
        when {
            now.headroom == null || now.headroom < 0.85 -> Pace.FAST
            now.headroom < 0.95 -> Pace.STEADY
            now.headroom < 1.0 || now.status < 2 -> Pace.COOL
            else -> Pace.PAUSE
        },
    )
}

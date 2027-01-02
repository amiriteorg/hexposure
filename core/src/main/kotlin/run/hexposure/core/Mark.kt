package run.hexposure.core

import kotlin.math.hypot
import kotlin.math.max

/**
 * Graven's mark as one line that is cut from its middle outwards. It goes along the bar, round the outer ring and round the inner one.
 * Each station holds the two edges of the cut at that point. The middle is 0, 0 and the corners of the mark are 50 away from it.
 */
object Mark {
    private val edges = floatArrayOf(
        -12.6f, 0f, -12.6f, 0f, 0f, -12.6f, 0f, 12.6f, 9.4f, -3.2f, 9.4f, 3.2f, 36.4f, -3.2f, 36.4f, 3.2f,
        46.8f, -3.2f, 36.4f, 3.2f, 50f, 0f, 36.4f, 3.2f, 41.6f, 8.4f, 36.4f, 3.2f,
        5.2f, 44.8f, 0f, 39.6f, 0f, 50f, 0f, 39.6f, -5.2f, 44.8f, 0f, 39.6f,
        -44.8f, 5.2f, -39.6f, 0f, -50f, 0f, -39.6f, 0f, -44.8f, -5.2f, -39.6f, 0f,
        -5.2f, -44.8f, 0f, -39.6f, 0f, -50f, 0f, -39.6f, 5.2f, -44.8f, 0f, -39.6f,
        30.5f, -19.5f, 25.3f, -14.3f, 41f, -9f, 25.3f, -14.3f, 25.3f, -9f, 25.3f, -14.3f,
        16.8f, -9f, 16.8f, -14.3f, 11.9f, -9f, 16.8f, -14.3f, 11.7f, -9.2f, 16.8f, -14.3f,
        0f, -20.9f, 5.1f, -26f, 0f, -20.9f, 0f, -31.1f, 0f, -20.9f, -5.1f, -26f,
        -20.9f, 0f, -26f, -5.1f, -20.9f, 0f, -31.1f, 0f, -20.9f, 0f, -26f, 5.1f,
        0f, 20.9f, -5.1f, 26f, 0f, 20.9f, 0f, 31.1f, 0f, 20.9f, 5.1f, 26f, 11.9f, 9f, 22.1f, 9f,
    )
    private val stations = edges.size / 4

    /** How far each station is along the line. At a corner one edge stands still while the other one goes round it. */
    private val way = FloatArray(stations).also { way ->
        for (i in 1 until stations) {
            val (a, b) = (i - 1) * 4 to i * 4
            val first = hypot(edges[b] - edges[a], edges[b + 1] - edges[a + 1])
            val second = hypot(edges[b + 2] - edges[a + 2], edges[b + 3] - edges[a + 3])
            val middle = hypot(edges[b] + edges[b + 2] - edges[a] - edges[a + 2], edges[b + 1] + edges[b + 3] - edges[a + 1] - edges[a + 3]) / 2
            way[i] = way[i - 1] + max(middle, (first + second) / 2)
        }
    }

    /** How long the whole line is. */
    val length: Float get() = way.last()

    /** Room for the corners of the longest cut. */
    val room = stations * 4

    /** Writes the corners of the cut into `out`, as x and y in turn, and says how many numbers that are. `part` goes from 0 to 1. */
    fun cut(part: Float, out: FloatArray): Int {
        if (!(part > 0f)) return 0
        val end = part.coerceAtMost(1f) * length
        // The stations that are reached whole, and how far it is from there to the next one.
        var last = 0
        while (last + 1 < stations && way[last + 1] <= end) last++
        val more = last + 1 < stations
        val t = if (more) (end - way[last]) / (way[last + 1] - way[last]) else 0f
        fun between(edge: Int): Float = edges[last * 4 + edge] + (edges[last * 4 + 4 + edge] - edges[last * 4 + edge]) * t
        var n = 0
        for (i in 0..last) { out[n++] = edges[i * 4]; out[n++] = edges[i * 4 + 1] }
        if (more) { out[n++] = between(0); out[n++] = between(1); out[n++] = between(2); out[n++] = between(3) }
        for (i in last downTo 1) { out[n++] = edges[i * 4 + 2]; out[n++] = edges[i * 4 + 3] }
        return n
    }
}

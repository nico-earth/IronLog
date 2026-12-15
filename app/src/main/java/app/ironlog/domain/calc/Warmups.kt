package app.ironlog.domain.calc

import kotlin.math.floor

/** A generated warm-up set, weight in the display unit. */
data class WarmupSet(val weight: Double, val reps: Int)

/**
 * Warm-up generator (SPEC F4.11): bar × 10, 40% × 5, 60% × 3, 80% × 1 of the first working weight,
 * each rounded DOWN to something loadable ([round]: plates for a barbell, the exercise increment
 * otherwise). Steps that round to the same weight as the previous one, or reach the working weight, are
 * dropped.
 */
object Warmups {
    private val STEPS = listOf(0.4 to 5, 0.6 to 3, 0.8 to 1)
    private const val BAR_REPS = 10
    private const val EPS = 1e-6

    fun generate(working: Double, bar: Double?, round: (Double) -> Double): List<WarmupSet> {
        if (working <= 0) return emptyList()
        val out = mutableListOf<WarmupSet>()
        if (bar != null && bar > 0 && bar < working - EPS) out += WarmupSet(bar, BAR_REPS)
        for ((pct, reps) in STEPS) {
            val w = round(working * pct)
            val last = out.lastOrNull()?.weight ?: 0.0
            if (w > last + EPS && w < working - EPS && w > 0) out += WarmupSet(w, reps)
        }
        return out
    }

    /** Round down to a multiple of [increment] (non-barbell exercises). */
    fun floorTo(increment: Double): (Double) -> Double = { v ->
        if (increment <= 0) v else floor(v / increment + EPS) * increment
    }
}

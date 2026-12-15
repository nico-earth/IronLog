package app.ironlog.domain.calc

import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** Round axis steps: 0, 1,000, 2,000… instead of 0, 772, 1,544… */
object ChartScale {
    private val STEPS = listOf(1.0, 2.0, 2.5, 5.0, 10.0)
    private const val EPS = 1e-9

    /** The smallest axis top that holds [max] with [steps] equal, round steps. */
    fun top(max: Double, steps: Int): Double {
        if (max <= 0) return steps.toDouble()
        val raw = max / steps
        val unit = 10.0.pow(floor(log10(raw)))
        return STEPS.first { it * unit >= raw - EPS * unit } * unit * steps
    }
}

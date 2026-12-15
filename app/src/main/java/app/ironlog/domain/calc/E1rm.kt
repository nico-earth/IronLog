package app.ironlog.domain.calc

import app.ironlog.domain.model.E1rmFormula

/**
 * Estimated one-rep max (SPEC F9.1). Default Epley `w × (1 + reps/30)`; Brzycki `w × 36/(37 − reps)`
 * selectable. Not computed for 0 reps or above 12 reps (too inaccurate); reps = 1 → e1RM = w.
 */
object E1rm {
    const val MAX_REPS = 12

    fun epley(weight: Double, reps: Int): Double? = when {
        reps <= 0 || reps > MAX_REPS -> null
        reps == 1 -> weight
        else -> weight * (1 + reps / 30.0)
    }

    fun brzycki(weight: Double, reps: Int): Double? = when {
        reps <= 0 || reps > MAX_REPS -> null
        reps == 1 -> weight
        else -> weight * 36.0 / (37 - reps)
    }

    fun estimate(weight: Double, reps: Int, formula: E1rmFormula): Double? = when (formula) {
        E1rmFormula.EPLEY -> epley(weight, reps)
        E1rmFormula.BRZYCKI -> brzycki(weight, reps)
    }
}

package app.ironlog.domain.calc

enum class BodySide(val label: String) {
    LEFT("left"),
    RIGHT("right"),
    ;

    val other: BodySide get() = if (this == LEFT) RIGHT else LEFT
}

/**
 * Left and right times of a timed set, e.g. a side plank (Dec 2026). The set's single time holds the shorter side, like the
 * weaker side of [Sides].
 */
data class SideTimes(val left: Int?, val right: Int?) {
    /** The set's single time. */
    val single: Int? get() = listOfNotNull(left, right).minOrNull()

    fun of(side: BodySide): Int? = if (side == BodySide.LEFT) left else right

    fun with(side: BodySide, sec: Int?) = if (side == BodySide.LEFT) copy(left = sec) else copy(right = sec)

    companion object {
        /** What both sides show: a set without sides (older, or prefilled with one time) counts for both. */
        fun shown(left: Int?, right: Int?, single: Int?) =
            if (left == null && right == null) SideTimes(single, single) else SideTimes(left, right)
    }
}

/** One side of a set logged left / right. */
data class Side(val weightKg: Double?, val reps: Int?)

/**
 * Sets logged left and right separately (M5 reps per side; Dec 2026 also weight per side, e.g. a lighter dumbbell on
 * an injured arm). The set's single weight and reps, which volume, PRs and charts read, hold the **weaker side**: the
 * one with the lower weight × reps (then fewer reps; left on a tie). So a PR is never credited to a side that didn't
 * do it, and the summary is a real side, never a mix of the two.
 */
object Sides {
    /** Left and right as shown: a side not logged yet falls back to the set's single value. */
    fun left(weightKg: Double?, reps: Int?, weightLeftKg: Double?, repsLeft: Int?) = Side(weightLeftKg ?: weightKg, repsLeft ?: reps)

    fun right(weightKg: Double?, reps: Int?, weightRightKg: Double?, repsRight: Int?) = Side(weightRightKg ?: weightKg, repsRight ?: reps)

    /** The weaker side, as the set's summary weight and reps. A side without reps doesn't count unless both lack them. */
    fun summary(left: Side, right: Side): Side {
        val withReps = listOf(left, right).filter { it.reps != null }
        return when (withReps.size) {
            0 -> Side(listOfNotNull(left.weightKg, right.weightKg).minOrNull(), null)
            1 -> withReps.single()
            else -> if (load(right) < load(left) || (load(right) == load(left) && right.reps!! < left.reps!!)) right else left
        }
    }

    private fun load(s: Side) = (s.weightKg ?: 0.0) * (s.reps ?: 0)
}

package app.ironlog.domain.calc

import app.ironlog.domain.model.Mechanic
import app.ironlog.domain.model.MovementPattern
import app.ironlog.domain.model.PastSet
import app.ironlog.domain.model.ProgressionRule
import app.ironlog.domain.model.WeightUnit
import kotlin.math.floor
import kotlin.math.roundToLong

/** Why a set was prefilled the way it was; shown as a small chip on the set row (SPEC F12.4). */
sealed interface ProgressionHint {
    /** Weight goes up by [step] (display unit). */
    data class Up(val step: Double) : ProgressionHint

    /** Same weight, aim for [reps] reps. */
    data class Reps(val reps: Int) : ProgressionHint

    /** 2 sessions in a row below the rep range: about 10% lighter. */
    data object Deload : ProgressionHint
}

data class ProgressionResult(val weightKg: Double?, val reps: Int?, val hint: ProgressionHint?)

/**
 * Progression rules (SPEC F12): turn the last sessions of an exercise into the next session's prefill.
 *
 * - **Double progression**: every working set reached the top of its rep range (and the target RPE, when both are
 *   known) → weight + step, reps back to the bottom of the range. Otherwise same weight, one more rep (within range).
 * - **Linear**: every working set reached the bottom of its range → weight + step.
 * - **Deload** (both): the last 2 sessions each had a working set below the range → 90%, rounded down to the step.
 *
 * Weights are computed in the display unit, in thousandths, so 225 lb + 5 lb is exactly 230 lb (no kg round trip
 * drift). Only working sets with a rep range are touched; everything else keeps the plain [Prefill].
 */
object Progression {
    /**
     * Which rule a routine exercise uses: its own choice, else its routine's, else the default in Settings.
     * Null means "follow the next level".
     */
    fun resolve(own: ProgressionRule?, routine: ProgressionRule?, default: ProgressionRule): ProgressionRule = own ?: routine ?: default

    const val DELOAD_FACTOR = 0.9
    private const val MILLI = 1000.0

    /**
     * [history] is newest first: index 0 is the last finished session's completed sets of this exercise, 1 the one
     * before. Returns null when the rule doesn't apply (rule off, warm-up, no rep range, no history).
     */
    fun forSet(
        rule: ProgressionRule,
        setIndex: Int,
        target: SetTarget,
        targets: List<SetTarget>,
        history: List<List<PastSet>>,
        step: Double,
        unit: WeightUnit,
    ): ProgressionResult? {
        if (rule == ProgressionRule.OFF || !target.setType.isWorking) return null
        val min = target.repsMin ?: return null
        val max = target.repsMax ?: min
        val last = history.firstOrNull()?.filter { it.setType.isWorking }?.takeIf { it.isNotEmpty() } ?: return null
        val base = last.firstOrNull { it.setIndex == setIndex } ?: last.maxBy { it.setIndex }
        val lastWeight = base.weightKg?.let { Units.fromKg(it, unit) }

        if (history.size >= 2 && history.take(2).all { missedRange(it, targets) }) {
            val w = lastWeight?.let { floorTo(it * DELOAD_FACTOR, step) }
            return ProgressionResult(w?.let { Units.toKg(it, unit) }, min, ProgressionHint.Deload)
        }

        val success = succeeded(rule, last, targets)
        // Bodyweight exercises (no weight logged) progress on reps only.
        if (success && lastWeight != null && lastWeight > 0) {
            val w = add(lastWeight, step)
            return ProgressionResult(Units.toKg(w, unit), min, ProgressionHint.Up(step))
        }
        val lastReps = base.reps ?: min
        val reps = when (rule) {
            ProgressionRule.DOUBLE -> (lastReps + 1).coerceIn(min, max)
            else -> min
        }
        val hint = if (reps > lastReps) ProgressionHint.Reps(reps) else null
        return ProgressionResult(base.weightKg, reps, hint)
    }

    /**
     * Default weight step in [unit] (SPEC F12): 10 lb / 5 kg for lower-body compound lifts
     * (squat, hinge, lunge patterns), 5 lb / 2.5 kg for everything else. The exercise's own step wins.
     */
    fun defaultStep(pattern: MovementPattern?, mechanic: Mechanic?, unit: WeightUnit): Double {
        val lower = pattern in LOWER_COMPOUND && mechanic != Mechanic.ISOLATION
        return when (unit) {
            WeightUnit.LB -> if (lower) 10.0 else 5.0
            WeightUnit.KG -> if (lower) 5.0 else 2.5
        }
    }

    fun step(weightIncrementKg: Double?, pattern: MovementPattern?, mechanic: Mechanic?, unit: WeightUnit): Double =
        weightIncrementKg?.let { Units.displayWeight(it, unit) }?.takeIf { it > 0 } ?: defaultStep(pattern, mechanic, unit)

    private val LOWER_COMPOUND = setOf(MovementPattern.SQUAT, MovementPattern.HINGE, MovementPattern.LUNGE)

    /** The (min, max) rep range for a past set: its own index's target, else the first ranged target. */
    private fun rangeOf(s: PastSet, targets: List<SetTarget>): Pair<Int, Int> {
        val t = targets.getOrNull(s.setIndex)?.takeIf { it.repsMin != null } ?: targets.firstOrNull { it.repsMin != null }
        val min = t?.repsMin ?: 0
        return min to (t?.repsMax ?: min)
    }

    /** Double: every working set at the top of its range; linear: at the bottom. RPE above target never counts. */
    private fun succeeded(rule: ProgressionRule, last: List<PastSet>, targets: List<SetTarget>): Boolean = last.all { s ->
        val (min, max) = rangeOf(s, targets)
        val needed = if (rule == ProgressionRule.DOUBLE) max else min
        rule != ProgressionRule.OFF && (s.reps ?: 0) >= needed && rpeOk(s, targets)
    }

    private fun rpeOk(s: PastSet, targets: List<SetTarget>): Boolean {
        val target = targets.getOrNull(s.setIndex)?.rpe ?: return true
        return s.rpe == null || s.rpe <= target
    }

    private fun missedRange(session: List<PastSet>, targets: List<SetTarget>): Boolean =
        session.filter { it.setType.isWorking }.any { (it.reps ?: 0) < rangeOf(it, targets).first }

    private fun add(a: Double, b: Double): Double = ((a * MILLI).roundToLong() + (b * MILLI).roundToLong()) / MILLI

    /** Rounds down to a multiple of [step] (at least one step), in thousandths. */
    internal fun floorTo(value: Double, step: Double): Double {
        if (step <= 0) return value
        val s = (step * MILLI).roundToLong()
        val v = (value * MILLI).roundToLong()
        return maxOf(s, floor(v.toDouble() / s).toLong() * s) / MILLI
    }

    /** Chip text in the display unit, e.g. "↑ +5 lb", "aim 9 reps", "Deload −10%". */
    fun label(hint: ProgressionHint, unit: WeightUnit): String = when (hint) {
        is ProgressionHint.Up -> "↑ +${Units.formatNumber(hint.step)} ${unit.label}"
        is ProgressionHint.Reps -> "aim ${hint.reps} reps"
        ProgressionHint.Deload -> "Deload −10%"
    }
}

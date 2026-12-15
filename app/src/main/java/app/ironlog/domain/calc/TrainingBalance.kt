package app.ironlog.domain.calc

import app.ironlog.domain.model.E1rmFormula
import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.domain.model.MovementPattern
import app.ironlog.domain.model.Muscle
import app.ironlog.domain.model.MuscleGroup
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** One completed working set, as the stall and balance calculators read it. */
data class TrainingSet(val exerciseId: Long, val sessionId: Long, val date: LocalDate, val weightKg: Double?, val reps: Int)

/** A lift that is trained regularly but hasn't beaten its best e1RM for [weeksSinceBest] weeks. */
data class Stall(
    val exerciseId: Long,
    val bestE1rmKg: Double,
    val bestDate: LocalDate,
    val weeksSinceBest: Int,
    /** Sessions of it in the last [Stalls.RECENT_DAYS] days. */
    val recentSessions: Int,
    /** Best e1RM of its latest session. */
    val lastE1rmKg: Double,
)

/**
 * Stalled lifts: best e1RM per session over the last [LOOKBACK_DAYS] days; an exercise is stalled
 * when that recent best is at least [MIN_WEEKS] weeks old although it was done in [MIN_RECENT_SESSIONS]+ sessions
 * over the last [RECENT_DAYS] days. Recent, not all-time: a best from years of imported history would flag
 * everything. Lifts you stopped doing aren't listed. Uses the same e1RM as the PRs (≤ 12 reps).
 */
object Stalls {
    const val MIN_WEEKS = 4
    const val MIN_RECENT_SESSIONS = 2
    const val RECENT_DAYS = 28L
    const val LOOKBACK_DAYS = 84L
    private const val DAYS_PER_WEEK = 7

    fun find(sets: List<TrainingSet>, formula: E1rmFormula, today: LocalDate): List<Stall> =
        sets.filter { (it.weightKg ?: 0.0) > 0 && !it.date.isBefore(today.minusDays(LOOKBACK_DAYS)) && !it.date.isAfter(today) }
            .groupBy { it.exerciseId }
            .mapNotNull { (exerciseId, list) -> stallOf(exerciseId, list, formula, today) }
            .sortedWith(compareByDescending<Stall> { it.weeksSinceBest }.thenBy { it.exerciseId })

    private fun stallOf(exerciseId: Long, sets: List<TrainingSet>, formula: E1rmFormula, today: LocalDate): Stall? {
        // Best e1RM of each session, in date order.
        val sessions = sets.groupBy { it.sessionId }.mapNotNull { (_, s) ->
            val best = s.mapNotNull { E1rm.estimate(it.weightKg ?: return@mapNotNull null, it.reps, formula) }.maxOrNull()
            best?.let { s.first().date to it }
        }.sortedBy { it.first }
        if (sessions.isEmpty()) return null
        var best = sessions.first()
        for (s in sessions) if (s.second > best.second + EPS) best = s
        val recent = sessions.count { !it.first.isBefore(today.minusDays(RECENT_DAYS)) }
        val weeks = (ChronoUnit.DAYS.between(best.first, today) / DAYS_PER_WEEK).toInt()
        if (weeks < MIN_WEEKS || recent < MIN_RECENT_SESSIONS) return null
        return Stall(exerciseId, best.second, best.first, weeks, recent, sessions.last().second)
    }

    private const val EPS = 1e-6
}

enum class BalanceSide { PUSH, PULL, LOWER }

/** Working sets of the last [TrainingBalance.DAYS] days per side; upper = push + pull. */
data class Balance(val push: Int, val pull: Int, val lower: Int) {
    val upper: Int get() = push + pull
    val total: Int get() = upper + lower
}

/**
 * Push / pull and upper / lower balance, from the movement pattern, else the primary muscles
 * (isolation work: curls are pull, triceps work is push). Core, carries and cardio aren't counted.
 */
object TrainingBalance {
    const val DAYS = 28L

    /** Outside this push:pull ratio one side is "behind". */
    const val RATIO_LOW = 2.0 / 3.0
    const val RATIO_HIGH = 1.5

    /** Lower body below this share of upper body is "behind". */
    const val LOWER_SHARE = 0.5

    private val PUSH_MUSCLES = setOf(Muscle.CHEST, Muscle.FRONT_DELTS, Muscle.SIDE_DELTS, Muscle.TRICEPS)
    private val PULL_MUSCLES = setOf(Muscle.LATS, Muscle.UPPER_BACK, Muscle.REAR_DELTS, Muscle.BICEPS)

    fun sideOf(info: ExerciseInfo): BalanceSide? = when (info.movementPattern) {
        MovementPattern.HORIZONTAL_PUSH, MovementPattern.VERTICAL_PUSH -> BalanceSide.PUSH
        MovementPattern.HORIZONTAL_PULL, MovementPattern.VERTICAL_PULL -> BalanceSide.PULL
        MovementPattern.SQUAT, MovementPattern.HINGE, MovementPattern.LUNGE, MovementPattern.ISOLATION_LOWER -> BalanceSide.LOWER
        MovementPattern.CORE, MovementPattern.CARDIO, MovementPattern.CARRY -> null
        MovementPattern.ISOLATION_UPPER, null -> byMuscles(info.primaryMuscles)
    }

    private fun byMuscles(primary: Set<Muscle>): BalanceSide? {
        val push = primary.count { it in PUSH_MUSCLES }
        val pull = primary.count { it in PULL_MUSCLES }
        return when {
            push > pull -> BalanceSide.PUSH
            pull > push -> BalanceSide.PULL
            primary.any { it.group == MuscleGroup.LEGS } -> BalanceSide.LOWER
            else -> null
        }
    }

    fun compute(sets: List<TrainingSet>, infos: Map<Long, ExerciseInfo>, today: LocalDate): Balance {
        val since = today.minusDays(DAYS)
        val sides = sets.filter { !it.date.isBefore(since) && !it.date.isAfter(today) }
            .mapNotNull { s -> infos[s.exerciseId]?.let { sideOf(it) } }
        return Balance(
            push = sides.count { it == BalanceSide.PUSH },
            pull = sides.count { it == BalanceSide.PULL },
            lower = sides.count { it == BalanceSide.LOWER },
        )
    }

    /** One line of advice, or null when it's balanced or there's too little to judge. */
    fun advice(b: Balance): String? {
        val pushPull = if (b.pull > 0) b.push.toDouble() / b.pull else null
        return when {
            b.total < MIN_SETS -> null
            b.pull == 0 && b.push > 0 -> "No pulling in 4 weeks: add rows or pull-ups."
            pushPull != null && pushPull > RATIO_HIGH -> "Pull is behind push: add rows, pull-ups or face pulls."
            pushPull != null && pushPull < RATIO_LOW -> "Push is behind pull: add presses or dips."
            b.lower < b.upper * LOWER_SHARE -> "Legs get less than half the sets of your upper body."
            else -> null
        }
    }

    private const val MIN_SETS = 20
}

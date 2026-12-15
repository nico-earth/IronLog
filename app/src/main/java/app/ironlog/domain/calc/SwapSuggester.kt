package app.ironlog.domain.calc

import app.ironlog.domain.model.Equipment
import app.ironlog.domain.model.ExerciseInfo
import kotlin.math.min

/** Score weights for swap suggestions (SPEC F5). Kept in one place so they are easy to tune. */
object SwapWeights {
    const val PRIMARY_MUSCLES = 40.0
    const val SECONDARY_MUSCLES = 10.0
    const val MOVEMENT_PATTERN = 20.0
    const val MECHANIC = 8.0
    const val FAMILIARITY = 15.0
    const val LEARNED_AFFINITY = 25.0

    /**
     * Not in the original SPEC formula: a small boost for the ~150 curated common lifts, so that with an
     * 880-exercise library "Barbell Back Squat" beats obscure variants like "Squat with Plate Movers".
     */
    const val COMMON_LIFT = 12.0

    /** familiarity = min(1, sessionCount90d / this) */
    const val FAMILIARITY_SESSIONS = 5.0

    /** learnedAffinity = min(1, swapCount / this) */
    const val LEARNED_SWAPS = 3.0

    const val DEFAULT_LIMIT = 10
}

/** Filter chips on the swap sheet (SPEC F5.2). Equipment chips (DUMBBELL, CABLE, BODYWEIGHT) are OR-ed together. */
enum class SwapFilter(val label: String) {
    EXCLUDE_SAME_EQUIPMENT("Exclude equipment in use"),
    SAME_EQUIPMENT("Same equipment"),
    NO_MACHINES("No machines"),
    DUMBBELL("Dumbbell"),
    CABLE("Cable"),
    BODYWEIGHT("Bodyweight"),
}

data class SwapContext(
    val original: ExerciseInfo,
    /** Exercises already in the current session (excluded). */
    val inSessionIds: Set<Long> = emptySet(),
    /** User-pinned alternatives of the original. */
    val pinnedIds: Set<Long> = emptySet(),
    /** Learned swap counts original -> candidate. */
    val learnedCounts: Map<Long, Int> = emptyMap(),
    /** sessionCount90d per exercise id. */
    val sessionCounts: Map<Long, Int> = emptyMap(),
    val filters: Set<SwapFilter> = emptySet(),
)

data class ScoredAlternative(
    val exercise: ExerciseInfo,
    val score: Double,
    val isPinned: Boolean,
    val learnedCount: Int,
)

data class SwapSuggestions(
    /** "Your alternatives": user-pinned first, then previously swapped-to. */
    val yours: List<ScoredAlternative>,
    /** "Suggested": scored, best first, at most `limit`. */
    val suggested: List<ScoredAlternative>,
)

/** Swap scoring algorithm (SPEC F5, pure function). */
object SwapSuggester {

    fun suggest(
        candidates: List<ExerciseInfo>,
        ctx: SwapContext,
        limit: Int = SwapWeights.DEFAULT_LIMIT,
    ): SwapSuggestions {
        val o = ctx.original
        val scored = candidates.asSequence()
            .filter { isEligible(it, ctx) }
            .map { c ->
                ScoredAlternative(
                    exercise = c,
                    score = score(c, ctx),
                    isPinned = c.id in ctx.pinnedIds,
                    learnedCount = ctx.learnedCounts[c.id] ?: 0,
                )
            }
            .toList()

        val yours = scored.filter { it.isPinned || it.learnedCount > 0 }
            .sortedWith(compareByDescending<ScoredAlternative> { it.isPinned }.thenByDescending { it.score }.thenBy { it.exercise.name })
        val yourIds = yours.map { it.exercise.id }.toSet()
        val suggested = scored
            .filter { it.exercise.id !in yourIds }
            .filter { jaccard(it.exercise.primaryMuscles, o.primaryMuscles) > 0 || samePattern(it.exercise, o) }
            .sortedWith(compareByDescending<ScoredAlternative> { it.score }.thenBy { it.exercise.name })
            .take(limit)
        return SwapSuggestions(yours, suggested)
    }

    fun score(c: ExerciseInfo, ctx: SwapContext): Double {
        val o = ctx.original
        val familiarity = min(1.0, (ctx.sessionCounts[c.id] ?: 0) / SwapWeights.FAMILIARITY_SESSIONS)
        val learned = min(1.0, (ctx.learnedCounts[c.id] ?: 0) / SwapWeights.LEARNED_SWAPS)
        return SwapWeights.PRIMARY_MUSCLES * jaccard(c.primaryMuscles, o.primaryMuscles) +
            SwapWeights.SECONDARY_MUSCLES * jaccard(c.secondaryMuscles, o.secondaryMuscles) +
            SwapWeights.MOVEMENT_PATTERN * (if (samePattern(c, o)) 1.0 else 0.0) +
            SwapWeights.MECHANIC * (if (c.mechanic != null && c.mechanic == o.mechanic) 1.0 else 0.0) +
            SwapWeights.FAMILIARITY * familiarity +
            SwapWeights.LEARNED_AFFINITY * learned +
            SwapWeights.COMMON_LIFT * (if (c.isCommon) 1.0 else 0.0)
    }

    private fun isEligible(c: ExerciseInfo, ctx: SwapContext): Boolean {
        val o = ctx.original
        if (c.id == o.id || c.id in ctx.inSessionIds) return false
        if (c.isHidden || c.isDeleted) return false
        if (c.category != o.category) return false
        if (c.trackingType.family != o.trackingType.family) return false
        return passesFilters(c, o, ctx.filters)
    }

    fun passesFilters(c: ExerciseInfo, o: ExerciseInfo, filters: Set<SwapFilter>): Boolean {
        if (SwapFilter.EXCLUDE_SAME_EQUIPMENT in filters && c.equipment == o.equipment) return false
        if (SwapFilter.SAME_EQUIPMENT in filters && c.equipment != o.equipment) return false
        if (SwapFilter.NO_MACHINES in filters && c.equipment.isMachine) return false
        val equipmentChips = buildSet {
            if (SwapFilter.DUMBBELL in filters) add(Equipment.DUMBBELL)
            if (SwapFilter.CABLE in filters) add(Equipment.CABLE)
            if (SwapFilter.BODYWEIGHT in filters) add(Equipment.BODYWEIGHT)
        }
        return equipmentChips.isEmpty() || c.equipment in equipmentChips
    }

    private fun samePattern(c: ExerciseInfo, o: ExerciseInfo) = c.movementPattern != null && c.movementPattern == o.movementPattern

    fun <T> jaccard(a: Set<T>, b: Set<T>): Double {
        if (a.isEmpty() && b.isEmpty()) return 0.0
        val inter = a.count { it in b }
        val union = a.size + b.size - inter
        return inter.toDouble() / union
    }
}

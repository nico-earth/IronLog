package app.ironlog.domain.calc

import app.ironlog.domain.model.E1rmFormula
import app.ironlog.domain.model.SetType
import java.util.TreeMap

/** PR types per exercise (SPEC F9.2), most impressive first (used to pick the toast text). */
enum class PrKind(val label: String) {
    HEAVIEST_WEIGHT("Heaviest weight"),
    BEST_E1RM("Best est. 1RM"),
    REP_PR("Rep PR"),
    BEST_SET_VOLUME("Best set volume"),
    BEST_SESSION_VOLUME("Best session volume"),
}

/**
 * A completed set as the PR engine sees it. [order] sorts sets inside a session (completion time, then
 * position); [sessionStartedAt] sorts sessions.
 */
data class LoggedSet(
    val setId: Long,
    val sessionId: Long,
    val sessionStartedAt: Long,
    val exerciseId: Long,
    val setType: SetType,
    val weightKg: Double?,
    val reps: Int?,
    val order: Long = 0,
)

/**
 * One record broken. [value] is what the record measures, in kg (weight, e1RM or volume); [setId] is the
 * set that did it (null for session volume, which belongs to the whole session).
 */
data class PrHit(
    val exerciseId: Long,
    val sessionId: Long,
    val kind: PrKind,
    val value: Double,
    val weightKg: Double?,
    val reps: Int?,
    val setId: Long?,
    val at: Long,
)

/** Best values of one exercise so far. */
class ExerciseBests {
    var heaviestKg: Double? = null
        private set
    var bestE1rmKg: Double? = null
        private set
    var bestSetVolumeKg: Double? = null
        private set
    var bestSessionVolumeKg: Double? = null
        private set

    /** Most reps done at exactly each weight (kg, rounded to grams so float noise can't split a weight). */
    private val repsAt = TreeMap<Long, Int>()

    /** Most reps done at [weightKg] or heavier; null when nothing that heavy was ever done. */
    fun mostRepsAtOrAbove(weightKg: Double): Int? = repsAt.tailMap(grams(weightKg), true).values.maxOrNull()

    val mostReps: Int? get() = repsAt.values.maxOrNull()

    fun add(set: LoggedSet, formula: E1rmFormula) {
        val reps = set.reps ?: return
        val w = set.weightKg ?: 0.0
        repsAt.merge(grams(w), reps, ::maxOf)
        if (w <= 0.0) return
        heaviestKg = maxOf(heaviestKg ?: 0.0, w)
        E1rm.estimate(w, reps, formula)?.let { bestE1rmKg = maxOf(bestE1rmKg ?: 0.0, it) }
        bestSetVolumeKg = maxOf(bestSetVolumeKg ?: 0.0, w * reps)
    }

    fun addSessionVolume(volumeKg: Double) {
        if (volumeKg > 0) bestSessionVolumeKg = maxOf(bestSessionVolumeKg ?: 0.0, volumeKg)
    }

    val isEmpty: Boolean get() = repsAt.isEmpty()

    fun copy(): ExerciseBests = ExerciseBests().also {
        it.heaviestKg = heaviestKg
        it.bestE1rmKg = bestE1rmKg
        it.bestSetVolumeKg = bestSetVolumeKg
        it.bestSessionVolumeKg = bestSessionVolumeKg
        it.repsAt.putAll(repsAt)
    }

    private fun grams(kg: Double): Long = Math.round(kg * 1000)
}

/**
 * PR engine (SPEC F9.2). Pure function of the set history, so caches (`set_log.isPr`) can always be
 * recomputed after a past session is edited or deleted.
 *
 * Rules:
 * - Only completed working sets with reps > 0 count. Weight PRs need weight > 0; rep PRs also work for
 *   bodyweight sets (no weight = 0).
 * - The first session of an exercise sets the baseline and is never a PR.
 * - A session is compared with all EARLIER sessions; inside a session only the best set per kind counts
 *   (rep PRs: the best set per weight).
 * - Rep PR at weight w = more reps than ever done at w or heavier (so it isn't a heaviest-weight PR).
 */
object Records {
    private const val EPS = 1e-6

    fun counts(set: LoggedSet): Boolean = set.setType.isWorking && (set.reps ?: 0) > 0

    /** All PR hits over the whole history, oldest first. */
    fun compute(sets: List<LoggedSet>, formula: E1rmFormula): List<PrHit> {
        val bests = HashMap<Long, ExerciseBests>()
        val hits = mutableListOf<PrHit>()
        sets.filter(::counts)
            .groupBy { it.sessionId }.values
            .sortedWith(compareBy({ it.first().sessionStartedAt }, { it.first().sessionId }))
            .forEach { session ->
                session.groupBy { it.exerciseId }.forEach { (exId, exSets) ->
                    val b = bests.getOrPut(exId) { ExerciseBests() }
                    if (!b.isEmpty) hits += sessionHits(exSets, b, formula)
                    exSets.forEach { b.add(it, formula) }
                    b.addSessionVolume(volume(exSets))
                }
            }
        return hits
    }

    /** Bests from [sets] (any order), e.g. everything before the current session. */
    fun bests(sets: List<LoggedSet>, formula: E1rmFormula): Map<Long, ExerciseBests> {
        val out = HashMap<Long, ExerciseBests>()
        sets.filter(::counts).groupBy { it.exerciseId }.forEach { (exId, exSets) ->
            val b = out.getOrPut(exId) { ExerciseBests() }
            exSets.forEach { b.add(it, formula) }
            exSets.groupBy { it.sessionId }.values.forEach { b.addSessionVolume(volume(it)) }
        }
        return out
    }

    /** PRs of one exercise's sets in one session vs [prior] bests (empty prior → none). */
    fun sessionHits(sessionSets: List<LoggedSet>, prior: ExerciseBests?, formula: E1rmFormula): List<PrHit> {
        val sets = sessionSets.filter(::counts).sortedBy { it.order }
        if (prior == null || prior.isEmpty || sets.isEmpty()) return emptyList()
        val first = sets.first()
        fun hit(kind: PrKind, value: Double, s: LoggedSet?) =
            PrHit(first.exerciseId, first.sessionId, kind, value, s?.weightKg, s?.reps, s?.setId, first.sessionStartedAt)
        val weighted = sets.filter { (it.weightKg ?: 0.0) > 0.0 }
        val hits = mutableListOf<PrHit>()

        weighted.maxWithOrNull(compareBy<LoggedSet> { it.weightKg!! }.thenBy { it.reps!! })?.let { s ->
            if (s.weightKg!! > (prior.heaviestKg ?: 0.0) + EPS) hits += hit(PrKind.HEAVIEST_WEIGHT, s.weightKg, s)
        }
        weighted.mapNotNull { s -> E1rm.estimate(s.weightKg!!, s.reps!!, formula)?.let { s to it } }
            .maxByOrNull { it.second }
            ?.let { (s, e) -> if (prior.bestE1rmKg != null && e > prior.bestE1rmKg!! + EPS) hits += hit(PrKind.BEST_E1RM, e, s) }
        sets.groupBy { Math.round((it.weightKg ?: 0.0) * 1000) }.values.forEach { atWeight ->
            val s = atWeight.maxBy { it.reps!! }
            val before = prior.mostRepsAtOrAbove(s.weightKg ?: 0.0)
            if (before != null && s.reps!! > before) hits += hit(PrKind.REP_PR, (s.weightKg ?: 0.0), s)
        }
        weighted.maxByOrNull { it.weightKg!! * it.reps!! }?.let { s ->
            val v = s.weightKg!! * s.reps!!
            if (prior.bestSetVolumeKg != null && v > prior.bestSetVolumeKg!! + EPS) hits += hit(PrKind.BEST_SET_VOLUME, v, s)
        }
        val sessionVolume = volume(sets)
        if (prior.bestSessionVolumeKg != null && sessionVolume > prior.bestSessionVolumeKg!! + EPS) {
            hits += hit(PrKind.BEST_SESSION_VOLUME, sessionVolume, null)
        }
        return hits
    }

    /**
     * Live check when a set is ticked (F4.12): does [set] beat history ([prior]) and every other completed
     * set of this exercise in this session ([sessionOthers])? Session volume isn't checked live.
     */
    fun liveKinds(set: LoggedSet, prior: ExerciseBests?, sessionOthers: List<LoggedSet>, formula: E1rmFormula): List<PrKind> {
        if (!counts(set) || prior == null || prior.isEmpty) return emptyList()
        val b = prior.copy()
        sessionOthers.filter { counts(it) && it.setId != set.setId }.forEach { b.add(it, formula) }
        val w = set.weightKg ?: 0.0
        val reps = set.reps!!
        val kinds = mutableListOf<PrKind>()
        if (w > 0) {
            if (w > (b.heaviestKg ?: 0.0) + EPS) kinds += PrKind.HEAVIEST_WEIGHT
            val e = E1rm.estimate(w, reps, formula)
            if (e != null && b.bestE1rmKg != null && e > b.bestE1rmKg!! + EPS) kinds += PrKind.BEST_E1RM
        }
        val before = b.mostRepsAtOrAbove(w)
        if (before != null && reps > before) kinds += PrKind.REP_PR
        if (w > 0 && b.bestSetVolumeKg != null && w * reps > b.bestSetVolumeKg!! + EPS) kinds += PrKind.BEST_SET_VOLUME
        return kinds
    }

    fun volume(sets: List<LoggedSet>): Double = sets.filter(::counts).sumOf { (it.weightKg ?: 0.0) * it.reps!! }
}

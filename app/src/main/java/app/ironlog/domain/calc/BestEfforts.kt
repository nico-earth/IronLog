package app.ironlog.domain.calc

import app.ironlog.domain.model.ActivityType

/** One standard running distance for PRs (F7.14). */
data class EffortDistance(val meters: Double, val label: String)

/** Fastest time over [distanceM] somewhere inside one activity. */
data class Effort(val distanceM: Double, val durationSec: Double)

/**
 * Running PRs (F7.14, M5): the fastest stretch of each standard distance inside a GPS track, on moving time (pauses
 * don't count, same as the best km).
 */
object BestEfforts {
    val DISTANCES = listOf(
        EffortDistance(1_000.0, "1 km"),
        EffortDistance(1_609.344, "1 mile"),
        EffortDistance(5_000.0, "5K"),
        EffortDistance(10_000.0, "10K"),
        EffortDistance(21_097.5, "Half marathon"),
        EffortDistance(42_195.0, "Marathon"),
    )

    fun label(distanceM: Double): String =
        DISTANCES.firstOrNull { kotlin.math.abs(it.meters - distanceM) < 1.0 }?.label ?: "%.0f m".format(distanceM)

    fun compute(track: List<TrackPoint>): List<Effort> {
        val tl = TrackMath.timeline(track)
        return DISTANCES.mapNotNull { d -> TrackMath.bestEffortSec(tl, d.meters)?.let { Effort(d.meters, it) } }
    }

    /**
     * Which of [efforts] beat every earlier one at the same distance ([earlierBest]: distance → fastest seconds
     * before this activity). The first effort at a distance counts as a PR only when there were earlier runs,
     * so a first-ever run doesn't shout "PR" at every distance.
     */
    fun newPrs(efforts: List<Effort>, earlierBest: Map<Double, Double>, hadEarlierRuns: Boolean): List<Effort> = efforts.filter { e ->
        val before = earlierBest.entries.firstOrNull { kotlin.math.abs(it.key - e.distanceM) < 1.0 }?.value
        if (before == null) hadEarlierRuns else e.durationSec < before
    }
}

/** One effort of a finished run, with when the run started (for "PR at the time"). */
data class RunEffort(val activityId: Long, val startedAt: Long, val distanceM: Double, val durationSec: Double)

/** An effort as shown on a run: [isPr] = faster than every earlier run at that distance. */
data class FlaggedEffort(val distanceM: Double, val durationSec: Double, val isPr: Boolean)

object RunningPrs {
    /** Fastest effort per standard distance among [all] (finished runs only), shortest distance first. */
    fun best(all: List<RunEffort>): List<RunEffort> =
        all.groupBy { BestEfforts.label(it.distanceM) }.values.map { g -> g.minWith(compareBy({ it.durationSec }, { it.startedAt })) }
            .sortedBy { it.distanceM }

    /** This activity's efforts, flagged as PRs when they beat every run before it ([isRun] false: never a PR). */
    fun flag(mine: List<Effort>, startedAt: Long, isRun: Boolean, all: List<RunEffort>): List<FlaggedEffort> {
        val earlier = all.filter { it.startedAt < startedAt }
        val earlierBest = earlier.groupBy { it.distanceM }.mapValues { (_, v) -> v.minOf { it.durationSec } }
        val prs = if (isRun) BestEfforts.newPrs(mine, earlierBest, earlier.isNotEmpty()).toSet() else emptySet()
        return mine.sortedBy { it.distanceM }.map { FlaggedEffort(it.distanceM, it.durationSec, it in prs) }
    }
}

/** GPX <type> text (Strava, Garmin, Komoot, our own export, …) → activity type; null = not recognised. */
object GpxTypes {
    fun of(type: String?, name: String?): ActivityType? {
        val text = listOfNotNull(type, name).joinToString(" ").lowercase()
        return when {
            text.isBlank() -> null
            listOf("run", "jog", "laufen", "course").any { it in text } -> ActivityType.RUN
            listOf("hik", "wander", "randonn").any { it in text } -> ActivityType.HIKE
            listOf("walk", "marche", "gehen").any { it in text } -> ActivityType.WALK
            listOf("ride", "cycl", "bik", "velo", "vélo").any { it in text } -> ActivityType.RIDE
            else -> null
        }
    }
}

package app.ironlog.domain.calc

import app.ironlog.domain.model.PastSet
import app.ironlog.domain.model.SetType
import app.ironlog.domain.model.WeightUnit

/** Routine target for one set (SPEC §5.2 routine_set). */
data class SetTarget(
    val setType: SetType = SetType.WORKING,
    val repsMin: Int? = null,
    val repsMax: Int? = null,
    val weightKg: Double? = null,
    val rpe: Double? = null,
    val durationSec: Int? = null,
    val distanceM: Double? = null,
) {
    val fixedReps: Int? get() = if (repsMin != null && repsMin == repsMax) repsMin else null
}

data class PrefillValues(
    val weightKg: Double?,
    val reps: Int?,
    val durationSec: Int?,
    val distanceM: Double?,
    /** Last time's per-side values (Dec 2026), when that set was logged with a weight per side. */
    val left: Side? = null,
    val right: Side? = null,
    /** Last time's left and right times, when that set was timed per side. */
    val times: SideTimes? = null,
)

/**
 * Prefill for a set row (SPEC F4.1): routine target if fixed -> last session's same set
 * -> last session's last working set -> empty. Applied independently to weight and reps.
 */
object Prefill {

    fun forSet(setIndex: Int, target: SetTarget?, lastSession: List<PastSet>): PrefillValues {
        val same = lastSession.firstOrNull { it.setIndex == setIndex }
        val lastWorking = lastSession.filter { it.setType.isWorking }.maxByOrNull { it.setIndex }
        // Per-side loads (e.g. a lighter dumbbell on an injured arm) carry over as they were, from the same set
        // or else the last working set, so the next workout starts where that side left off.
        val sided = listOfNotNull(same, lastWorking).firstOrNull { it.weightLeftKg != null && it.weightRightKg != null }
        val timed = (same?.takeIf { it.durationSec != null } ?: lastWorking)
            ?.takeIf { target?.durationSec == null && (it.durationLeftSec != null || it.durationRightSec != null) }
        return PrefillValues(
            times = timed?.let { SideTimes(it.durationLeftSec, it.durationRightSec) },
            left = sided?.let { Side(it.weightLeftKg, it.repsLeft ?: it.reps) },
            right = sided?.let { Side(it.weightRightKg, it.repsRight ?: it.reps) },
            weightKg = target?.weightKg ?: same?.weightKg ?: lastWorking?.weightKg,
            reps = target?.fixedReps ?: same?.reps ?: lastWorking?.reps,
            durationSec = target?.durationSec ?: same?.durationSec ?: lastWorking?.durationSec,
            distanceM = target?.distanceM ?: same?.distanceM ?: lastWorking?.distanceM,
        )
    }

    /** "previous" column text for a set index, e.g. "80 × 8" (display unit). */
    fun previousLabel(setIndex: Int, lastSession: List<PastSet>, unit: WeightUnit): String {
        val p = lastSession.firstOrNull { it.setIndex == setIndex } ?: return ""
        return SetFormat.compact(p, unit)
    }
}

object SetFormat {
    /** "80 × 8", "BW × 12", "1:30", "5 km · 30:00" (distance shown in meters/1000 here; UI formats units). */
    fun compact(p: PastSet, unit: WeightUnit): String = when {
        p.weightLeftKg != null && p.weightRightKg != null && (p.weightLeftKg != p.weightRightKg || p.repsLeft != p.repsRight) ->
            "L ${Units.formatWeight(p.weightLeftKg, unit)} × ${p.repsLeft ?: p.reps} · " +
                "R ${Units.formatWeight(p.weightRightKg, unit)} × ${p.repsRight ?: p.reps}"
        p.weightKg != null && p.reps != null -> "${Units.formatWeight(p.weightKg, unit)} × ${repsText(p)}"
        p.reps != null && p.durationSec != null -> "${repsText(p)} reps · ${timeText(p)}"
        p.reps != null -> "${repsText(p)} reps"
        p.durationSec != null -> timeText(p)
        else -> ""
    }

    /** "0:45", or "L 0:45 · R 1:00" for a set timed left and right. */
    private fun timeText(p: PastSet): String = when {
        p.durationLeftSec != p.durationRightSec -> listOfNotNull(
            p.durationLeftSec?.let { "L ${Units.formatDuration(it.toLong())}" },
            p.durationRightSec?.let { "R ${Units.formatDuration(it.toLong())}" },
        ).joinToString(" · ")
        else -> Units.formatDuration((p.durationSec ?: 0).toLong())
    }

    /** "10" or, for a set logged per side, "10/9" (left/right). */
    fun repsText(p: PastSet): String =
        if (p.repsLeft != null && p.repsRight != null && p.repsLeft != p.repsRight) "${p.repsLeft}/${p.repsRight}" else "${p.reps}"

    /**
     * Last-performance subtitle (SPEC F2.2): "3 × 8 @ 80 lb" when all working sets match,
     * else "3 sets · top 80 lb × 8".
     */
    fun lastPerformance(sets: List<PastSet>, unit: WeightUnit): String {
        val working = sets.filter { it.setType.isWorking }.ifEmpty { sets }
        if (working.isEmpty()) return ""
        val first = working.first()
        val allSame = working.all {
            it.weightKg == first.weightKg && it.reps == first.reps &&
                (it.reps != null || it.durationSec == first.durationSec)
        }
        return when {
            allSame && first.weightKg != null && first.reps != null ->
                "${working.size} × ${first.reps} @ ${Units.formatWeight(first.weightKg, unit, withUnit = true)}"
            allSame && first.reps != null -> "${working.size} × ${first.reps}"
            allSame && first.durationSec != null -> "${working.size} × ${Units.formatDuration(first.durationSec.toLong())}"
            else -> {
                val top = working.filter { it.weightKg != null }.maxWithOrNull(
                    compareBy<PastSet> { it.weightKg ?: 0.0 }.thenBy { it.reps ?: 0 },
                )
                if (top?.weightKg != null) {
                    "${working.size} sets · top ${Units.formatWeight(top.weightKg, unit, withUnit = true)} × ${top.reps ?: 0}"
                } else {
                    val best = working.filter { it.reps == null }.mapNotNull { it.durationSec }.maxOrNull()
                    "${working.size} sets" + best?.let { " · up to ${Units.formatDuration(it.toLong())}" }.orEmpty()
                }
            }
        }
    }
}

package app.ironlog.domain.calc.jefit

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

enum class JefitUnits { METRIC, IMPERIAL }

/**
 * Units over time. Jefit stores numbers in whatever unit the account used when they were logged, so an account
 * switched from kg to lb has both in one file. Lifts and cardio before [switchDay] use [before], the rest [after];
 * no [switchDay] means one unit throughout. Body weight switched on its own day ([bodySwitchDay], the first
 * weigh-in in the new unit), which can be weeks before the lifts.
 */
data class UnitEra(
    val before: JefitUnits,
    val switchDay: LocalDate?,
    val after: JefitUnits,
    val bodySwitchDay: LocalDate? = switchDay,
) {
    fun at(date: LocalDate): JefitUnits = if (switchDay != null && date.isBefore(switchDay)) before else after

    fun bodyAt(date: LocalDate): JefitUnits = if (bodySwitchDay != null && date.isBefore(bodySwitchDay)) before else after
}

/** [zone] applies from [from] (inclusive) until the next span. The first span starts at [LocalDate.MIN]. */
data class ZoneSpan(val from: LocalDate, val zone: ZoneId)

data class JefitEras(val units: UnitEra, val zones: List<ZoneSpan>) {
    fun zoneAt(date: LocalDate): ZoneId = zones.lastOrNull { !date.isBefore(it.from) }?.zone ?: zones.first().zone
}

/**
 * Guesses [JefitEras] from the file; the import wizard shows the result and lets the user correct it.
 * - Units: a body-weight jump of ×1.8 or more between two weigh-ins brackets the switch (lifts may lag up to 90 days).
 *   The switch day is the first training day after the last "metric day": one where kg-looking weights (not a
 *   multiple of 2.5, e.g. 9.1 or 13.5: kg readings of lb weight stacks) are at least a quarter of the sets.
 * - Time zones: PROFILE and NOTES `logTime` is local midnight of `mydate`, which gives the UTC offset on those days.
 *   Consecutive offsets are matched to the first candidate zone whose rules (incl. daylight saving) fit them all;
 *   the switch day between two zones is the one that puts the most exercise logs on their Jefit date.
 */
object JefitHistory {
    private const val JUMP = 1.8
    private const val LIFT_LAG_DAYS = 90L
    private const val MIN_RUN_POINTS = 3
    private const val MIN_METRIC_SETS = 2
    private const val METRIC_DAY_SHARE = 0.25
    private const val HALF_HOUR_SEC = 1800L
    private const val MAX_OFFSET_SEC = 14 * 3600L
    private const val LB_STEP_X2 = 5.0
    private const val SEC_PER_DAY = 86_400L

    /** Preference order when several zones fit (same offsets): first wins. */
    val CANDIDATE_ZONES: List<ZoneId> = listOf(
        "America/New_York", "America/Chicago", "America/Denver", "America/Phoenix", "America/Los_Angeles",
        "America/Anchorage", "Pacific/Honolulu", "America/Halifax", "America/Sao_Paulo", "Europe/London",
        "Europe/Berlin", "Europe/Helsinki", "Europe/Moscow", "Asia/Dubai", "Asia/Kolkata", "Asia/Bangkok",
        "Asia/Singapore", "Asia/Tokyo", "Australia/Perth", "Australia/Brisbane", "Australia/Sydney", "Pacific/Auckland",
        "UTC",
    ).map(ZoneId::of)

    fun detect(data: JefitData, fallbackZone: ZoneId): JefitEras =
        JefitEras(detectUnits(data), detectZones(data, fallbackZone))

    fun detectUnits(data: JefitData): UnitEra {
        val now = if (data.massUnitNow.contains("kg", ignoreCase = true)) JefitUnits.METRIC else JefitUnits.IMPERIAL
        val before = if (now == JefitUnits.METRIC) JefitUnits.IMPERIAL else JefitUnits.METRIC
        val weights = data.body.mapNotNull { b -> b.values["weight"]?.let { b.date to it } }.sortedBy { it.first }
        val jump = weights.zipWithNext().lastOrNull { (a, b) ->
            val ratio = b.second / a.second
            if (now == JefitUnits.IMPERIAL) ratio >= JUMP else ratio <= 1 / JUMP
        } ?: return UnitEra(now, null, now)
        val (from, to) = jump.first.first to jump.second.first
        // Body weight and lifts were not always switched on the same day, so look a little past the weigh-in.
        val until = to.plusDays(LIFT_LAG_DAYS)
        val window = data.logs.filter { it.date.isAfter(from) && !it.date.isAfter(until) }
        val days = window.groupBy { it.date }.mapValues { (_, logs) ->
            logs.flatMap { log ->
                log.logs.split(',').mapNotNull { t -> t.trim().substringBefore('x', "").toDoubleOrNull()?.takeIf { it > 1 } }
            }
        }.toSortedMap()
        // Round numbers (45, 50) occur in both units; a day counts as metric when kg-looking weights are a real share.
        val metricDays = days.filter { (_, w) ->
            val metric = w.count(::isMetricLooking)
            metric >= MIN_METRIC_SETS && metric >= w.size * METRIC_DAY_SHARE
        }.keys
        val switchDay = if (before == JefitUnits.METRIC) {
            metricDays.lastOrNull()?.let { last -> days.keys.firstOrNull { it.isAfter(last) } ?: last.plusDays(1) } ?: to
        } else {
            metricDays.firstOrNull() ?: to
        }
        return UnitEra(before, switchDay, now, bodySwitchDay = to)
    }

    /** kg readings of lb stacks (4.5, 9.1, 13.6) are rarely multiples of 2.5; lb loads almost always are. */
    fun isMetricLooking(weight: Double): Boolean = (weight * 2) % LB_STEP_X2 != 0.0

    fun detectZones(data: JefitData, fallback: ZoneId): List<ZoneSpan> {
        val points = (data.body.map { it.date to it.logTime } + data.notes.map { it.date to it.logTime })
            .mapNotNull { (date, t) ->
                t ?: return@mapNotNull null
                val offset = date.toEpochDay() * SEC_PER_DAY - t
                if (offset % HALF_HOUR_SEC == 0L && offset in -MAX_OFFSET_SEC..MAX_OFFSET_SEC) date to offset.toInt() else null
            }
            .distinct()
            .sortedBy { it.first }
        if (points.isEmpty()) return listOf(ZoneSpan(LocalDate.MIN, fallback))
        val runs = runs(points)
        val spans = mutableListOf(ZoneSpan(LocalDate.MIN, runs.first().zone))
        for ((prev, next) in runs.zipWithNext()) {
            spans += ZoneSpan(switchDay(data.logs, prev, next), next.zone)
        }
        return spans
    }

    private data class Run(val first: LocalDate, val last: LocalDate, val zone: ZoneId, val points: Int = 1)

    private fun fits(date: LocalDate, offsetSec: Int): List<ZoneId> =
        CANDIDATE_ZONES.filter { it.rules.getOffset(date.atStartOfDay()).totalSeconds == offsetSec }
            .ifEmpty { listOf(ZoneOffset.ofTotalSeconds(offsetSec)) }

    /** Groups consecutive points that one zone explains; short stretches between two runs of the same zone are dropped. */
    private fun runs(points: List<Pair<LocalDate, Int>>): List<Run> {
        val out = mutableListOf<Run>()
        var zones = fits(points[0].first, points[0].second)
        var first = points[0].first
        var last = first
        var count = 1
        for (i in 1 until points.size) {
            val (date, offset) = points[i]
            val both = zones.intersect(fits(date, offset).toSet()).toList()
            if (both.isNotEmpty()) {
                zones = both
                last = date
                count++
            } else {
                out += Run(first, last, zones.first(), count)
                zones = fits(date, offset)
                first = date
                last = date
                count = 1
            }
        }
        out += Run(first, last, zones.first(), count)
        // A short stretch between two runs of the same zone is a trip or a mis-set phone clock: ignore it.
        val kept = out.filterIndexed { i, r ->
            val prev = out.getOrNull(i - 1)
            val next = out.getOrNull(i + 1)
            !(r.points < MIN_RUN_POINTS && prev != null && next != null && prev.zone == next.zone)
        }
        // Merge neighbours that ended up with the same zone.
        return kept.fold(mutableListOf()) { acc, r ->
            val prev = acc.lastOrNull()
            if (prev != null && prev.zone == r.zone) {
                acc[acc.lastIndex] = prev.copy(last = r.last, points = prev.points + r.points)
            } else {
                acc += r
            }
            acc
        }
    }

    private fun switchDay(logs: List<JLog>, prev: Run, next: Run): LocalDate {
        val gap = logs.filter { it.date.isAfter(prev.last) && !it.date.isAfter(next.first) && it.logTime != null }
        val candidates = (gap.map { it.date } + next.first).distinct().sorted()
        return candidates.maxByOrNull { day ->
            gap.count { log ->
                val zone = if (log.date.isBefore(day)) prev.zone else next.zone
                Instant.ofEpochSecond(log.logTime!!).atZone(zone).toLocalDate() == log.date
            } * candidates.size - candidates.indexOf(day)
        } ?: next.first
    }
}

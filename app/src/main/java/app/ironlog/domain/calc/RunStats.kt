package app.ironlog.domain.calc

import java.time.DayOfWeek
import java.time.LocalDate

/** One finished GPS activity, as the running stats need it (F9.7, F7.14). */
data class RunStat(
    val date: LocalDate,
    val isRun: Boolean,
    val distanceM: Double,
    val movingSec: Long,
    val avgPaceSecPerKm: Double?,
    val bestKmSec: Double?,
)

data class WeekDistance(val weekStart: LocalDate, val distanceM: Double, val count: Int)

data class RunRecords(val longestM: Double?, val fastestKmSec: Double?, val totalM: Double, val runs: Int)

object RunStats {
    /** Distance per week for the last [weeks] weeks, oldest first; empty weeks are 0. All activity types count. */
    fun weeklyDistance(runs: List<RunStat>, weeks: Int, firstDay: DayOfWeek, today: LocalDate): List<WeekDistance> {
        val current = ProgressCalc.weekStart(today, firstDay)
        val byWeek = runs.groupBy { ProgressCalc.weekStart(it.date, firstDay) }
        return (weeks - 1 downTo 0).map { back ->
            val start = current.minusWeeks(back.toLong())
            val list = byWeek[start].orEmpty()
            WeekDistance(start, list.sumOf { it.distanceM }, list.size)
        }
    }

    /**
     * Pace trend: average pace (sec/km) of each run (type Run only, ≥ [MIN_TREND_M]) in date order, last [limit].
     * Short runs and walks would make the line jump around without saying anything about running fitness.
     */
    fun paceTrend(runs: List<RunStat>, limit: Int = TREND_RUNS): List<Pair<LocalDate, Double>> =
        runs.filter { it.isRun && it.distanceM >= MIN_TREND_M }
            .mapNotNull { r -> r.avgPaceSecPerKm?.takeIf { it.isFinite() && it > 0 }?.let { r.date to it } }
            .sortedBy { it.first }
            .takeLast(limit)

    /** F7.14 subset: longest run and fastest km come straight from the stored summaries (no point scan). */
    fun records(runs: List<RunStat>): RunRecords {
        val onlyRuns = runs.filter { it.isRun }
        return RunRecords(
            longestM = onlyRuns.maxOfOrNull { it.distanceM }?.takeIf { it > 0 },
            fastestKmSec = onlyRuns.mapNotNull { it.bestKmSec }.filter { it > 0 }.minOrNull(),
            totalM = onlyRuns.sumOf { it.distanceM },
            runs = onlyRuns.size,
        )
    }

    const val MIN_TREND_M = 1_000.0
    const val TREND_RUNS = 20
}

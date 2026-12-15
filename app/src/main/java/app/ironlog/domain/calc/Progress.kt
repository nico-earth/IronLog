package app.ironlog.domain.calc

import app.ironlog.domain.model.E1rmFormula
import app.ironlog.domain.model.Muscle
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** Chart ranges on exercise detail (SPEC F9.3). */
enum class ChartRange(val label: String, private val months: Long?) {
    M3("3M", 3),
    M6("6M", 6),
    Y1("1Y", 12),
    ALL("All", null),
    ;

    /** First date included, or null for everything. */
    fun cutoff(today: LocalDate): LocalDate? = months?.let { today.minusMonths(it) }
}

/** One session of one exercise, for the exercise charts (F9.3). Values in kg. */
data class SessionPoint(
    val sessionId: Long,
    val date: LocalDate,
    val bestE1rmKg: Double?,
    val topSetKg: Double?,
    val volumeKg: Double,
)

data class SessionStat(val date: LocalDate, val volumeKg: Double)

data class WeekBucket(val weekStart: LocalDate, val sessions: Int, val volumeKg: Double)

/** A completed working set of [exerciseId] on [date] (weekly muscle sets, F9.4). */
data class MuscleSet(val date: LocalDate, val exerciseId: Long)

data class MuscleVolume(val muscle: Muscle, val thisWeek: Double, val avg4Weeks: Double)

data class DatedValue(val date: LocalDate, val value: Double)

/** Progress maths (SPEC F9.3–F9.6). Pure functions; dates are already local to each session's zone. */
object ProgressCalc {
    const val AVERAGE_WEEKS = 4

    fun weekStart(date: LocalDate, firstDay: DayOfWeek): LocalDate = date.with(TemporalAdjusters.previousOrSame(firstDay))

    /** Per session: best e1RM, heaviest working set and volume (working sets only), oldest first. */
    fun exerciseSeries(sets: List<LoggedSet>, dateOf: (LoggedSet) -> LocalDate, formula: E1rmFormula): List<SessionPoint> =
        sets.filter(Records::counts)
            .groupBy { it.sessionId }.values
            .sortedBy { it.first().sessionStartedAt }
            .map { s ->
                val weighted = s.filter { (it.weightKg ?: 0.0) > 0 }
                SessionPoint(
                    sessionId = s.first().sessionId,
                    date = dateOf(s.first()),
                    bestE1rmKg = weighted.mapNotNull { E1rm.estimate(it.weightKg!!, it.reps!!, formula) }.maxOrNull(),
                    topSetKg = weighted.maxOfOrNull { it.weightKg!! },
                    volumeKg = Records.volume(s),
                )
            }

    fun inRange(points: List<SessionPoint>, range: ChartRange, today: LocalDate): List<SessionPoint> {
        val from = range.cutoff(today) ?: return points
        return points.filter { !it.date.isBefore(from) }
    }

    /** Last [weeks] weeks including the current one, oldest first, empty weeks included (F9.5). */
    fun weeklyBuckets(sessions: List<SessionStat>, weeks: Int, firstDay: DayOfWeek, today: LocalDate): List<WeekBucket> {
        val current = weekStart(today, firstDay)
        val byWeek = sessions.groupBy { weekStart(it.date, firstDay) }
        return (weeks - 1 downTo 0).map { back ->
            val start = current.minusWeeks(back.toLong())
            val list = byWeek[start].orEmpty()
            WeekBucket(start, list.size, list.sumOf { it.volumeKg })
        }
    }

    /**
     * Current streak in weeks with at least [minPerWeek] sessions (F9.5). The current week counts once it
     * reaches the goal; until then it doesn't break the streak (the week isn't over).
     */
    fun streakWeeks(sessionDates: List<LocalDate>, minPerWeek: Int, firstDay: DayOfWeek, today: LocalDate): Int {
        if (minPerWeek <= 0) return 0
        val perWeek = sessionDates.groupingBy { weekStart(it, firstDay) }.eachCount()
        var week = weekStart(today, firstDay)
        var streak = 0
        if ((perWeek[week] ?: 0) >= minPerWeek) streak++
        week = week.minusWeeks(1)
        while ((perWeek[week] ?: 0) >= minPerWeek) {
            streak++
            week = week.minusWeeks(1)
        }
        return streak
    }

    /**
     * Hard working sets per muscle (F9.4): each set counts 1 for every primary muscle of its exercise and
     * [secondaryWeight] (default 0.5) for every secondary one. Returns this week vs the average of the
     * previous [AVERAGE_WEEKS] full weeks, muscles with any volume only, biggest first.
     */
    fun weeklyMuscleSets(
        sets: List<MuscleSet>,
        primary: Map<Long, Set<Muscle>>,
        secondary: Map<Long, Set<Muscle>>,
        secondaryWeight: Double,
        firstDay: DayOfWeek,
        today: LocalDate,
    ): List<MuscleVolume> {
        val current = weekStart(today, firstDay)
        val avgFrom = current.minusWeeks(AVERAGE_WEEKS.toLong())
        val thisWeek = HashMap<Muscle, Double>()
        val previous = HashMap<Muscle, Double>()
        for (s in sets) {
            val target = when {
                !s.date.isBefore(current) && !s.date.isAfter(current.plusDays(6)) -> thisWeek
                !s.date.isBefore(avgFrom) && s.date.isBefore(current) -> previous
                else -> continue
            }
            val prim = primary[s.exerciseId].orEmpty()
            prim.forEach { target.merge(it, 1.0, Double::plus) }
            (secondary[s.exerciseId].orEmpty() - prim).forEach { target.merge(it, secondaryWeight, Double::plus) }
        }
        return (thisWeek.keys + previous.keys)
            .map { MuscleVolume(it, thisWeek[it] ?: 0.0, (previous[it] ?: 0.0) / AVERAGE_WEEKS) }
            .sortedWith(compareByDescending<MuscleVolume> { it.thisWeek }.thenByDescending { it.avg4Weeks }.thenBy { it.muscle.ordinal })
    }

    /**
     * [days]-day moving average (F9.6): first one mean value per day, then for each day with data the
     * mean of the daily values in the window ending that day.
     */
    fun movingAverage(points: List<DatedValue>, days: Int = 7): List<DatedValue> {
        val daily = points.groupBy { it.date }.map { (d, v) -> DatedValue(d, v.map { it.value }.average()) }.sortedBy { it.date }
        return daily.map { p ->
            val window = daily.filter {
                val gap = ChronoUnit.DAYS.between(it.date, p.date)
                gap in 0 until days
            }
            DatedValue(p.date, window.map { it.value }.average())
        }
    }
}

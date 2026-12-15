package app.ironlog.domain.calc

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt

/** [intake] kcal per day with food; [weights] kg, several a day allowed; [ratePct] % of body weight a week, signed. */
data class CheckInInput(
    val today: LocalDate,
    val intake: Map<LocalDate, Double>,
    val weights: List<DatedValue>,
    val targetKcal: Double,
    val ratePct: Double,
)

sealed interface CheckIn {
    /** Not enough to go on (N7.5): how many there are, to say what's missing. */
    data class Missing(val loggedDays: Int, val weighInsThisWeek: Int, val weighInsWeekBefore: Int) : CheckIn

    data class Suggestion(
        val averageKcal: Double,
        val loggedDays: Int,
        val weightKg: Double,
        /** Measured, kg a week. */
        val trendKgPerWeek: Double,
        val goalKgPerWeek: Double,
        /** What the body really uses a day, from food eaten and weight change. */
        val burnsKcal: Double,
        /** What the goal would need, before the ±150 limit. */
        val neededKcal: Double,
        val kcal: Int,
        val changeKcal: Int,
    ) : CheckIn {
        val isLimited: Boolean get() = kotlin.math.abs(neededKcal - kcal) > ROUNDING
    }
}

private const val ROUNDING = 10

/**
 * Weekly check-in (MEAL-LOGGER-SPEC N7.5): compares what was eaten with what the weight did, and suggests a target. It only
 * ever suggests. Days with less than half the target are taken as not fully logged: counting them would make the body look
 * thriftier than it is.
 */
object WeeklyCheckIn {
    const val MIN_LOGGED = 10
    const val INTAKE_DAYS = 14L
    const val MIN_WEIGH_INS = 4
    const val MAX_CHANGE = 150.0
    private const val TREND_DAYS = 21L
    private const val WEEK = 7L
    private const val KCAL_PER_KG = 7700.0
    private const val PERCENT = 100
    private const val FULL_DAY = 0.5

    fun compute(i: CheckInInput): CheckIn {
        val from = i.today.minusDays(INTAKE_DAYS)
        // Today isn't over, so it doesn't count.
        val days = i.intake.filter { (d, kcal) -> !d.isBefore(from) && d.isBefore(i.today) && kcal >= i.targetKcal * FULL_DAY }
        val daily = daily(i.weights.filter { !it.date.isAfter(i.today) })
        val thisWeek = daily.count { it.date.isAfter(i.today.minusDays(WEEK)) }
        val before = daily.count { !it.date.isAfter(i.today.minusDays(WEEK)) && it.date.isAfter(i.today.minusDays(2 * WEEK)) }
        if (days.size < MIN_LOGGED || thisWeek < MIN_WEIGH_INS || before < MIN_WEIGH_INS) {
            return CheckIn.Missing(days.size, thisWeek, before)
        }
        val recent = daily.filter { it.date.isAfter(i.today.minusDays(TREND_DAYS)) }
        val perDay = slope(recent) ?: 0.0
        val weight = recent.filter { it.date.isAfter(i.today.minusDays(WEEK)) }.map { it.value }.average()
        val average = days.values.average()
        val burns = average - perDay * KCAL_PER_KG
        val goal = weight * i.ratePct / PERCENT
        val needed = burns + goal / WEEK * KCAL_PER_KG
        val limited = needed.coerceIn(i.targetKcal - MAX_CHANGE, i.targetKcal + MAX_CHANGE)
        val kcal = (limited / ROUNDING).roundToInt() * ROUNDING
        return CheckIn.Suggestion(
            average, days.size, weight, perDay * WEEK, goal, burns, needed, kcal, (kcal - i.targetKcal).roundToInt(),
        )
    }

    private fun daily(points: List<DatedValue>): List<DatedValue> =
        points.groupBy { it.date }.map { (d, v) -> DatedValue(d, v.map { it.value }.average()) }.sortedBy { it.date }

    /** Least-squares change per day; null with fewer than two days. Less jumpy than last minus first. */
    fun slope(points: List<DatedValue>): Double? {
        val p = daily(points)
        if (p.size < 2) return null
        val x = p.map { ChronoUnit.DAYS.between(p.first().date, it.date).toDouble() }
        val mx = x.average()
        val my = p.map { it.value }.average()
        return p.indices.sumOf { (x[it] - mx) * (p[it].value - my) } / x.sumOf { (it - mx) * (it - mx) }
    }

    /** The check-in that is due: the last [day] up to today. */
    fun dueOn(today: LocalDate, day: DayOfWeek): LocalDate = today.with(TemporalAdjusters.previousOrSame(day))
}

/** Where body weight would be at the goal rate (N8.3). */
object GoalLine {
    private const val DAYS_BACK = 28L
    private const val WEEK = 7.0
    private const val PERCENT = 100

    /**
     * One value per point of [average] (the 7-day average), null before the line starts: at the first weigh-in of the last
     * 4 weeks, so it shows whether the plan works now.
     */
    fun values(average: List<DatedValue>, ratePct: Double, today: LocalDate): List<Double?> {
        val start = average.firstOrNull { !it.date.isBefore(today.minusDays(DAYS_BACK)) } ?: return average.map { null }
        val perDay = start.value * ratePct / PERCENT / WEEK
        return average.map { p ->
            if (p.date.isBefore(start.date)) null else start.value + perDay * ChronoUnit.DAYS.between(start.date, p.date)
        }
    }

    /** Change per week over the same 4 weeks; null with fewer than two weigh-ins a week apart. */
    fun actualPerWeek(points: List<DatedValue>, today: LocalDate): Double? {
        val recent = points.filter { !it.date.isBefore(today.minusDays(DAYS_BACK)) }
        val span = if (recent.isEmpty()) 0 else ChronoUnit.DAYS.between(recent.minOf { it.date }, recent.maxOf { it.date })
        return if (span < WEEK) null else WeeklyCheckIn.slope(recent)?.times(WEEK)
    }
}

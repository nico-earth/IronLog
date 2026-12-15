package app.ironlog.domain.calc

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.min
import kotlin.math.roundToInt

/** A day for the lifting-day targets (N7.4). */
enum class DayType { LIFT, OTHER }

/** One day of the active program: a workout or not, and its weekday (1 = Monday) when pinned to one. */
data class PlanDay(val isLift: Boolean, val weekday: Int? = null)

/** The active program as needed to tell planned lifting days. [current] is the rotation's next day. */
data class DayPlan(val days: List<PlanDay>, val current: Int = 0, val byWeekday: Boolean = false)

/** What was done on a day: [lifted] = a gym workout; [fromProgram] = something that moved the rotation on. */
data class DayDone(val lifted: Boolean, val fromProgram: Boolean)

/** More calories on lifting days, fewer on the others, same week in total (MEAL-LOGGER-SPEC N7.4). */
object TrainingDays {
    /** The other days never lose more than this: with 5 or 6 lifting days the extra shrinks instead. */
    private const val MAX_CUT = 0.2
    private const val WEEK = 7
    private const val PERCENT = 100.0
    private const val KCAL_G_CARB = 4
    private const val ROUND = 10

    fun week(date: LocalDate, firstDay: DayOfWeek): List<LocalDate> {
        val start = date.with(TemporalAdjusters.previousOrSame(firstDay))
        return List(WEEK) { start.plusDays(it.toLong()) }
    }

    /**
     * An own choice wins, then a logged workout. A run alone doesn't make today a non-lifting day: jogging to the gym comes
     * before the workout. What isn't done yet follows the program; past days without a workout weren't lifting days.
     */
    fun type(date: LocalDate, today: LocalDate, override: DayType?, done: Map<LocalDate, DayDone>, plan: DayPlan?): DayType = when {
        override != null -> override
        done[date]?.lifted == true -> DayType.LIFT
        date.isBefore(today) || plan == null -> DayType.OTHER
        planned(date, today, done[today], plan) -> DayType.LIFT
        else -> DayType.OTHER
    }

    private fun planned(date: LocalDate, today: LocalDate, doneToday: DayDone?, plan: DayPlan): Boolean {
        if (plan.days.isEmpty()) return false
        if (plan.byWeekday) return plan.days.any { it.isLift && it.weekday == date.dayOfWeek.value }
        val ahead = (date.toEpochDay() - today.toEpochDay()).toInt()
        // Once today's day is done the rotation already points at tomorrow's.
        val moved = doneToday?.fromProgram == true
        if (moved && ahead == 0) return false
        return plan.days[(plan.current + ahead - if (moved) 1 else 0) % plan.days.size].isLift
    }

    /** Factors on the daily target, for lifting days and for the others; their week adds up to 7 targets. */
    fun factors(liftDays: Int, boostPct: Double): Pair<Double, Double> {
        val other = WEEK - liftDays
        if (liftDays <= 0 || other <= 0) return 1.0 to 1.0
        val boost = min(boostPct / PERCENT, MAX_CUT * other / liftDays)
        return 1 + boost to 1 - boost * liftDays / other
    }

    /** [base] for a day: the difference is all carbs; protein and fat stay. */
    fun adjust(base: Nutrients, factor: Double): Nutrients {
        if (factor == 1.0) return base
        val kcal = (base.kcal * factor / ROUND).roundToInt() * ROUND.toDouble()
        return base.copy(kcal = kcal, carbsG = (base.carbsG + (kcal - base.kcal) / KCAL_G_CARB).coerceAtLeast(0.0))
    }
}

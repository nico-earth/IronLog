package app.ironlog.domain.calc

import app.ironlog.domain.model.E1rmFormula
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt

/** A diary entry as the week numbers need it. */
data class MealEntry(val date: LocalDate, val slotId: Long, val foodId: Long?, val templateId: Long?, val nutrients: Nutrients)

/** "Your usual?" (N1.7): what was logged in an empty meal on most of the last days. */
sealed interface Usual {
    data class Template(val templateId: Long) : Usual

    /** The same foods, taken with the amounts of [from], the latest such day. */
    data class SameFoods(val from: LocalDate) : Usual
}

object UsualMeal {
    const val DAYS = 5L
    private const val MIN_TIMES = 3

    /** [entries] = one meal slot's entries; only the [DAYS] days before [date] count. */
    fun find(entries: List<MealEntry>, date: LocalDate): Usual? {
        val days = entries.filter { it.date.isBefore(date) && !it.date.isBefore(date.minusDays(DAYS)) }.groupBy { it.date }
        // A template with something added by hand isn't the template any more.
        val templates = days.values.mapNotNull { l -> l.map { it.templateId }.distinct().singleOrNull() }
        most(templates)?.let { return Usual.Template(it) }
        val foods = days.filterValues { l -> l.all { it.foodId != null } }.mapValues { (_, l) -> l.map { it.foodId }.toSet() }
        val usual = most(foods.values.toList()) ?: return null
        return Usual.SameFoods(foods.filterValues { it == usual }.keys.max())
    }

    private fun <T> most(list: List<T>): T? = list.groupingBy { it }.eachCount().filterValues { it >= MIN_TIMES }.keys.firstOrNull()
}

data class FoodWeek(
    /** Per day that has entries. */
    val days: Map<LocalDate, Nutrients>,
    /** Over [averagedDays] days; null = nothing to average. */
    val average: Nutrients?,
    val averagedDays: Int,
    val proteinHit: Int,
    /** Average of each meal on the days it was logged, by slot id. */
    val slots: Map<Long, Nutrients>,
)

/** Week view of the diary (N8.1) and the weekly averages on Progress (N8.3). */
object FoodWeeks {
    /** Today isn't over, so it's left out of averages unless it's all there is. */
    private fun full(days: Set<LocalDate>, today: LocalDate): Set<LocalDate> = days.filter { it.isBefore(today) }.toSet().ifEmpty { days }

    fun summary(entries: List<MealEntry>, proteinTarget: (LocalDate) -> Double?, today: LocalDate): FoodWeek {
        val days = entries.groupBy { it.date }.mapValues { (_, l) -> l.sum() }.toSortedMap()
        val counted = full(days.keys, today)
        return FoodWeek(
            days = days,
            average = days.filterKeys { it in counted }.values.takeIf { it.isNotEmpty() }?.let { mean(it) },
            averagedDays = counted.size,
            proteinHit = days.count { (d, n) -> proteinTarget(d)?.let { n.proteinG.roundToInt() >= it.roundToInt() } == true },
            slots = entries.filter { it.date in counted }.groupBy { it.slotId }.mapValues { (_, l) ->
                mean(l.groupBy { it.date }.values.map { it.sum() })
            },
        )
    }

    private fun List<MealEntry>.sum(): Nutrients = fold(Nutrients()) { acc, e -> acc + e.nutrients }

    private fun mean(l: Collection<Nutrients>): Nutrients = l.fold(Nutrients()) { acc, n -> acc + n } * (1.0 / l.size)

    /** Average kcal of the logged days of each of the last [weeks] weeks, oldest first; null = nothing logged. */
    fun weeklyAverages(
        kcal: Map<LocalDate, Double>,
        weeks: Int,
        firstDay: DayOfWeek,
        today: LocalDate,
    ): List<Pair<LocalDate, Double?>> {
        val counted = full(kcal.keys, today)
        val current = today.with(TemporalAdjusters.previousOrSame(firstDay))
        val byWeek = kcal.filterKeys { it in counted }.entries.groupBy { it.key.with(TemporalAdjusters.previousOrSame(firstDay)) }
        return List(weeks) { current.minusWeeks((weeks - 1L) - it) }
            .map { w -> w to byWeek[w]?.map { it.value }?.average() }
    }
}

/** Best estimated max of a lift in the last 4 weeks against the 4 weeks before. */
data class LiftTrend(val exerciseId: Long, val beforeKg: Double, val nowKg: Double)

/** The lifts trained most, for "weight up, strength up?" next to body weight (N8.3). */
object KeyLifts {
    private const val DAYS = 28L
    private const val COUNT = 3
    private const val MIN_SESSIONS = 2

    fun find(sets: List<TrainingSet>, formula: E1rmFormula, today: LocalDate): List<LiftTrend> {
        val middle = today.minusDays(DAYS)
        val recent = sets.filter { (it.weightKg ?: 0.0) > 0 && it.date.isAfter(today.minusDays(2 * DAYS)) && !it.date.isAfter(today) }
        fun best(l: List<TrainingSet>) = l.mapNotNull { s -> s.weightKg?.let { E1rm.estimate(it, s.reps, formula) } }.maxOrNull()
        return recent.groupBy { it.exerciseId }.mapNotNull { (id, l) ->
            val (now, before) = l.partition { it.date.isAfter(middle) }
            val sessions = l.map { it.sessionId }.distinct().size
            if (sessions < MIN_SESSIONS) return@mapNotNull null
            LiftTrend(id, best(before) ?: return@mapNotNull null, best(now) ?: return@mapNotNull null) to sessions
        }.sortedWith(
            compareByDescending<Pair<LiftTrend, Int>> {
                it.second
            }.thenByDescending { it.first.nowKg }
        ).take(COUNT).map { it.first }
    }
}

package app.ironlog.data.food

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.ironlog.data.db.BodyMetricDao
import app.ironlog.data.db.NutritionDao
import app.ironlog.data.db.NutritionDayEntity
import app.ironlog.data.db.NutritionTargetEntity
import app.ironlog.data.db.ProgramDao
import app.ironlog.data.db.ProgramWithDays
import app.ironlog.data.db.TargetDao
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.TimeSource
import app.ironlog.domain.calc.CheckIn
import app.ironlog.domain.calc.CheckInInput
import app.ironlog.domain.calc.DatedValue
import app.ironlog.domain.calc.DayDone
import app.ironlog.domain.calc.DayPlan
import app.ironlog.domain.calc.DayType
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.calc.PlanDay
import app.ironlog.domain.calc.TrainingDays
import app.ironlog.domain.calc.WeeklyCheckIn
import app.ironlog.domain.model.BodyMetricType
import app.ironlog.domain.model.DayTypeOverride
import app.ironlog.domain.model.NutritionGoal
import app.ironlog.domain.model.ProgramDayType
import app.ironlog.domain.model.ScheduleMode
import app.ironlog.domain.model.TrainingDayMode
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

/** A day's target. [type] is null while the same target holds every day; [base] is the one set on the Targets page. */
data class DayTarget(
    val target: NutritionTargetEntity,
    val base: NutritionTargetEntity,
    val type: DayType? = null,
    val isOwnChoice: Boolean = false,
)

/** A check-in to show; [onDay] = today is the check-in day itself. [loggedDays] of the last 14. */
data class CheckInState(val result: CheckIn, val base: NutritionTargetEntity, val due: LocalDate, val onDay: Boolean)

/** Daily targets as they apply: lifting-day differences (N7.4) and the weekly check-in (N7.5). */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class TargetRepository @Inject constructor(
    private val dao: TargetDao,
    private val logs: NutritionDao,
    private val programs: ProgramDao,
    private val body: BodyMetricDao,
    private val settings: SettingsRepository,
    private val dataStore: DataStore<Preferences>,
    private val time: TimeSource,
) {
    fun today(): LocalDate = Instant.ofEpochMilli(time.now()).atZone(time.zone()).toLocalDate()

    private data class Mode(val firstDay: DayOfWeek, val on: Boolean, val boostPct: Double, val since: LocalDate?)

    private val mode = settings.settings.map {
        val p = it.food.profile
        Mode(it.firstDayOfWeek, p.trainingDayMode == TrainingDayMode.LIFT_DAYS, p.trainingDayBoostPct, p.trainingDaySince)
    }.distinctUntilChanged()

    /** The target of [date]; null before the first one was set. */
    fun on(date: LocalDate): Flow<DayTarget?> = week(date).map { it[date] }.distinctUntilChanged()

    /** Targets of the 7 days of the week [date] is in. */
    fun week(date: LocalDate): Flow<Map<LocalDate, DayTarget>> = mode.flatMapLatest { m ->
        val days = TrainingDays.week(date, m.firstDay)
        val bases = dao.observeTargets().map { all ->
            days.mapNotNull { d -> all.firstOrNull { it.effectiveFrom <= d.toString() }?.let { d to it } }.toMap()
        }
        if (!m.on || m.since?.isAfter(days.last()) == true) {
            bases.map { l -> l.mapValues { (_, t) -> DayTarget(t, t) } }
        } else {
            val from = days.first().toString()
            val to = days.last().toString()
            combine(
                bases,
                dao.observeDays(from, to),
                dao.observeTrainings(startOf(days.first().minusDays(1)), startOf(days.last().plusDays(2))),
                programs.observeActive(),
            ) { base, rows, trainings, program ->
                val own = rows.mapNotNull { r -> r.trainingDayOverride?.let { LocalDate.parse(r.date) to it.type() } }.toMap()
                val routines = program?.days?.mapNotNull { it.routineId }.orEmpty()
                val done = trainings.groupBy { localDate(it.startedAt, it.zoneId) }.mapValues { (_, l) ->
                    DayDone(l.any { it.lifted }, l.any { it.finished && (it.programDayId != null || it.routineId in routines) })
                }
                val today = today()
                val plan = program?.plan()
                val types = days.associateWith { TrainingDays.type(it, today, own[it], done, plan) }
                val (lift, other) = TrainingDays.factors(types.count { it.value == DayType.LIFT }, m.boostPct)
                base.mapValues { (d, t) ->
                    val type = types.getValue(d)
                    DayTarget(t.adjusted(if (type == DayType.LIFT) lift else other), t, type, d in own)
                }
            }
        }
    }

    private fun DayTypeOverride.type() = if (this == DayTypeOverride.TRAINING) DayType.LIFT else DayType.OTHER

    private fun ProgramWithDays.plan() = DayPlan(
        days.sortedBy { it.dayIndex }.map { PlanDay(it.type == ProgramDayType.ROUTINE, it.weekday) },
        program.currentDayIndex,
        // Weekday mode without any weekday set still rotates, as on Home.
        byWeekday = program.scheduleMode == ScheduleMode.WEEKDAYS && days.any { it.weekday != null },
    )

    private fun NutritionTargetEntity.adjusted(factor: Double): NutritionTargetEntity {
        val n = TrainingDays.adjust(Nutrients(kcal, proteinG, carbsG, fatG, fibreG), factor)
        return copy(kcal = n.kcal, carbsG = n.carbsG)
    }

    private fun startOf(d: LocalDate): Long = d.atStartOfDay(time.zone()).toInstant().toEpochMilli()

    private fun localDate(at: Long, zoneId: String): LocalDate =
        Instant.ofEpochMilli(at).atZone(runCatching { ZoneId.of(zoneId) }.getOrDefault(ZoneOffset.UTC)).toLocalDate()

    /** "Lifting day" chosen by hand; null = automatic again. */
    suspend fun setDayType(date: LocalDate, type: DayType?) {
        val override = when (type) {
            DayType.LIFT -> DayTypeOverride.TRAINING
            DayType.OTHER -> DayTypeOverride.REST
            null -> null
        }
        val old = dao.nutritionDay(date.toString())
        dao.upsertDay(
            (old ?: NutritionDayEntity(date.toString(), updatedAt = 0)).copy(trainingDayOverride = override, updatedAt = time.now())
        )
    }

    // --- Weekly check-in (N7.5) ---

    /** What the numbers say on [today], due or not; null without a target. */
    fun checkIn(today: LocalDate): Flow<CheckInState?> = combine(
        logs.observeRange(today.minusDays(WeeklyCheckIn.INTAKE_DAYS).toString(), today.toString()),
        body.observeType(BodyMetricType.WEIGHT),
        dao.observeTargetOn(today.toString()),
        settings.settings,
    ) { logs, weights, target, s ->
        if (target == null) return@combine null
        val p = s.food.profile
        val input = CheckInInput(
            today = today,
            intake = logs.groupBy { LocalDate.parse(it.date) }.mapValues { (_, l) -> l.sumOf { it.kcal } },
            weights = weights.mapNotNull { w -> runCatching { LocalDate.parse(w.date) }.getOrNull()?.let { DatedValue(it, w.value) } },
            targetKcal = target.kcal,
            ratePct = if (p.goal == NutritionGoal.MAINTAIN) 0.0 else p.ratePctPerWeek,
        )
        val due = WeeklyCheckIn.dueOn(today, s.food.checkInDay ?: s.firstDayOfWeek)
        CheckInState(WeeklyCheckIn.compute(input), target, due, due == today)
    }

    /**
     * The check-in to show on the diary: from the check-in day until it's answered. "Not enough data" shows on the day itself
     * only, and not to someone who doesn't log food.
     */
    fun dueCheckIn(today: LocalDate): Flow<CheckInState?> =
        combine(checkIn(today), dataStore.data, settings.settings) { c, prefs, s ->
            val answered = prefs[ANSWERED]?.let { it >= (c?.due ?: today).toString() } == true
            val later = prefs[LATER]?.let { it > today.toString() } == true
            val missing = c?.result as? CheckIn.Missing
            c?.takeIf {
                s.food.checkInOn && !answered && !later && (missing == null || (c.onDay && missing.loggedDays >= SOME_DAYS))
            }
        }.distinctUntilChanged()

    /** Accepted or dismissed: nothing more until the next check-in day. */
    suspend fun answered(c: CheckInState) {
        dataStore.edit {
            it[ANSWERED] = c.due.toString()
            it.remove(LATER)
        }
    }

    suspend fun remindTomorrow() {
        dataStore.edit { it[LATER] = today().plusDays(1).toString() }
    }

    /** Undo of either. */
    suspend fun askAgain() {
        dataStore.edit {
            it.remove(ANSWERED)
            it.remove(LATER)
        }
    }

    private companion object {
        val ANSWERED = stringPreferencesKey("checkInAnswered")
        val LATER = stringPreferencesKey("checkInLater")
        const val SOME_DAYS = 3
    }
}

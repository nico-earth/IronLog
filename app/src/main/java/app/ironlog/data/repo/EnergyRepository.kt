package app.ironlog.data.repo

import app.ironlog.data.db.BodyMetricDao
import app.ironlog.data.db.BodyMetricEntity
import app.ironlog.data.db.CardioSetRow
import app.ironlog.data.db.EnergyDao
import app.ironlog.data.db.GpsActivityEntity
import app.ironlog.data.db.GpsDao
import app.ironlog.data.db.NutritionTargetEntity
import app.ironlog.data.db.SessionLoadRow
import app.ironlog.domain.calc.BodyTimeline
import app.ironlog.domain.calc.BurnEstimate
import app.ironlog.domain.calc.CaloriesBurned
import app.ironlog.domain.calc.CardioPart
import app.ironlog.domain.calc.TargetCalculator
import app.ironlog.domain.calc.TrainingLoad
import app.ironlog.domain.model.BodyMetricType
import app.ironlog.domain.model.EnergyUnit
import app.ironlog.domain.model.NutritionProfile
import app.ironlog.domain.model.SessionKind
import app.ironlog.domain.model.TargetOrigin
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Which session a burn belongs to. */
sealed interface BurnRef {
    data class Session(val id: Long) : BurnRef
    data class Activity(val id: Long) : BurnRef
}

/** Calories of one session: the user's own number if typed, else the estimate. Both null = no weight logged, or nothing to go by. */
data class Burn(
    val ref: BurnRef,
    val title: String,
    val startedAt: Long,
    val seconds: Long,
    val own: Int?,
    val estimate: BurnEstimate?,
    val unit: EnergyUnit = EnergyUnit.KCAL,
    val noWeight: Boolean = false,
) {
    val kcal: Int? get() = own ?: estimate?.kcal
}

/** Calories burnt per session. Computed on the fly from what is logged, so fixing a set, a weight or the profile fixes them. */
@Singleton
class EnergyRepository @Inject constructor(
    private val dao: EnergyDao,
    private val gps: GpsDao,
    private val body: BodyMetricDao,
    private val settings: SettingsRepository,
    private val time: TimeSource,
) {
    private class Person(val timeline: BodyTimeline, val unit: EnergyUnit)

    private val person: Flow<Person> = combine(
        body.observeAll(),
        settings.settings.map { it.food.profile to it.food.energyUnit }.distinctUntilChanged(),
    ) { all, (profile, unit) -> Person(timeline(all, profile), unit) }

    /** [effort]: the one being picked on the finish page, not saved yet. */
    fun session(id: Long, effort: Flow<Int?> = flowOf(null)): Flow<Burn?> =
        combine(dao.observeSessions(0, 0, id), dao.observeCardio(0, 0, id), person, effort) { s, c, p, e ->
            s.firstOrNull()?.let { burn(it.copy(perceivedEffort = e ?: it.perceivedEffort), c, p) }
        }

    fun activity(id: Long): Flow<Burn?> = combine(gps.observeActivity(id), person) { a, p -> a?.let { burn(it, p) } }

    /** Everything done on [date] (the local day it started), oldest first, each thing once. */
    fun day(date: LocalDate): Flow<List<Burn>> {
        val from = date.minusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val to = date.plusDays(2).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        return combine(
            dao.observeSessions(from, to),
            dao.observeCardio(from, to),
            dao.observeActivities(from, to),
            person
        ) { s, c, a, p ->
            val gpsDone = a.filter { localDate(it.startedAt, it.zoneId) == date }
            val cardio = c.groupBy { it.sessionId }
            val sessions = s.filter { row ->
                localDate(row.startedAt, row.zoneId) == date &&
                    (row.kind != SessionKind.CARDIO || gpsDone.none { it.sameAs(row, cardio[row.id].orEmpty()) })
            }
            (sessions.map { burn(it, cardio[it.id].orEmpty(), p) } + gpsDone.map { burn(it, p) }).sortedBy { it.startedAt }
        }
    }

    /** kcal of every finished session, for History. */
    val all: Flow<Map<BurnRef, Burn>> = combine(
        dao.observeSessions(0, Long.MAX_VALUE),
        dao.observeCardio(0, Long.MAX_VALUE),
        dao.observeActivities(0, Long.MAX_VALUE),
        person,
    ) { s, c, a, p ->
        val cardio = c.groupBy { it.sessionId }
        (s.map { burn(it, cardio[it.id].orEmpty(), p) } + a.map { burn(it, p) }).associateBy { it.ref }
    }.flowOn(Dispatchers.Default)

    /** The user's own number; null = back to the estimate. */
    suspend fun setOwn(ref: BurnRef, kcal: Int?) = when (ref) {
        is BurnRef.Session -> dao.setSessionCalories(ref.id, kcal)
        is BurnRef.Activity -> dao.setActivityCalories(ref.id, kcal)
    }

    private fun burn(s: SessionLoadRow, cardio: List<CardioSetRow>, p: Person): Burn {
        val person = p.timeline.on(localDate(s.startedAt, s.zoneId), s.bodyweightKg)
        val elapsed = (((s.endedAt ?: time.now()) - s.startedAt) / MS).coerceAtLeast(0)
        val parts = cardio.map { CardioPart(it.name, CardioPart.plausibleSec(it.durationSec), it.distanceM, it.inclinePct, it.calories) }
        val load = TrainingLoad(elapsed, s.setCount, s.perceivedEffort, parts)
        val seconds = if (s.kind == SessionKind.CARDIO) parts.sumOf { (it.durationSec ?: 0).toLong() } else elapsed
        return Burn(
            BurnRef.Session(s.id),
            s.name,
            s.startedAt,
            seconds,
            s.caloriesManual,
            person?.let { CaloriesBurned.training(load, it) },
            p.unit,
            noWeight = person == null,
        )
    }

    private fun burn(a: GpsActivityEntity, p: Person): Burn {
        val person = p.timeline.on(localDate(a.startedAt, a.zoneId))
        return Burn(
            BurnRef.Activity(a.id),
            a.type.label,
            a.startedAt,
            a.movingTimeSec,
            a.caloriesManual,
            person?.let { CaloriesBurned.activity(a.type, a.distanceM, a.movingTimeSec, a.elevationGainM, it) },
            p.unit,
            noWeight = person == null,
        )
    }

    companion object {
        private const val MS = 1000L

        private fun localDate(at: Long, zoneId: String): LocalDate =
            Instant.ofEpochMilli(at).atZone(runCatching { ZoneId.of(zoneId) }.getOrDefault(ZoneOffset.UTC)).toLocalDate()

        /** Calipers win over the scale when both were used on the nearest day. */
        private fun timeline(all: List<BodyMetricEntity>, p: NutritionProfile): BodyTimeline {
            fun of(t: BodyMetricType) = all.filter { it.type == t }
                .mapNotNull { e ->
                    runCatching { LocalDate.parse(e.date) }.getOrNull()?.let { Triple(it, e.value, e.method?.name.orEmpty()) }
                }
                .sortedBy { it.third }
                .map { it.first to it.second }
            return BodyTimeline(of(BodyMetricType.WEIGHT), of(BodyMetricType.BODY_FAT_PCT), p.sex, p.birthYear, p.heightCm)
        }

        /** The same run twice: recorded (or imported) with GPS and also as a cardio entry. */
        private fun GpsActivityEntity.sameAs(s: SessionLoadRow, cardio: List<CardioSetRow>): Boolean {
            val end = startedAt + max(elapsedTimeSec, movingTimeSec) * MS
            val sEnd = max(s.endedAt ?: s.startedAt, s.startedAt + cardio.sumOf { it.durationSec ?: 0 } * MS)
            val shorter = min(end - startedAt, sEnd - s.startedAt)
            return shorter > 0 && (min(end, sEnd) - max(startedAt, s.startedAt)) * 2 >= shorter
        }

        /** kcal a day the suggested target [t] holds for training; null when the user typed the target. */
        fun trainingInTarget(t: NutritionTargetEntity?): Double? {
            if (t == null || t.origin == TargetOrigin.MANUAL) return null
            val o = runCatching { Json.parseToJsonElement(t.inputsJson.orEmpty()).jsonObject }.getOrNull() ?: return null
            fun v(key: String) = o[key]?.jsonPrimitive?.doubleOrNull
            return TargetCalculator.trainingPart(v("bmr") ?: return null, v("tdee") ?: return null)
        }
    }
}

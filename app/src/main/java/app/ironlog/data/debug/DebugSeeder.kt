package app.ironlog.data.debug

import androidx.room.withTransaction
import app.ironlog.data.db.BodyMetricEntity
import app.ironlog.data.db.IronLogDatabase
import app.ironlog.data.db.SessionEntity
import app.ironlog.data.db.SessionExerciseEntity
import app.ironlog.data.db.SetLogEntity
import app.ironlog.data.repo.ProgressRepository
import app.ironlog.data.repo.TimeSource
import app.ironlog.data.seed.SeedRepository
import app.ironlog.domain.model.BodyMetricType
import app.ironlog.domain.model.SessionStatus
import app.ironlog.domain.model.SetType
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.floor
import kotlin.random.Random

/**
 * Debug-only (SPEC M2): two years of believable training and body-weight data so the charts can be
 * checked for jank. Every row it writes is tagged with [TAG] in its notes, so [clear] removes exactly
 * this data and never touches real workouts.
 */
@Singleton
class DebugSeeder @Inject constructor(
    private val db: IronLogDatabase,
    private val seed: SeedRepository,
    private val progress: ProgressRepository,
    private val time: TimeSource,
) {
    private data class Lift(val name: String, val startKg: Double, val gainPerMonthKg: Double, val reps: IntRange, val step: Double)

    private data class Day(val name: String, val weekday: DayOfWeek, val lifts: List<Lift>)

    private val plan = listOf(
        Day(
            "Chest",
            DayOfWeek.MONDAY,
            listOf(
                Lift("Barbell Bench Press", 70.0, 1.0, 5..8, 2.5),
                Lift("Dumbbell Bench Press", 26.0, 0.4, 8..12, 2.0),
                Lift("Cable Fly", 15.0, 0.25, 10..15, 2.5),
                Lift("Triceps Pushdown", 25.0, 0.3, 10..15, 2.5),
            ),
        ),
        Day(
            "Back",
            DayOfWeek.TUESDAY,
            listOf(
                Lift("Deadlift", 110.0, 1.5, 3..5, 5.0),
                Lift("Barbell Row", 60.0, 0.8, 6..10, 2.5),
                Lift("Lat Pulldown", 55.0, 0.6, 8..12, 2.5),
                Lift("Barbell Curl", 30.0, 0.3, 8..12, 2.5),
            ),
        ),
        Day(
            "Legs",
            DayOfWeek.THURSDAY,
            listOf(
                Lift("Barbell Back Squat", 90.0, 1.2, 5..8, 2.5),
                Lift("Romanian Deadlift", 80.0, 0.8, 8..10, 2.5),
                Lift("Leg Press", 140.0, 2.0, 10..12, 5.0),
                Lift("Standing Calf Raise", 60.0, 0.5, 12..15, 5.0),
            ),
        ),
        Day(
            "Shoulders",
            DayOfWeek.FRIDAY,
            listOf(
                Lift("Overhead Press", 45.0, 0.5, 5..8, 2.5),
                Lift("Dumbbell Lateral Raise", 10.0, 0.1, 12..15, 1.0),
                Lift("Face Pull", 20.0, 0.25, 12..15, 2.5),
                Lift("Seated Cable Row", 55.0, 0.6, 8..12, 2.5),
            ),
        ),
    )

    data class Result(val sessions: Int, val sets: Int, val bodyMetrics: Int)

    suspend fun seedTwoYears(): Result {
        seed.ensureSeeded()
        val zone = time.zone()
        val today = Instant.ofEpochMilli(time.now()).atZone(zone).toLocalDate()
        val start = today.minusYears(2)
        val rnd = Random(SEED)
        val exDao = db.exerciseDao()
        val ids = plan.flatMap { it.lifts }.associate { it.name to exDao.findByName(it.name)?.id }
        var sessions = 0
        var sets = 0
        var metrics = 0
        val touched = HashSet<Long>()
        db.withTransaction {
            val sessionDao = db.sessionDao()
            var date = start
            while (date.isBefore(today)) {
                val day = plan.firstOrNull { it.weekday == date.dayOfWeek }
                if (day != null && rnd.nextDouble() < ATTENDANCE) {
                    val months = (date.toEpochDay() - start.toEpochDay()) / DAYS_PER_MONTH
                    // Every 8th week is a lighter deload week.
                    val deload = (date.toEpochDay() - start.toEpochDay()) / DAYS_PER_WEEK % DELOAD_EVERY == DELOAD_EVERY - 1L
                    val startedAt = date.atTime(SESSION_HOUR, rnd.nextInt(0, 59)).atZone(zone).toInstant().toEpochMilli()
                    val sessionId = sessionDao.insert(
                        SessionEntity(
                            uuid = UUID.randomUUID().toString(),
                            name = day.name,
                            startedAt = startedAt,
                            endedAt = startedAt + SESSION_MS,
                            zoneId = zone.id,
                            notes = TAG,
                            status = SessionStatus.FINISHED,
                            createdAt = startedAt,
                            updatedAt = startedAt,
                        ),
                    )
                    sessions++
                    day.lifts.forEachIndexed { order, lift ->
                        val exerciseId = ids[lift.name] ?: return@forEachIndexed
                        touched += exerciseId
                        val seId = sessionDao.insertExercise(
                            SessionExerciseEntity(sessionId = sessionId, exerciseId = exerciseId, sortOrder = order)
                        )
                        val trend = lift.startKg + lift.gainPerMonthKg * months * (1 + rnd.nextDouble(-NOISE, NOISE))
                        val kg = floor(trend * (if (deload) DELOAD_FACTOR else 1.0) / lift.step) * lift.step
                        val logs = mutableListOf(
                            SetLogEntity(
                                uuid = UUID.randomUUID().toString(),
                                sessionExerciseId = seId,
                                setIndex = 0,
                                setType = SetType.WARMUP,
                                weightKg = floor(kg * WARMUP_FACTOR / lift.step) * lift.step,
                                reps = WARMUP_REPS,
                                isCompleted = true,
                                completedAt = startedAt + order * EXERCISE_MS,
                            ),
                        )
                        val count = if (rnd.nextDouble() < FOUR_SETS) 4 else 3
                        for (i in 1..count) {
                            logs += SetLogEntity(
                                uuid = UUID.randomUUID().toString(),
                                sessionExerciseId = seId,
                                setIndex = i,
                                weightKg = kg,
                                reps = (lift.reps.last - i + 1 - rnd.nextInt(0, 2)).coerceIn(lift.reps),
                                isCompleted = true,
                                completedAt = startedAt + order * EXERCISE_MS + i * SET_MS,
                            )
                        }
                        sessionDao.insertSets(logs)
                        sets += logs.size
                    }
                }
                if (rnd.nextDouble() < WEIGH_IN) {
                    val days = (date.toEpochDay() - start.toEpochDay()).toDouble()
                    val kg = BODY_START_KG - BODY_LOSS_KG * days / TOTAL_DAYS + rnd.nextDouble(-BODY_NOISE, BODY_NOISE)
                    db.bodyMetricDao().insert(bodyWeight(date, Math.round(kg * 10) / 10.0, startedAtOf(date, zone)))
                    metrics++
                }
                date = date.plusDays(1)
            }
        }
        progress.recomputePrs(touched)
        return Result(sessions, sets, metrics)
    }

    private fun startedAtOf(date: LocalDate, zone: java.time.ZoneId) = date.atTime(WEIGH_HOUR, 0).atZone(zone).toInstant().toEpochMilli()

    private fun bodyWeight(date: LocalDate, kg: Double, at: Long) = BodyMetricEntity(
        uuid = UUID.randomUUID().toString(),
        date = date.toString(),
        type = BodyMetricType.WEIGHT,
        value = kg,
        notes = TAG,
        createdAt = at,
        updatedAt = at,
    )

    /** Removes only rows written by [seedTwoYears]. */
    suspend fun clear() {
        db.withTransaction {
            val w = db.openHelper.writableDatabase
            val sessions = "SELECT id FROM session WHERE notes = '$TAG'"
            w.execSQL("DELETE FROM set_log WHERE sessionExerciseId IN (SELECT id FROM session_exercise WHERE sessionId IN ($sessions))")
            w.execSQL("DELETE FROM session_exercise WHERE sessionId IN ($sessions)")
            w.execSQL("DELETE FROM session WHERE notes = '$TAG'")
            w.execSQL("DELETE FROM body_metric WHERE notes = '$TAG'")
        }
        progress.recomputeAll()
    }

    companion object {
        const val TAG = "[synthetic debug data]"
        private const val SEED = 42
        private const val ATTENDANCE = 0.85
        private const val DAYS_PER_MONTH = 30.4
        private const val DAYS_PER_WEEK = 7L
        private const val DELOAD_EVERY = 8L
        private const val DELOAD_FACTOR = 0.85
        private const val NOISE = 0.04
        private const val SESSION_HOUR = 18
        private const val WEIGH_HOUR = 7
        private const val SESSION_MS = 70 * 60_000L
        private const val EXERCISE_MS = 15 * 60_000L
        private const val SET_MS = 3 * 60_000L
        private const val WARMUP_FACTOR = 0.5
        private const val WARMUP_REPS = 10
        private const val FOUR_SETS = 0.3
        private const val WEIGH_IN = 0.6
        private const val BODY_START_KG = 86.0
        private const val BODY_LOSS_KG = 6.0
        private const val BODY_NOISE = 0.6
        private const val TOTAL_DAYS = 730.0
    }
}

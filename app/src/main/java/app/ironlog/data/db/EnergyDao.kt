package app.ironlog.data.db

import androidx.room.Dao
import androidx.room.Query
import app.ironlog.domain.model.SessionKind
import app.ironlog.domain.model.TrackingType
import kotlinx.coroutines.flow.Flow

/** A session as needed for its calories; [setCount] = completed sets of everything but cardio machines. */
data class SessionLoadRow(
    val id: Long,
    val name: String,
    val startedAt: Long,
    val endedAt: Long?,
    val zoneId: String,
    val kind: SessionKind,
    val perceivedEffort: Int?,
    val bodyweightKg: Double?,
    val caloriesManual: Int?,
    val setCount: Int,
)

/** A completed cardio set (or any timed set of a cardio session). */
data class CardioSetRow(
    val sessionId: Long,
    val name: String,
    val trackingType: TrackingType,
    val durationSec: Int?,
    val distanceM: Double?,
    val inclinePct: Double?,
    val calories: Int?,
)

/** Reads behind the calorie estimates. The estimates themselves are never stored, only the user's own numbers. */
@Dao
interface EnergyDao {
    /** Finished sessions started in [from, to), or the one session [only] whatever its status. */
    @Query(
        "SELECT s.id, s.name, s.startedAt, s.endedAt, s.zoneId, s.kind, s.perceivedEffort, s.bodyweightKg, s.caloriesManual, " +
            "(SELECT COUNT(*) FROM set_log l JOIN session_exercise se ON se.id = l.sessionExerciseId " +
            "JOIN exercise e ON e.id = se.exerciseId WHERE se.sessionId = s.id AND l.isCompleted = 1 " +
            "AND s.kind = 'GYM' AND e.trackingType != 'DISTANCE_DURATION') AS setCount " +
            "FROM session s WHERE (:only IS NULL AND s.status = 'FINISHED' AND s.startedAt >= :from AND s.startedAt < :to) OR s.id = :only",
    )
    fun observeSessions(from: Long, to: Long, only: Long? = null): Flow<List<SessionLoadRow>>

    /** CROSS JOIN keeps SQLite starting from the few sessions asked for, not from all sets. */
    @Query(
        "SELECT se.sessionId, e.name, e.trackingType, l.durationSec, l.distanceM, l.inclinePct, l.calories " +
            "FROM session s CROSS JOIN session_exercise se ON se.sessionId = s.id CROSS JOIN exercise e ON e.id = se.exerciseId " +
            "CROSS JOIN set_log l ON l.sessionExerciseId = se.id " +
            "WHERE l.isCompleted = 1 AND (e.trackingType = 'DISTANCE_DURATION' OR s.kind = 'CARDIO') " +
            "AND ((:only IS NULL AND s.startedAt >= :from AND s.startedAt < :to) OR s.id = :only) ORDER BY se.sortOrder, l.setIndex",
    )
    fun observeCardio(from: Long, to: Long, only: Long? = null): Flow<List<CardioSetRow>>

    @Query("SELECT * FROM gps_activity WHERE status = 'FINISHED' AND startedAt >= :from AND startedAt < :to")
    fun observeActivities(from: Long, to: Long): Flow<List<GpsActivityEntity>>

    @Query("UPDATE session SET caloriesManual = :kcal WHERE id = :id")
    suspend fun setSessionCalories(id: Long, kcal: Int?)

    @Query("UPDATE gps_activity SET caloriesManual = :kcal WHERE id = :id")
    suspend fun setActivityCalories(id: Long, kcal: Int?)
}

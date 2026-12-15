package app.ironlog.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * What IronLog last wrote to Health Connect (M5 block 4), one row per exercise session. Belongs to this phone's
 * Health Connect, so it is not in backups; a restore just writes everything again under the same client ids.
 */
@Entity(tableName = "health_sync")
data class HealthSyncEntity(
    @PrimaryKey val clientId: String,
    val version: Long,
    val fingerprint: String,
)

/** One AI weekly review (M5 block 5). [weekStart] is the first day of the reviewed week, as an epoch day. */
@Entity(tableName = "ai_review", indices = [Index(value = ["weekStart"], unique = true)])
data class AiReviewEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val weekStart: Long,
    val createdAt: Long,
    val model: String,
    val text: String,
)

/** Row shape of [HealthDao.sessions]. */
data class SessionHealthRow(
    val id: Long,
    val uuid: String,
    val name: String,
    val notes: String?,
    val startedAt: Long,
    val endedAt: Long?,
    val zoneId: String,
    val kind: String,
    val updatedAt: Long,
    val importSource: String?,
    val firstExercise: String?,
    val durationSec: Long?,
    val distanceM: Double?,
    val calories: Int?,
)

@Dao
interface HealthDao {
    @Query("SELECT * FROM health_sync")
    suspend fun synced(): List<HealthSyncEntity>

    @Upsert suspend fun upsert(rows: List<HealthSyncEntity>)

    @Query("DELETE FROM health_sync WHERE clientId IN (:ids)")
    suspend fun delete(ids: List<String>)

    @Query("DELETE FROM health_sync")
    suspend fun clear()

    @Query("SELECT COUNT(*) FROM health_sync")
    fun observeCount(): Flow<Int>

    /** Finished sessions with their cardio totals (completed sets only) and first exercise, for the type. */
    @Query(
        "SELECT s.id, s.uuid, s.name, s.notes, s.startedAt, s.endedAt, s.zoneId, s.kind, s.updatedAt, s.importSource, " +
            "(SELECT e.name FROM session_exercise se JOIN exercise e ON e.id = se.exerciseId " +
            "WHERE se.sessionId = s.id ORDER BY se.sortOrder LIMIT 1) AS firstExercise, " +
            "(SELECT SUM(l.durationSec) FROM set_log l JOIN session_exercise se ON se.id = l.sessionExerciseId " +
            "WHERE se.sessionId = s.id AND l.isCompleted = 1) AS durationSec, " +
            "(SELECT SUM(l.distanceM) FROM set_log l JOIN session_exercise se ON se.id = l.sessionExerciseId " +
            "WHERE se.sessionId = s.id AND l.isCompleted = 1) AS distanceM, " +
            "(SELECT SUM(l.calories) FROM set_log l JOIN session_exercise se ON se.id = l.sessionExerciseId " +
            "WHERE se.sessionId = s.id AND l.isCompleted = 1) AS calories " +
            "FROM session s WHERE s.status = 'FINISHED'",
    )
    suspend fun sessions(): List<SessionHealthRow>
}

@Dao
interface AiReviewDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(review: AiReviewEntity): Long

    @Query("SELECT * FROM ai_review ORDER BY weekStart DESC")
    fun observeAll(): Flow<List<AiReviewEntity>>

    @Query("SELECT * FROM ai_review ORDER BY weekStart DESC")
    suspend fun all(): List<AiReviewEntity>

    @Query("SELECT * FROM ai_review WHERE weekStart = :weekStart")
    suspend fun forWeek(weekStart: Long): AiReviewEntity?

    @Query("DELETE FROM ai_review WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM ai_review")
    suspend fun clear()

    /** Exercises whose prefill said "Deload" in finished sessions between [from] and [to] (epoch millis). */
    @Query(
        "SELECT DISTINCT e.name FROM set_log l JOIN session_exercise se ON se.id = l.sessionExerciseId " +
            "JOIN session s ON s.id = se.sessionId JOIN exercise e ON e.id = se.exerciseId " +
            "WHERE l.hint LIKE 'Deload%' AND s.status = 'FINISHED' AND s.startedAt >= :from AND s.startedAt < :to",
    )
    suspend fun deloadedExercises(from: Long, to: Long): List<String>
}

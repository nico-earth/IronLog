package app.ironlog.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import app.ironlog.domain.model.BodyMetricType
import app.ironlog.domain.model.SetType
import kotlinx.coroutines.flow.Flow

/** A completed set of a FINISHED session, as the PR engine and charts need it (SPEC F9). */
data class CompletedSetRow(
    val setId: Long,
    val sessionId: Long,
    val startedAt: Long,
    val zoneId: String,
    val exerciseId: Long,
    val setType: SetType,
    val weightKg: Double?,
    val reps: Int?,
    val completedAt: Long?,
    val setIndex: Int,
    val sortOrder: Int,
    val isPr: Boolean,
)

/** Per-session totals for the dashboard (F9.5). */
data class SessionVolumeRow(val sessionId: Long, val startedAt: Long, val zoneId: String, val volumeKg: Double?)

@Dao
interface ProgressDao {
    @Query(
        """SELECT sl.id AS setId, s.id AS sessionId, s.startedAt AS startedAt, s.zoneId AS zoneId, se.exerciseId AS exerciseId,
            sl.setType AS setType, sl.weightKg AS weightKg, sl.reps AS reps, sl.completedAt AS completedAt,
            sl.setIndex AS setIndex, se.sortOrder AS sortOrder, sl.isPr AS isPr
        FROM set_log sl
        JOIN session_exercise se ON se.id = sl.sessionExerciseId
        JOIN session s ON s.id = se.sessionId
        WHERE sl.isCompleted = 1 AND s.status = 'FINISHED'
        ORDER BY s.startedAt, se.sortOrder, sl.setIndex""",
    )
    fun observeCompletedSets(): Flow<List<CompletedSetRow>>

    @Query(
        """SELECT sl.id AS setId, s.id AS sessionId, s.startedAt AS startedAt, s.zoneId AS zoneId, se.exerciseId AS exerciseId,
            sl.setType AS setType, sl.weightKg AS weightKg, sl.reps AS reps, sl.completedAt AS completedAt,
            sl.setIndex AS setIndex, se.sortOrder AS sortOrder, sl.isPr AS isPr
        FROM set_log sl
        JOIN session_exercise se ON se.id = sl.sessionExerciseId
        JOIN session s ON s.id = se.sessionId
        WHERE sl.isCompleted = 1 AND s.status = 'FINISHED' AND se.exerciseId = :exerciseId
        ORDER BY s.startedAt, se.sortOrder, sl.setIndex""",
    )
    fun observeCompletedSetsOf(exerciseId: Long): Flow<List<CompletedSetRow>>

    @Query(
        """SELECT sl.id AS setId, s.id AS sessionId, s.startedAt AS startedAt, s.zoneId AS zoneId, se.exerciseId AS exerciseId,
            sl.setType AS setType, sl.weightKg AS weightKg, sl.reps AS reps, sl.completedAt AS completedAt,
            sl.setIndex AS setIndex, se.sortOrder AS sortOrder, sl.isPr AS isPr
        FROM set_log sl
        JOIN session_exercise se ON se.id = sl.sessionExerciseId
        JOIN session s ON s.id = se.sessionId
        WHERE sl.isCompleted = 1 AND s.status = 'FINISHED' AND se.exerciseId IN (:exerciseIds)
        ORDER BY s.startedAt, se.sortOrder, sl.setIndex""",
    )
    suspend fun completedSetsOf(exerciseIds: List<Long>): List<CompletedSetRow>

    /** Completed sets of one session whatever its status (live PR check, finish summary). */
    @Query(
        """SELECT sl.id AS setId, s.id AS sessionId, s.startedAt AS startedAt, s.zoneId AS zoneId, se.exerciseId AS exerciseId,
            sl.setType AS setType, sl.weightKg AS weightKg, sl.reps AS reps, sl.completedAt AS completedAt,
            sl.setIndex AS setIndex, se.sortOrder AS sortOrder, sl.isPr AS isPr
        FROM set_log sl
        JOIN session_exercise se ON se.id = sl.sessionExerciseId
        JOIN session s ON s.id = se.sessionId
        WHERE sl.isCompleted = 1 AND s.id = :sessionId
        ORDER BY se.sortOrder, sl.setIndex""",
    )
    suspend fun completedSetsOfSession(sessionId: Long): List<CompletedSetRow>

    @Query("SELECT DISTINCT exerciseId FROM session_exercise WHERE sessionId = :sessionId")
    suspend fun exerciseIdsOf(sessionId: Long): List<Long>

    @Query("UPDATE set_log SET isPr = :isPr WHERE id IN (:ids)")
    suspend fun setIsPr(ids: List<Long>, isPr: Boolean)

    @Query(
        """SELECT s.id AS sessionId, s.startedAt AS startedAt, s.zoneId AS zoneId,
            (SELECT SUM(sl.weightKg * sl.reps) FROM set_log sl JOIN session_exercise se ON se.id = sl.sessionExerciseId
                WHERE se.sessionId = s.id AND sl.isCompleted = 1 AND sl.setType != 'WARMUP') AS volumeKg
        FROM session s WHERE s.status = 'FINISHED' ORDER BY s.startedAt""",
    )
    fun observeSessionVolumes(): Flow<List<SessionVolumeRow>>

    /** Last finished workout per (session name, exercise) with a completed set: the Jefit plan import's "done recently". */
    @Query(
        """SELECT s.name AS sessionName, se.exerciseId AS exerciseId, MAX(s.startedAt) AS startedAt, s.zoneId AS zoneId
            FROM session s JOIN session_exercise se ON se.sessionId = s.id JOIN set_log sl ON sl.sessionExerciseId = se.id
            WHERE s.status = 'FINISHED' AND sl.isCompleted = 1
            GROUP BY s.name COLLATE NOCASE, se.exerciseId"""
    )
    suspend fun lastDoneBySessionName(): List<LastDoneRow>
}

@Dao
interface BodyMetricDao {
    @Query("SELECT * FROM body_metric ORDER BY date DESC, createdAt DESC")
    fun observeAll(): Flow<List<BodyMetricEntity>>

    @Query("SELECT * FROM body_metric WHERE type = :type ORDER BY date, createdAt")
    fun observeType(type: BodyMetricType): Flow<List<BodyMetricEntity>>

    @Query("SELECT * FROM body_metric WHERE type = :type ORDER BY date DESC, createdAt DESC LIMIT 1")
    fun observeLatest(type: BodyMetricType): Flow<BodyMetricEntity?>

    @Query("SELECT * FROM body_metric WHERE type = :type ORDER BY date DESC, createdAt DESC LIMIT 1")
    suspend fun latest(type: BodyMetricType): BodyMetricEntity?

    @Query("SELECT * FROM body_metric")
    suspend fun all(): List<BodyMetricEntity>

    @Insert
    suspend fun insert(e: BodyMetricEntity): Long

    @Insert
    suspend fun insertAll(list: List<BodyMetricEntity>)

    @Update
    suspend fun update(e: BodyMetricEntity)

    @Query("DELETE FROM body_metric WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM body_metric")
    suspend fun clear()

    @Query("SELECT uuid FROM body_metric")
    suspend fun uuids(): List<String>
}

data class LastDoneRow(val sessionName: String, val exerciseId: Long, val startedAt: Long, val zoneId: String)

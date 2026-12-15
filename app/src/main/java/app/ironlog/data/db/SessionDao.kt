package app.ironlog.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {
    @Insert
    suspend fun insert(session: SessionEntity): Long

    @Update
    suspend fun update(session: SessionEntity)

    @Query("SELECT * FROM session WHERE id = :id")
    suspend fun getById(id: Long): SessionEntity?

    @Query("SELECT * FROM session WHERE status = 'IN_PROGRESS' ORDER BY startedAt DESC LIMIT 1")
    fun observeInProgress(): Flow<SessionEntity?>

    @Query("SELECT * FROM session WHERE status = 'IN_PROGRESS' ORDER BY startedAt DESC LIMIT 1")
    suspend fun getInProgress(): SessionEntity?

    @Transaction
    @Query("SELECT * FROM session WHERE id = :id")
    fun observeFull(id: Long): Flow<SessionFull?>

    @Transaction
    @Query("SELECT * FROM session WHERE id = :id")
    suspend fun getFull(id: Long): SessionFull?

    @Query("DELETE FROM session WHERE id = :id")
    suspend fun delete(id: Long)

    @Query(
        """SELECT s.id AS id, s.name AS name, s.startedAt AS startedAt, s.endedAt AS endedAt, s.zoneId AS zoneId,
            (SELECT COUNT(*) FROM set_log sl JOIN session_exercise se ON se.id = sl.sessionExerciseId
                WHERE se.sessionId = s.id AND sl.isCompleted = 1) AS setCount,
            (SELECT SUM(sl.weightKg * sl.reps) FROM set_log sl JOIN session_exercise se ON se.id = sl.sessionExerciseId
                WHERE se.sessionId = s.id AND sl.isCompleted = 1 AND sl.setType != 'WARMUP') AS volumeKg,
            (SELECT GROUP_CONCAT(e.name, ', ') FROM (SELECT DISTINCT se.exerciseId AS exId, MIN(se.sortOrder) AS so
                FROM session_exercise se JOIN set_log sl ON sl.sessionExerciseId = se.id
                WHERE se.sessionId = s.id AND sl.isCompleted = 1 GROUP BY se.exerciseId ORDER BY so) x
                JOIN exercise e ON e.id = x.exId) AS exerciseNames,
            s.kind AS kind,
            (SELECT SUM(sl.distanceM) FROM set_log sl JOIN session_exercise se ON se.id = sl.sessionExerciseId
                WHERE se.sessionId = s.id AND sl.isCompleted = 1) AS distanceM,
            (SELECT SUM(sl.durationSec) FROM set_log sl JOIN session_exercise se ON se.id = sl.sessionExerciseId
                WHERE se.sessionId = s.id AND sl.isCompleted = 1 AND sl.distanceM IS NOT NULL) AS cardioSec
        FROM session s WHERE s.status = 'FINISHED' ORDER BY s.startedAt DESC""",
    )
    fun observeFinishedSummaries(): Flow<List<SessionSummaryRow>>

    // --- session_exercise ---

    @Insert
    suspend fun insertExercise(se: SessionExerciseEntity): Long

    @Update
    suspend fun updateExercise(se: SessionExerciseEntity)

    @Update
    suspend fun updateExercises(list: List<SessionExerciseEntity>)

    @Query("SELECT * FROM session_exercise WHERE id = :id")
    suspend fun getExercise(id: Long): SessionExerciseEntity?

    @Query("SELECT * FROM session_exercise WHERE sessionId = :sessionId ORDER BY sortOrder")
    suspend fun exercisesOf(sessionId: Long): List<SessionExerciseEntity>

    @Query("DELETE FROM session_exercise WHERE id = :id")
    suspend fun deleteExercise(id: Long)

    // --- set_log ---

    @Insert
    suspend fun insertSet(set: SetLogEntity): Long

    @Insert
    suspend fun insertSets(sets: List<SetLogEntity>)

    @Update
    suspend fun updateSet(set: SetLogEntity)

    @Update
    suspend fun updateSets(sets: List<SetLogEntity>)

    @Query("SELECT * FROM set_log WHERE id = :id")
    suspend fun getSet(id: Long): SetLogEntity?

    @Query("SELECT * FROM set_log WHERE sessionExerciseId = :seId ORDER BY setIndex")
    suspend fun setsOf(seId: Long): List<SetLogEntity>

    @Query("DELETE FROM set_log WHERE id = :id")
    suspend fun deleteSet(id: Long)
}

package app.ironlog.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ExerciseDao {

    @Transaction
    @Query("SELECT * FROM exercise WHERE deletedAt IS NULL")
    fun observeAllWithMuscles(): Flow<List<ExerciseWithMuscles>>

    @Transaction
    @Query("SELECT * FROM exercise WHERE deletedAt IS NULL")
    suspend fun getAllWithMuscles(): List<ExerciseWithMuscles>

    @Transaction
    @Query("SELECT * FROM exercise WHERE id IN (:ids)")
    fun observeWithMusclesByIds(ids: List<Long>): Flow<List<ExerciseWithMuscles>>

    @Transaction
    @Query("SELECT * FROM exercise WHERE id = :id")
    fun observeWithMuscles(id: Long): Flow<ExerciseWithMuscles?>

    @Transaction
    @Query("SELECT * FROM exercise WHERE id = :id")
    suspend fun getWithMuscles(id: Long): ExerciseWithMuscles?

    @Query("SELECT * FROM exercise WHERE id = :id")
    suspend fun getById(id: Long): ExerciseEntity?

    @Query("SELECT * FROM exercise WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<Long>): List<ExerciseEntity>

    @Query("SELECT COUNT(*) FROM exercise")
    suspend fun count(): Int

    @Query("SELECT * FROM exercise WHERE deletedAt IS NULL AND name = :name COLLATE NOCASE LIMIT 1")
    suspend fun findByName(name: String): ExerciseEntity?

    @Query("SELECT * FROM exercise WHERE sourceId = :sourceId LIMIT 1")
    suspend fun findBySourceId(sourceId: String): ExerciseEntity?

    @Insert
    suspend fun insert(exercise: ExerciseEntity): Long

    @Update
    suspend fun update(exercise: ExerciseEntity)

    /** Own photo files still referenced (soft-deleted exercises included: merge may have adopted them). */
    @Query("SELECT photoPath FROM exercise WHERE photoPath IS NOT NULL")
    suspend fun photoPaths(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMuscles(muscles: List<ExerciseMuscleEntity>)

    @Query("DELETE FROM exercise_muscle WHERE exerciseId = :exerciseId")
    suspend fun deleteMuscles(exerciseId: Long)

    @Query("UPDATE exercise SET isFavorite = :favorite, updatedAt = :now WHERE id = :id")
    suspend fun setFavorite(id: Long, favorite: Boolean, now: Long)

    @Query("UPDATE exercise SET isUnilateral = :on, updatedAt = :now WHERE id = :id")
    suspend fun setUnilateral(id: Long, on: Boolean, now: Long)

    @Query("UPDATE exercise SET notes = :notes, updatedAt = :now WHERE id = :id")
    suspend fun setNotes(id: Long, notes: String?, now: Long)

    @Query("UPDATE exercise SET isHidden = :hidden, updatedAt = :now WHERE id = :id")
    suspend fun setHidden(id: Long, hidden: Boolean, now: Long)

    @Query("UPDATE exercise SET deletedAt = :now, updatedAt = :now WHERE id = :id")
    suspend fun softDelete(id: Long, now: Long)

    @Query(
        """SELECT COUNT(*) FROM session_exercise se JOIN session s ON s.id = se.sessionId
        WHERE se.exerciseId = :id AND s.status != 'DISCARDED'""",
    )
    suspend fun historyCount(id: Long): Int

    @Query("SELECT COUNT(*) FROM routine_exercise WHERE exerciseId = :id")
    suspend fun routineUseCount(id: Long): Int

    /** SPEC §5.6 exercise_usage. In-progress sessions count, discarded ones don't. */
    @Query(
        """SELECT se.exerciseId AS exerciseId,
            MAX(COALESCE(sl.completedAt, s.startedAt)) AS lastUsedAt,
            COUNT(DISTINCT CASE WHEN s.startedAt >= :since THEN s.id END) AS sessionCount90d,
            SUM(CASE WHEN s.startedAt >= :since THEN 1 ELSE 0 END) AS setCount90d
        FROM set_log sl
        JOIN session_exercise se ON se.id = sl.sessionExerciseId
        JOIN session s ON s.id = se.sessionId
        WHERE sl.isCompleted = 1 AND s.status != 'DISCARDED'
        GROUP BY se.exerciseId""",
    )
    fun observeUsage(since: Long): Flow<List<ExerciseUsageRow>>

    /**
     * Completed sets of each exercise's most recent FINISHED session (picker subtitles). Each exercise's latest
     * session is found once (`done` → `latest` → `pick`) and then joined: the former per-row subquery took ~30 s on
     * 80k sets, this ~75 ms (Dec 2026).
     */
    @Query(
        """WITH done AS (
            SELECT se.exerciseId AS exerciseId, s.id AS sessionId, s.startedAt AS startedAt
            FROM set_log sl
            JOIN session_exercise se ON se.id = sl.sessionExerciseId
            JOIN session s ON s.id = se.sessionId
            WHERE sl.isCompleted = 1 AND s.status = 'FINISHED'),
        latest AS (SELECT exerciseId, MAX(startedAt) AS startedAt FROM done GROUP BY exerciseId),
        pick AS (
            SELECT d.exerciseId AS exerciseId, MAX(d.sessionId) AS sessionId FROM done d
            JOIN latest l ON l.exerciseId = d.exerciseId AND l.startedAt = d.startedAt
            GROUP BY d.exerciseId)
        SELECT se.exerciseId AS exerciseId, s.id AS sessionId, s.startedAt AS startedAt, sl.setIndex AS setIndex,
            sl.setType AS setType, sl.weightKg AS weightKg, sl.reps AS reps, sl.durationSec AS durationSec,
            sl.distanceM AS distanceM, sl.rpe AS rpe, sl.repsLeft AS repsLeft, sl.repsRight AS repsRight,
            sl.weightLeftKg AS weightLeftKg, sl.weightRightKg AS weightRightKg,
            sl.durationLeftSec AS durationLeftSec, sl.durationRightSec AS durationRightSec
        FROM pick p
        JOIN session_exercise se ON se.sessionId = p.sessionId AND se.exerciseId = p.exerciseId
        JOIN session s ON s.id = se.sessionId
        JOIN set_log sl ON sl.sessionExerciseId = se.id
        WHERE sl.isCompleted = 1
        ORDER BY se.exerciseId, se.sortOrder, sl.setIndex""",
    )
    fun observeLastSets(): Flow<List<LastSetRow>>

    /** Completed sets of the most recent FINISHED session with [exerciseId], excluding [excludeSessionId]. */
    @Query(
        """SELECT se.exerciseId AS exerciseId, s.id AS sessionId, s.startedAt AS startedAt, sl.setIndex AS setIndex,
            sl.setType AS setType, sl.weightKg AS weightKg, sl.reps AS reps, sl.durationSec AS durationSec,
            sl.distanceM AS distanceM, sl.rpe AS rpe, sl.repsLeft AS repsLeft, sl.repsRight AS repsRight,
            sl.weightLeftKg AS weightLeftKg, sl.weightRightKg AS weightRightKg,
            sl.durationLeftSec AS durationLeftSec, sl.durationRightSec AS durationRightSec
        FROM set_log sl
        JOIN session_exercise se ON se.id = sl.sessionExerciseId
        JOIN session s ON s.id = se.sessionId
        WHERE se.exerciseId = :exerciseId AND sl.isCompleted = 1 AND s.id = (
            SELECT s2.id FROM session s2
            JOIN session_exercise se2 ON se2.sessionId = s2.id
            JOIN set_log sl2 ON sl2.sessionExerciseId = se2.id
            WHERE se2.exerciseId = :exerciseId AND s2.status = 'FINISHED' AND s2.id != :excludeSessionId
                AND sl2.isCompleted = 1
            ORDER BY s2.startedAt DESC LIMIT 1)
        ORDER BY se.sortOrder, sl.setIndex""",
    )
    suspend fun lastSets(exerciseId: Long, excludeSessionId: Long = -1): List<LastSetRow>

    /** Completed sets of the last [count] FINISHED sessions with [exerciseId] (newest first), for progression rules. */
    @Query(
        """SELECT se.exerciseId AS exerciseId, s.id AS sessionId, s.startedAt AS startedAt, sl.setIndex AS setIndex,
            sl.setType AS setType, sl.weightKg AS weightKg, sl.reps AS reps, sl.durationSec AS durationSec,
            sl.distanceM AS distanceM, sl.rpe AS rpe, sl.repsLeft AS repsLeft, sl.repsRight AS repsRight,
            sl.weightLeftKg AS weightLeftKg, sl.weightRightKg AS weightRightKg,
            sl.durationLeftSec AS durationLeftSec, sl.durationRightSec AS durationRightSec
        FROM set_log sl
        JOIN session_exercise se ON se.id = sl.sessionExerciseId
        JOIN session s ON s.id = se.sessionId
        WHERE se.exerciseId = :exerciseId AND sl.isCompleted = 1 AND s.id IN (
            SELECT s2.id FROM session s2
            JOIN session_exercise se2 ON se2.sessionId = s2.id
            JOIN set_log sl2 ON sl2.sessionExerciseId = se2.id
            WHERE se2.exerciseId = :exerciseId AND s2.status = 'FINISHED' AND s2.id != :excludeSessionId
                AND sl2.isCompleted = 1
            GROUP BY s2.id ORDER BY s2.startedAt DESC LIMIT :count)
        ORDER BY s.startedAt DESC, se.sortOrder, sl.setIndex""",
    )
    suspend fun recentSessionSets(exerciseId: Long, excludeSessionId: Long, count: Int): List<LastSetRow>

    /** Every completed set of an exercise, newest session first (SPEC F8.4). */
    @Query(
        """SELECT s.id AS sessionId, s.name AS sessionName, s.startedAt AS startedAt, s.zoneId AS zoneId,
            sl.setIndex AS setIndex, sl.setType AS setType, sl.weightKg AS weightKg, sl.reps AS reps,
            sl.durationSec AS durationSec, sl.rpe AS rpe, sl.repsLeft AS repsLeft, sl.repsRight AS repsRight,
            sl.weightLeftKg AS weightLeftKg, sl.weightRightKg AS weightRightKg,
            sl.durationLeftSec AS durationLeftSec, sl.durationRightSec AS durationRightSec,
            sl.distanceM AS distanceM, sl.notes AS notes
        FROM set_log sl
        JOIN session_exercise se ON se.id = sl.sessionExerciseId
        JOIN session s ON s.id = se.sessionId
        WHERE se.exerciseId = :exerciseId AND sl.isCompleted = 1 AND s.status = 'FINISHED'
        ORDER BY s.startedAt DESC, se.sortOrder, sl.setIndex""",
    )
    fun observeHistory(exerciseId: Long): Flow<List<ExerciseHistoryRow>>

    // --- Alternatives (SPEC §5.1 exercise_alternative) ---

    @Query("SELECT * FROM exercise_alternative WHERE exerciseId = :exerciseId")
    suspend fun alternativesOf(exerciseId: Long): List<ExerciseAlternativeEntity>

    @Query("SELECT * FROM exercise_alternative WHERE exerciseId = :exerciseId")
    fun observeAlternativesOf(exerciseId: Long): Flow<List<ExerciseAlternativeEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAlternativeIgnore(alt: ExerciseAlternativeEntity): Long

    @Query(
        """UPDATE exercise_alternative SET useCount = useCount + 1, lastUsedAt = :now
        WHERE exerciseId = :exerciseId AND alternativeId = :alternativeId AND source = 'LEARNED'""",
    )
    suspend fun bumpLearned(exerciseId: Long, alternativeId: Long, now: Long)

    @Query("DELETE FROM exercise_alternative WHERE exerciseId = :exerciseId AND alternativeId = :alternativeId AND source = 'USER'")
    suspend fun unpin(exerciseId: Long, alternativeId: Long)

    // --- Merge (SPEC F1.5): re-point all history from one exercise to another ---

    @Query("UPDATE session_exercise SET exerciseId = :into WHERE exerciseId = :from")
    suspend fun repointSessionExercises(from: Long, into: Long)

    @Query("UPDATE session_exercise SET swappedFromExerciseId = :into WHERE swappedFromExerciseId = :from")
    suspend fun repointSwappedFrom(from: Long, into: Long)

    @Query("UPDATE routine_exercise SET exerciseId = :into WHERE exerciseId = :from")
    suspend fun repointRoutineExercises(from: Long, into: Long)

    @Query(
        """INSERT OR IGNORE INTO exercise_alternative (exerciseId, alternativeId, source, useCount, lastUsedAt)
        SELECT :into, alternativeId, source, useCount, lastUsedAt FROM exercise_alternative
        WHERE exerciseId = :from AND alternativeId != :into""",
    )
    suspend fun copyAlternativesFrom(from: Long, into: Long)

    @Query(
        """INSERT OR IGNORE INTO exercise_alternative (exerciseId, alternativeId, source, useCount, lastUsedAt)
        SELECT exerciseId, :into, source, useCount, lastUsedAt FROM exercise_alternative
        WHERE alternativeId = :from AND exerciseId != :into""",
    )
    suspend fun copyAlternativesTo(from: Long, into: Long)

    @Query("DELETE FROM exercise_alternative WHERE exerciseId = :id OR alternativeId = :id")
    suspend fun deleteAlternativesOf(id: Long)
}

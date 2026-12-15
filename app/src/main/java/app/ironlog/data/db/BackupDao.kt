package app.ironlog.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

/** Raw table access for JSON backup/restore (SPEC F13.1). */
@Dao
interface BackupDao {
    @Query("SELECT * FROM exercise")
    suspend fun exercises(): List<ExerciseEntity>

    @Query("SELECT * FROM exercise_muscle")
    suspend fun exerciseMuscles(): List<ExerciseMuscleEntity>

    @Query("SELECT * FROM exercise_alternative")
    suspend fun alternatives(): List<ExerciseAlternativeEntity>

    @Query("SELECT * FROM routine")
    suspend fun routines(): List<RoutineEntity>

    @Query("SELECT * FROM routine_exercise")
    suspend fun routineExercises(): List<RoutineExerciseEntity>

    @Query("SELECT * FROM routine_set")
    suspend fun routineSets(): List<RoutineSetEntity>

    @Query("SELECT * FROM program")
    suspend fun programs(): List<ProgramEntity>

    @Query("SELECT * FROM program_day")
    suspend fun programDays(): List<ProgramDayEntity>

    @Query("SELECT * FROM session")
    suspend fun sessions(): List<SessionEntity>

    @Query("SELECT * FROM session_exercise")
    suspend fun sessionExercises(): List<SessionExerciseEntity>

    @Query("SELECT * FROM set_log")
    suspend fun setLogs(): List<SetLogEntity>

    @Query("SELECT * FROM plate_inventory")
    suspend fun plates(): List<PlateEntity>

    @Query("SELECT * FROM bar")
    suspend fun bars(): List<BarEntity>

    @Query("SELECT * FROM body_metric")
    suspend fun bodyMetrics(): List<BodyMetricEntity>

    @Insert suspend fun insertBodyMetrics(list: List<BodyMetricEntity>)

    @Query("DELETE FROM body_metric")
    suspend fun clearBodyMetrics()

    @Insert suspend fun insertExercise(e: ExerciseEntity): Long

    /**
     * Changes since the last auto-backup (F13.2 "daily if anything changed"): latest edit times plus row counts,
     * so inserts and deletes without an updatedAt also show up.
     */
    @Query(
        """
        SELECT (SELECT IFNULL(MAX(updatedAt), 0) FROM exercise) || ':' || (SELECT COUNT(*) FROM exercise)
        || ':' || (SELECT IFNULL(MAX(updatedAt), 0) FROM routine) || ':' || (SELECT COUNT(*) FROM routine_set)
        || ':' || (SELECT IFNULL(MAX(updatedAt), 0) FROM program) || ':' || (SELECT COUNT(*) FROM program_day)
        || ':' || (SELECT IFNULL(MAX(updatedAt), 0) FROM session) || ':' || (SELECT COUNT(*) FROM session)
        || ':' || (SELECT COUNT(*) FROM set_log) || ':' || (SELECT IFNULL(MAX(completedAt), 0) FROM set_log)
        || ':' || (SELECT IFNULL(MAX(updatedAt), 0) FROM body_metric) || ':' || (SELECT COUNT(*) FROM body_metric)
        || ':' || (SELECT IFNULL(MAX(updatedAt), 0) FROM gps_activity) || ':' || (SELECT COUNT(*) FROM gps_activity)
        || ':' || (SELECT COUNT(*) FROM plate_inventory) || ':' || (SELECT COUNT(*) FROM bar)
        """,
    )
    suspend fun changeFingerprint(): String

    /** Merge import: an exercise that already exists here takes the backup's photo only if it has none. */
    @Query("UPDATE exercise SET photoPath = :photo WHERE id = :id AND photoPath IS NULL")
    suspend fun setPhotoIfNone(id: Long, photo: String)

    /** A restored row points at a photo the backup didn't contain (bare .json backup): back to the stock photo. */
    @Query("UPDATE exercise SET photoPath = NULL WHERE photoPath = :name")
    suspend fun clearPhotoPath(name: String)

    @Insert suspend fun insertExerciseMuscles(list: List<ExerciseMuscleEntity>)

    @Insert suspend fun insertAlternatives(list: List<ExerciseAlternativeEntity>)

    @Insert suspend fun insertRoutine(e: RoutineEntity): Long

    @Insert suspend fun insertRoutineExercise(e: RoutineExerciseEntity): Long

    @Insert suspend fun insertRoutineSets(list: List<RoutineSetEntity>)

    @Insert suspend fun insertProgram(e: ProgramEntity): Long

    @Insert suspend fun insertProgramDay(e: ProgramDayEntity): Long

    @Insert suspend fun insertSession(e: SessionEntity): Long

    @Insert suspend fun insertSessionExercise(e: SessionExerciseEntity): Long

    @Insert suspend fun insertSetLogs(list: List<SetLogEntity>)

    @Insert suspend fun insertPlates(list: List<PlateEntity>)

    @Insert suspend fun insertBars(list: List<BarEntity>)

    @Query("SELECT id, uuid FROM exercise")
    suspend fun exerciseUuids(): List<IdUuid>

    @Query("SELECT id, uuid FROM routine")
    suspend fun routineUuids(): List<IdUuid>

    @Query("SELECT id, uuid FROM program")
    suspend fun programUuids(): List<IdUuid>

    @Query("SELECT id, uuid FROM session")
    suspend fun sessionUuids(): List<IdUuid>

    @Query("DELETE FROM set_log")
    suspend fun clearSetLogs()

    @Query("DELETE FROM session_exercise")
    suspend fun clearSessionExercises()

    @Query("DELETE FROM session")
    suspend fun clearSessions()

    @Query("DELETE FROM program_day")
    suspend fun clearProgramDays()

    @Query("DELETE FROM program")
    suspend fun clearPrograms()

    @Query("DELETE FROM routine_set")
    suspend fun clearRoutineSets()

    @Query("DELETE FROM routine_exercise")
    suspend fun clearRoutineExercises()

    @Query("DELETE FROM routine")
    suspend fun clearRoutines()

    @Query("DELETE FROM exercise_alternative")
    suspend fun clearAlternatives()

    @Query("DELETE FROM exercise_muscle")
    suspend fun clearExerciseMuscles()

    @Query("DELETE FROM exercise")
    suspend fun clearExercises()

    @Query("DELETE FROM plate_inventory")
    suspend fun clearPlates()

    @Query("DELETE FROM bar")
    suspend fun clearBars()
}

data class IdUuid(val id: Long, val uuid: String)

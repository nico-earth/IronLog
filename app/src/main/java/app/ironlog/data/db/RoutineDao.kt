package app.ironlog.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface RoutineDao {
    @Query("SELECT * FROM routine ORDER BY sortOrder, name COLLATE NOCASE")
    fun observeRoutines(): Flow<List<RoutineEntity>>

    @Query("SELECT * FROM routine")
    suspend fun allRoutines(): List<RoutineEntity>

    @Transaction
    @Query("SELECT * FROM routine ORDER BY sortOrder, name COLLATE NOCASE")
    fun observeRoutinesFull(): Flow<List<RoutineFull>>

    @Transaction
    @Query("SELECT * FROM routine WHERE id = :id")
    fun observeFull(id: Long): Flow<RoutineFull?>

    @Transaction
    @Query("SELECT * FROM routine WHERE id = :id")
    suspend fun getFull(id: Long): RoutineFull?

    @Query("SELECT * FROM routine WHERE id = :id")
    suspend fun getById(id: Long): RoutineEntity?

    @Query("SELECT COALESCE(MAX(sortOrder), -1) + 1 FROM routine")
    suspend fun nextSortOrder(): Int

    @Insert
    suspend fun insert(routine: RoutineEntity): Long

    @Update
    suspend fun update(routine: RoutineEntity)

    @Query("DELETE FROM routine WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE routine SET lastPerformedAt = :at, updatedAt = :at WHERE id = :id")
    suspend fun markPerformed(id: Long, at: Long)

    @Insert
    suspend fun insertExercise(re: RoutineExerciseEntity): Long

    @Update
    suspend fun updateExercise(re: RoutineExerciseEntity)

    @Query("SELECT * FROM routine_exercise WHERE id = :id")
    suspend fun getExercise(id: Long): RoutineExerciseEntity?

    @Query("SELECT * FROM routine_exercise WHERE routineId = :routineId ORDER BY sortOrder")
    suspend fun exercisesOf(routineId: Long): List<RoutineExerciseEntity>

    @Query("DELETE FROM routine_exercise WHERE id IN (:ids)")
    suspend fun deleteExercises(ids: List<Long>)

    @Query("UPDATE routine_exercise SET exerciseId = :exerciseId WHERE id = :id")
    suspend fun setExercise(id: Long, exerciseId: Long)

    @Insert
    suspend fun insertSets(sets: List<RoutineSetEntity>)

    @Query("DELETE FROM routine_set WHERE routineExerciseId = :routineExerciseId")
    suspend fun deleteSetsOf(routineExerciseId: Long)

    @Query("SELECT * FROM routine_set WHERE routineExerciseId = :routineExerciseId ORDER BY setIndex")
    suspend fun setsOf(routineExerciseId: Long): List<RoutineSetEntity>
}

@Dao
interface ProgramDao {
    @Transaction
    @Query("SELECT * FROM program ORDER BY isActive DESC, name COLLATE NOCASE")
    fun observePrograms(): Flow<List<ProgramWithDays>>

    @Query("SELECT * FROM program")
    suspend fun allPrograms(): List<ProgramEntity>

    @Transaction
    @Query("SELECT * FROM program WHERE isActive = 1 LIMIT 1")
    fun observeActive(): Flow<ProgramWithDays?>

    @Transaction
    @Query("SELECT * FROM program WHERE isActive = 1 LIMIT 1")
    suspend fun getActive(): ProgramWithDays?

    @Transaction
    @Query("SELECT * FROM program WHERE id = :id")
    suspend fun getFull(id: Long): ProgramWithDays?

    @Query("SELECT * FROM program WHERE id = :id")
    suspend fun getById(id: Long): ProgramEntity?

    @Insert
    suspend fun insert(program: ProgramEntity): Long

    @Update
    suspend fun update(program: ProgramEntity)

    @Query("DELETE FROM program WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE program SET isActive = 0")
    suspend fun deactivateAll()

    @Query("UPDATE program SET isActive = 1 WHERE id = :id")
    suspend fun activate(id: Long)

    @Query("UPDATE program SET currentDayIndex = :index, updatedAt = :now WHERE id = :id")
    suspend fun setCurrentDay(id: Long, index: Int, now: Long)

    @Insert
    suspend fun insertDay(day: ProgramDayEntity): Long

    @Update
    suspend fun updateDay(day: ProgramDayEntity)

    @Query("DELETE FROM program_day WHERE id IN (:ids)")
    suspend fun deleteDays(ids: List<Long>)

    @Query("SELECT * FROM program_day WHERE id = :id")
    suspend fun getDay(id: Long): ProgramDayEntity?
}

@Dao
interface PlateDao {
    @Query("SELECT * FROM plate_inventory ORDER BY nominalUnit, weight DESC")
    fun observePlates(): Flow<List<PlateEntity>>

    @Query("SELECT * FROM bar ORDER BY nominalUnit, weight DESC")
    fun observeBars(): Flow<List<BarEntity>>

    @Query("SELECT COUNT(*) FROM plate_inventory")
    suspend fun plateCount(): Int

    @Insert
    suspend fun insertPlates(plates: List<PlateEntity>)

    @Insert
    suspend fun insertBars(bars: List<BarEntity>)

    @Update
    suspend fun updatePlate(plate: PlateEntity)

    @Update
    suspend fun updateBar(bar: BarEntity)

    @Query("DELETE FROM plate_inventory WHERE id = :id")
    suspend fun deletePlate(id: Long)

    @Query("DELETE FROM bar WHERE id = :id")
    suspend fun deleteBar(id: Long)
}

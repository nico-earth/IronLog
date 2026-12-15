package app.ironlog.data.repo

import androidx.room.withTransaction
import app.ironlog.data.db.IronLogDatabase
import app.ironlog.data.db.RoutineDao
import app.ironlog.data.db.RoutineEntity
import app.ironlog.data.db.RoutineExerciseEntity
import app.ironlog.data.db.RoutineFull
import app.ironlog.data.db.RoutineSetEntity
import app.ironlog.data.db.SessionFull
import app.ironlog.domain.model.ProgressionRule
import app.ironlog.domain.model.RoutineDraft
import app.ironlog.domain.model.RoutineExerciseDraft
import app.ironlog.domain.model.RoutineSetDraft
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

/** Routines = workout templates (SPEC §5.2, F3.1–F3.2). */
@Singleton
class RoutineRepository @Inject constructor(
    private val db: IronLogDatabase,
    private val dao: RoutineDao,
    private val time: TimeSource,
) {
    val routines: Flow<List<RoutineEntity>> = dao.observeRoutines()
    val routinesFull: Flow<List<RoutineFull>> = dao.observeRoutinesFull()

    fun observe(id: Long): Flow<RoutineFull?> = dao.observeFull(id)

    suspend fun draft(id: Long): RoutineDraft? {
        val full = dao.getFull(id) ?: return null
        return RoutineDraft(
            id = id,
            name = full.routine.name,
            notes = full.routine.notes.orEmpty(),
            progression = full.routine.progression,
            exercises = full.exercises.sortedBy { it.routineExercise.sortOrder }.map { re ->
                RoutineExerciseDraft(
                    id = re.routineExercise.id,
                    exerciseId = re.routineExercise.exerciseId,
                    supersetGroup = re.routineExercise.supersetGroup,
                    restSec = re.routineExercise.restSec,
                    notes = re.routineExercise.notes.orEmpty(),
                    progression = re.routineExercise.ownProgression,
                    sets = re.sets.sortedBy { it.setIndex }.map {
                        RoutineSetDraft(it.setType, it.targetRepsMin, it.targetRepsMax, it.targetWeightKg, it.targetRpe)
                    },
                )
            },
        )
    }

    /**
     * Save keeping routine_exercise ids stable for existing slots, so sessions linked to a slot
     * ("Always use in routine", finish write-back) keep working after edits.
     */
    suspend fun save(draft: RoutineDraft): Long = db.withTransaction {
        val now = time.now()
        val name = draft.name.trim().ifEmpty { "Routine" }
        val routineId = if (draft.id == 0L) {
            dao.insert(
                RoutineEntity(
                    uuid = UUID.randomUUID().toString(),
                    name = name,
                    notes = draft.notes.ifBlank {
                        null
                    },
                    sortOrder = dao.nextSortOrder(),
                    createdAt = now,
                    updatedAt = now,
                    progression = draft.progression,
                )
            )
        } else {
            val old = dao.getById(draft.id) ?: error("Routine ${draft.id} not found")
            dao.update(old.copy(name = name, notes = draft.notes.ifBlank { null }, updatedAt = now, progression = draft.progression))
            draft.id
        }
        val keep = draft.exercises.map { it.id }.filter { it != 0L }.toSet()
        val removed = dao.exercisesOf(routineId).map { it.id }.filter { it !in keep }
        if (removed.isNotEmpty()) dao.deleteExercises(removed)
        draft.exercises.forEachIndexed { index, ex ->
            val entity = RoutineExerciseEntity(
                id = ex.id,
                routineId = routineId,
                exerciseId = ex.exerciseId,
                sortOrder = index,
                supersetGroup = ex.supersetGroup,
                restSec = ex.restSec,
                notes = ex.notes.ifBlank { null },
                progression = ex.progression ?: ProgressionRule.DOUBLE,
                progressionOwn = ex.progression != null,
            )
            val reId = if (ex.id == 0L) dao.insertExercise(entity) else entity.id.also { dao.updateExercise(entity) }
            dao.deleteSetsOf(reId)
            dao.insertSets(
                ex.sets.mapIndexed { i, s ->
                    RoutineSetEntity(
                        routineExerciseId = reId,
                        setIndex = i,
                        setType = s.setType,
                        targetRepsMin = s.repsMin,
                        targetRepsMax = s.repsMax,
                        targetWeightKg = s.weightKg,
                        targetRpe = s.rpe,
                    )
                },
            )
        }
        routineId
    }

    suspend fun duplicate(id: Long): Long? {
        val d = draft(id) ?: return null
        return save(
            d.copy(
                id = 0,
                name = "${d.name} (copy)",
                exercises = d.exercises.map { it.copy(id = 0) },
            ),
        )
    }

    suspend fun delete(id: Long) = dao.delete(id)

    /** F3.5: save a finished (e.g. freestyle) session as a new routine. Returns the new routine id. */
    suspend fun createFromSession(session: SessionFull, name: String): Long = save(fromSession(session, name))

    companion object {
        /**
         * Exercises with at least one completed set, in session order, superset groups kept; each completed
         * set becomes a target with its exact weight and reps (warm-ups stay warm-ups).
         */
        fun fromSession(session: SessionFull, name: String): RoutineDraft = RoutineDraft(
            name = name,
            exercises = session.exercises.sortedBy { it.sessionExercise.sortOrder }.mapNotNull { ex ->
                val done = ex.sets.filter { it.isCompleted }.sortedBy { it.setIndex }
                if (done.isEmpty()) return@mapNotNull null
                RoutineExerciseDraft(
                    exerciseId = ex.sessionExercise.exerciseId,
                    supersetGroup = ex.sessionExercise.supersetGroup,
                    restSec = ex.sessionExercise.restSec,
                    notes = ex.sessionExercise.notes.orEmpty(),
                    sets = done.map { RoutineSetDraft(it.setType, it.reps, it.reps, it.weightKg, null) },
                )
            },
        )
    }
}

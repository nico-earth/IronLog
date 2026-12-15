package app.ironlog.data.repo

import app.ironlog.data.db.ExerciseWithMuscles
import app.ironlog.data.db.LastSetRow
import app.ironlog.data.db.SetLogEntity
import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.domain.model.Mechanic
import app.ironlog.domain.model.MuscleRole
import app.ironlog.domain.model.PastSet

fun ExerciseWithMuscles.toInfo(): ExerciseInfo = ExerciseInfo(
    id = exercise.id,
    name = exercise.name,
    aliases = exercise.aliases?.split(';')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty(),
    category = exercise.category,
    equipment = exercise.equipment,
    trackingType = exercise.trackingType,
    movementPattern = exercise.movementPattern,
    mechanic = exercise.mechanic,
    primaryMuscles = muscles.filter { it.role == MuscleRole.PRIMARY }.map { it.muscle }.toSet(),
    secondaryMuscles = muscles.filter { it.role == MuscleRole.SECONDARY }.map { it.muscle }.toSet(),
    isFavorite = exercise.isFavorite,
    isHidden = exercise.isHidden,
    isDeleted = exercise.deletedAt != null,
    isCommon = exercise.isCommon,
    weightIncrementKg = exercise.weightIncrementKg,
    defaultRestSec = exercise.defaultRestSec,
    weightUnit = exercise.weightUnit,
    sourceId = exercise.sourceId,
    photoPath = exercise.photoPath,
    isUnilateral = exercise.isUnilateral,
    notes = exercise.notes,
)

fun LastSetRow.toPastSet(): PastSet =
    PastSet(
        setIndex, setType, weightKg, reps, durationSec, distanceM, rpe, repsLeft, repsRight, weightLeftKg, weightRightKg,
        durationLeftSec, durationRightSec,
    )

fun SetLogEntity.toPastSet(): PastSet =
    PastSet(
        setIndex, setType, weightKg, reps, durationSec, distanceM, rpe, repsLeft, repsRight, weightLeftKg, weightRightKg,
        durationLeftSec, durationRightSec,
    )

/** Rest for an exercise: slot override > exercise default > global default by mechanic (SPEC §5.5). */
fun restSecondsFor(slotRestSec: Int?, exercise: ExerciseInfo?, compoundDefault: Int, isolationDefault: Int): Int =
    slotRestSec ?: exercise?.defaultRestSec ?: if (exercise?.mechanic == Mechanic.ISOLATION) isolationDefault else compoundDefault

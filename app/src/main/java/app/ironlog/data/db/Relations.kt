package app.ironlog.data.db

import androidx.room.Embedded
import androidx.room.Relation
import app.ironlog.domain.model.SetType

data class ExerciseWithMuscles(
    @Embedded val exercise: ExerciseEntity,
    @Relation(parentColumn = "id", entityColumn = "exerciseId")
    val muscles: List<ExerciseMuscleEntity>,
)

data class RoutineExerciseWithSets(
    @Embedded val routineExercise: RoutineExerciseEntity,
    @Relation(parentColumn = "id", entityColumn = "routineExerciseId")
    val sets: List<RoutineSetEntity>,
)

data class RoutineFull(
    @Embedded val routine: RoutineEntity,
    @Relation(entity = RoutineExerciseEntity::class, parentColumn = "id", entityColumn = "routineId")
    val exercises: List<RoutineExerciseWithSets>,
)

data class SessionExerciseWithSets(
    @Embedded val sessionExercise: SessionExerciseEntity,
    @Relation(parentColumn = "id", entityColumn = "sessionExerciseId")
    val sets: List<SetLogEntity>,
)

data class SessionFull(
    @Embedded val session: SessionEntity,
    @Relation(entity = SessionExerciseEntity::class, parentColumn = "id", entityColumn = "sessionId")
    val exercises: List<SessionExerciseWithSets>,
)

data class ProgramWithDays(
    @Embedded val program: ProgramEntity,
    @Relation(parentColumn = "id", entityColumn = "programId")
    val days: List<ProgramDayEntity>,
)

/** Row of the `exercise_usage` derived view (SPEC §5.6). */
data class ExerciseUsageRow(
    val exerciseId: Long,
    val lastUsedAt: Long?,
    val sessionCount90d: Int,
    val setCount90d: Int,
)

/** A completed set of an exercise's most recent finished session. */
data class LastSetRow(
    val exerciseId: Long,
    val sessionId: Long,
    val startedAt: Long,
    val setIndex: Int,
    val setType: SetType,
    val weightKg: Double?,
    val reps: Int?,
    val durationSec: Int?,
    val distanceM: Double?,
    val rpe: Double? = null,
    val repsLeft: Int? = null,
    val repsRight: Int? = null,
    val weightLeftKg: Double? = null,
    val weightRightKg: Double? = null,
    val durationLeftSec: Int? = null,
    val durationRightSec: Int? = null,
)

/** History list row (SPEC F8.1). */
data class SessionSummaryRow(
    val id: Long,
    val name: String,
    val startedAt: Long,
    val endedAt: Long?,
    val zoneId: String,
    val setCount: Int,
    val volumeKg: Double?,
    val exerciseNames: String?,
    val kind: app.ironlog.domain.model.SessionKind = app.ironlog.domain.model.SessionKind.GYM,
    /** Sum of completed cardio-set distances (treadmill, bike…), meters. */
    val distanceM: Double? = null,
    val cardioSec: Int? = null,
)

/** Completed set with its session date, for per-exercise history (SPEC F8.4). */
data class ExerciseHistoryRow(
    val sessionId: Long,
    val sessionName: String,
    val startedAt: Long,
    val zoneId: String,
    val setIndex: Int,
    val setType: SetType,
    val weightKg: Double?,
    val reps: Int?,
    val durationSec: Int?,
    val rpe: Double?,
    val repsLeft: Int? = null,
    val repsRight: Int? = null,
    val weightLeftKg: Double? = null,
    val weightRightKg: Double? = null,
    val distanceM: Double? = null,
    val notes: String? = null,
    val durationLeftSec: Int? = null,
    val durationRightSec: Int? = null,
)

data class BestRow(val exerciseId: Long, val bestWeightKg: Double?)

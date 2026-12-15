package app.ironlog.domain.model

/** Editable routine template (SPEC F3.1). id = 0 means "not saved yet". */
data class RoutineDraft(
    val id: Long = 0,
    val name: String = "",
    val notes: String = "",
    val exercises: List<RoutineExerciseDraft> = emptyList(),
    /** Rule for the exercises that follow the routine; null = the default in Settings. */
    val progression: ProgressionRule? = null,
)

data class RoutineExerciseDraft(
    val id: Long = 0,
    val exerciseId: Long,
    val supersetGroup: Int? = null,
    val restSec: Int? = null,
    val notes: String = "",
    val sets: List<RoutineSetDraft> = List(3) { RoutineSetDraft() },
    /** This exercise's own rule; null = the routine's. */
    val progression: ProgressionRule? = null,
)

data class RoutineSetDraft(
    val setType: SetType = SetType.WORKING,
    val repsMin: Int? = 8,
    val repsMax: Int? = 12,
    val weightKg: Double? = null,
    val rpe: Double? = null,
)

/** Editable program (SPEC F3.4). Days keep their ids so the rotation pointer survives edits. */
data class ProgramDraft(
    val id: Long = 0,
    val name: String = "",
    val notes: String = "",
    val days: List<ProgramDayDraft> = emptyList(),
    val makeActive: Boolean = false,
    /** ROTATION (default) or WEEKDAYS (F3.4b: each day pinned to a weekday). */
    val scheduleMode: ScheduleMode = ScheduleMode.ROTATION,
)

data class ProgramDayDraft(
    val id: Long = 0,
    val label: String,
    val type: ProgramDayType,
    val routineId: Long? = null,
    val cardioPlan: String = "",
    /** 1 = Monday … 7 = Sunday; WEEKDAYS mode only. */
    val weekday: Int? = null,
    /** Stable key for UI lists (new days have id 0). */
    val key: Long = 0,
)

/** Custom exercise form (SPEC F1.3). */
data class ExerciseDraft(
    val id: Long = 0,
    val name: String = "",
    val aliases: String = "",
    val trackingType: TrackingType = TrackingType.WEIGHT_REPS,
    val category: ExerciseCategory = ExerciseCategory.STRENGTH,
    val equipment: Equipment = Equipment.BARBELL,
    val movementPattern: MovementPattern? = null,
    val mechanic: Mechanic? = Mechanic.COMPOUND,
    val primaryMuscles: Set<Muscle> = emptySet(),
    val secondaryMuscles: Set<Muscle> = emptySet(),
    val defaultRestSec: Int? = null,
    val weightIncrementKg: Double? = null,
    /** null = follow the global weight unit. */
    val weightUnit: WeightUnit? = null,
    val notes: String = "",
    val isUnilateral: Boolean = false,
)

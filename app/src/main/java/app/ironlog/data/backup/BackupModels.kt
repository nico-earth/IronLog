package app.ironlog.data.backup

import app.ironlog.domain.model.ActivityType
import app.ironlog.domain.model.AlternativeSource
import app.ironlog.domain.model.BodyFatMethod
import app.ironlog.domain.model.BodyMetricType
import app.ironlog.domain.model.DistanceUnit
import app.ironlog.domain.model.E1rmFormula
import app.ironlog.domain.model.Equipment
import app.ironlog.domain.model.ExerciseCategory
import app.ironlog.domain.model.Mechanic
import app.ironlog.domain.model.MovementPattern
import app.ironlog.domain.model.Muscle
import app.ironlog.domain.model.MuscleRole
import app.ironlog.domain.model.ProgramDayType
import app.ironlog.domain.model.ProgressionRule
import app.ironlog.domain.model.ScheduleMode
import app.ironlog.domain.model.SessionKind
import app.ironlog.domain.model.SessionStatus
import app.ironlog.domain.model.SetType
import app.ironlog.domain.model.ThemeMode
import app.ironlog.domain.model.TrackingType
import app.ironlog.domain.model.WeightUnit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Full JSON backup (SPEC F13.1): `{"format":"ironlog-backup","version":2,"exportedAt":…,"exercises":[…],…}`.
 * Version 2 (M4) adds own exercise photos; it is stored as `backup.json` inside a zip with `photos/` (see
 * [BackupArchive]). Version 1 files and bare .json backups still import.
 * Rows reference each other by uuid (or by position inside their parent), never by database id, so a
 * backup can be imported into any install (replace) or merged by uuid.
 */
@Serializable
data class BackupFile(
    val format: String = FORMAT,
    val version: Int = VERSION,
    val exportedAt: Long,
    val exercises: List<BExercise> = emptyList(),
    val alternatives: List<BAlternative> = emptyList(),
    val routines: List<BRoutine> = emptyList(),
    val programs: List<BProgram> = emptyList(),
    val sessions: List<BSession> = emptyList(),
    val plates: List<BPlate> = emptyList(),
    val bars: List<BBar> = emptyList(),
    val settings: BSettings? = null,
    /** Since M2 (older backups simply have none). */
    val bodyMetrics: List<BBodyMetric> = emptyList(),
    /** Since M3: finished GPS activities with their raw points and splits. */
    val activities: List<BActivity> = emptyList(),
    /** Since M5: saved AI weekly reviews (the API key is never backed up). Additive, so the version stays 4. */
    val aiReviews: List<BAiReview> = emptyList(),
    /** Since v5 (Dec 2026): the meal logger. Older backups have none and import with an empty food diary. */
    val nutrition: BNutrition? = null,
    /** Since Dec 2026, additive: steps per day, counted by the phone. */
    val steps: List<BStepDay> = emptyList(),
) {
    companion object {
        const val FORMAT = "ironlog-backup"
        const val VERSION = 5
    }
}

@Serializable
data class BExercise(
    val uuid: String,
    val name: String,
    val aliases: String? = null,
    val trackingType: TrackingType,
    val category: ExerciseCategory,
    val equipment: Equipment,
    val movementPattern: MovementPattern? = null,
    val mechanic: Mechanic? = null,
    val isUnilateral: Boolean = false,
    val defaultRestSec: Int? = null,
    val weightIncrementKg: Double? = null,
    val barWeightKg: Double? = null,
    val notes: String? = null,
    val videoUrl: String? = null,
    val isCustom: Boolean = false,
    val isFavorite: Boolean = false,
    val isHidden: Boolean = false,
    val isCommon: Boolean = false,
    val weightUnit: WeightUnit? = null,
    val sourceId: String? = null,
    val deletedAt: Long? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val muscles: List<BMuscle> = emptyList(),
    /** Since version 2: own photo, a file under `photos/` in the backup zip (absent in a bare .json backup). */
    val photo: String? = null,
)

@Serializable
data class BMuscle(val muscle: Muscle, val role: MuscleRole)

@Serializable
data class BAlternative(
    val exerciseUuid: String,
    val alternativeUuid: String,
    val source: AlternativeSource,
    val useCount: Int,
    val lastUsedAt: Long? = null,
)

@Serializable
data class BRoutine(
    val uuid: String,
    val name: String,
    val notes: String? = null,
    val sortOrder: Int,
    val lastPerformedAt: Long? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val exercises: List<BRoutineExercise> = emptyList(),
    /** Since Dec 2026 (DB v17): the rule of the exercises that follow the routine; null = the Settings default. */
    val progression: ProgressionRule? = null,
)

@Serializable
data class BRoutineExercise(
    val exerciseUuid: String,
    val sortOrder: Int,
    val supersetGroup: Int? = null,
    val restSec: Int? = null,
    val notes: String? = null,
    val sets: List<BRoutineSet> = emptyList(),
    /** Since version 3 (SPEC F12). Older backups: on, the default. */
    val progression: ProgressionRule = ProgressionRule.DOUBLE,
    /** Since Dec 2026: [progression] is the exercise's own choice. Absent: own unless Double, as in the v17 migration. */
    val progressionOwn: Boolean? = null,
)

@Serializable
data class BRoutineSet(
    val setIndex: Int,
    val setType: SetType,
    val targetRepsMin: Int? = null,
    val targetRepsMax: Int? = null,
    val targetWeightKg: Double? = null,
    val targetRpe: Double? = null,
    val targetDurationSec: Int? = null,
    val targetDistanceM: Double? = null,
)

@Serializable
data class BProgram(
    val uuid: String,
    val name: String,
    val notes: String? = null,
    val isActive: Boolean,
    val currentDayIndex: Int,
    val scheduleMode: ScheduleMode,
    val createdAt: Long,
    val updatedAt: Long,
    val days: List<BProgramDay> = emptyList(),
)

@Serializable
data class BProgramDay(
    val dayIndex: Int,
    val label: String,
    val type: ProgramDayType,
    val routineUuid: String? = null,
    val cardioPlan: String? = null,
    val weekday: Int? = null,
)

/** A reference to a routine slot: routine uuid + position in its exercise list. */
@Serializable
data class BSlotRef(val routineUuid: String, val position: Int)

/** A reference to a program day: program uuid + position. */
@Serializable
data class BDayRef(val programUuid: String, val position: Int)

@Serializable
data class BSession(
    val uuid: String,
    val routineUuid: String? = null,
    val programDay: BDayRef? = null,
    val name: String,
    val startedAt: Long,
    val endedAt: Long? = null,
    val zoneId: String,
    val notes: String? = null,
    val bodyweightKg: Double? = null,
    val status: SessionStatus,
    val perceivedEffort: Int? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val exercises: List<BSessionExercise> = emptyList(),
    /** Since M3 (manual cardio sessions). */
    val kind: SessionKind = SessionKind.GYM,
    /** Since M4: "jefit" for imported sessions. */
    val importSource: String? = null,
    val caloriesManual: Int? = null,
)

@Serializable
data class BSessionExercise(
    val exerciseUuid: String,
    val sortOrder: Int,
    val supersetGroup: Int? = null,
    val notes: String? = null,
    val swappedFromExerciseUuid: String? = null,
    val isSwappedOut: Boolean = false,
    val routineSlot: BSlotRef? = null,
    val skipped: Boolean = false,
    val restSec: Int? = null,
    val sets: List<BSetLog> = emptyList(),
)

@Serializable
data class BSetLog(
    val uuid: String,
    val setIndex: Int,
    val setType: SetType,
    val weightKg: Double? = null,
    val reps: Int? = null,
    val durationSec: Int? = null,
    val distanceM: Double? = null,
    val rpe: Double? = null,
    val rir: Int? = null,
    val isCompleted: Boolean,
    val completedAt: Long? = null,
    val notes: String? = null,
    val isPr: Boolean = false,
    val targetRepsMin: Int? = null,
    val targetRepsMax: Int? = null,
    // Since M3: optional cardio fields (F6.1).
    val calories: Int? = null,
    val avgHr: Int? = null,
    val maxHr: Int? = null,
    val inclinePct: Double? = null,
    val level: Double? = null,
    // Since version 3: per-side reps and the progression chip.
    val repsLeft: Int? = null,
    val repsRight: Int? = null,
    val hint: String? = null,
    // Since Dec 2026 (DB v9): per-side weights.
    val weightLeftKg: Double? = null,
    val weightRightKg: Double? = null,
    // Since Dec 2026 (DB v16): per-side times.
    val durationLeftSec: Int? = null,
    val durationRightSec: Int? = null,
)

@Serializable
data class BPlate(val weight: Double, val nominalUnit: WeightUnit, val pairs: Int, val color: String? = null)

@Serializable
data class BBar(val name: String, val weight: Double, val nominalUnit: WeightUnit, val isDefault: Boolean = false)

@Serializable
data class BSettings(
    val unitWeight: WeightUnit,
    val unitDistance: DistanceUnit,
    val showRpeColumn: Boolean,
    val defaultRestCompoundSec: Int,
    val defaultRestIsolationSec: Int,
    val restTimerSound: Boolean,
    val restTimerVibrate: Boolean,
    val keepScreenOnDuringWorkout: Boolean,
    val firstDayOfWeek: String,
    val e1rmFormula: E1rmFormula,
    val themeMode: ThemeMode,
    // Since M2: defaults keep M1 backups readable.
    val secondaryMuscleSetWeight: Double = 0.5,
    val weeklySetTargetMin: Int = 10,
    val weeklySetTargetMax: Int = 20,
    val streakMinSessions: Int = 3,
    // Null in backups made before body weight got its own unit.
    val unitBodyWeight: WeightUnit? = null,
    // Since M3; null = keep the current value.
    val gpsAutoPause: Boolean? = null,
    val gpsAudioCues: Boolean? = null,
    val mapTiles: Boolean? = null,
    // Since Dec 2026; null = keep the current value.
    val holdToLogSec: Int? = null,
    val userId: String? = null,
    val maxWorkoutMin: Int? = null,
    // Since v5: food settings + nutrition profile; null = keep the current values.
    val food: BFoodSettings? = null,
    // Since Dec 2026; null = keep the current value.
    val progressionDefault: ProgressionRule? = null,
)

@Serializable
data class BBodyMetric(
    val uuid: String,
    val date: String,
    val type: BodyMetricType,
    val value: Double,
    val notes: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    // Since Dec 2026 (DB v12), optional.
    val method: BodyFatMethod? = null,
    val details: String? = null,
)

/** A finished GPS activity (SPEC §5.4). Points are kept raw (filtered ones too) so stats can be recomputed later. */
@Serializable
data class BActivity(
    val uuid: String,
    val type: ActivityType,
    val startedAt: Long,
    val endedAt: Long? = null,
    val zoneId: String,
    val distanceM: Double,
    val movingTimeSec: Long,
    val elapsedTimeSec: Long,
    val elevationGainM: Double? = null,
    val avgPaceSecPerKm: Double? = null,
    val bestKmSec: Double? = null,
    val notes: String? = null,
    val polylineEncoded: String? = null,
    val programDay: BDayRef? = null,
    val sessionUuid: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val splits: List<BSplit> = emptyList(),
    val points: List<BPoint> = emptyList(),
    /** Version 4 (M5): where an imported run came from, so re-importing the same file after a restore adds nothing. */
    val importSource: String? = null,
    val sourceId: String? = null,
    val caloriesManual: Int? = null,
)

@Serializable
data class BSplit(val index: Int, val distanceM: Double, val durationSec: Double, val elevationDeltaM: Double? = null)

/** Short keys: a 1 h run is ~3,600 points, so this keeps backups a few times smaller. */
@Serializable
data class BPoint(
    @SerialName("t") val t: Long,
    @SerialName("la") val lat: Double,
    @SerialName("lo") val lon: Double,
    @SerialName("al") val altitudeM: Double? = null,
    @SerialName("ac") val accuracyM: Double,
    @SerialName("sp") val speedMps: Double? = null,
    @SerialName("b") val bearing: Double? = null,
    @SerialName("sg") val segment: Int,
    @SerialName("ok") val accepted: Boolean,
)

@Serializable
data class BStepDay(val date: String, val steps: Int, val updatedAt: Long)

@Serializable
data class BAiReview(
    /** ISO date of the week's first day; one review per week. */
    val weekStart: String,
    val createdAt: Long,
    val model: String,
    val text: String,
)

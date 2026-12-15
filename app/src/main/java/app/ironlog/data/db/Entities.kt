package app.ironlog.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import app.ironlog.domain.model.AlternativeSource
import app.ironlog.domain.model.BodyFatMethod
import app.ironlog.domain.model.BodyMetricType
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
import app.ironlog.domain.model.TrackingType
import app.ironlog.domain.model.WeightUnit

// Data model: SPEC §5. Canonical units: kg (Double), meters, seconds, epoch millis UTC + zoneId.

@Entity(
    tableName = "exercise",
    indices = [Index(value = ["uuid"], unique = true), Index("name"), Index("sourceId")],
)
data class ExerciseEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val name: String,
    /** `;`-separated, used by search and Jefit matching. */
    val aliases: String? = null,
    val trackingType: TrackingType = TrackingType.WEIGHT_REPS,
    val category: ExerciseCategory = ExerciseCategory.STRENGTH,
    val equipment: Equipment = Equipment.OTHER,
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
    /** Curated common lift from the seed (swap ranking boost). */
    val isCommon: Boolean = false,
    /** Per-exercise weight unit (M2), e.g. a kg-marked machine while lifting in lb; null = the global setting. */
    val weightUnit: WeightUnit? = null,
    val sourceId: String? = null,
    /** Own photo (file name in filesDir/exercise_photos/); overrides the bundled stock photos. Since DB v4. */
    val photoPath: String? = null,
    val deletedAt: Long? = null,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "exercise_muscle",
    primaryKeys = ["exerciseId", "muscle"],
    foreignKeys = [ForeignKey(ExerciseEntity::class, ["id"], ["exerciseId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("muscle")],
)
data class ExerciseMuscleEntity(
    val exerciseId: Long,
    val muscle: Muscle,
    val role: MuscleRole,
)

@Entity(
    tableName = "exercise_alternative",
    primaryKeys = ["exerciseId", "alternativeId", "source"],
    foreignKeys = [
        ForeignKey(ExerciseEntity::class, ["id"], ["exerciseId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(ExerciseEntity::class, ["id"], ["alternativeId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("alternativeId")],
)
data class ExerciseAlternativeEntity(
    val exerciseId: Long,
    val alternativeId: Long,
    val source: AlternativeSource,
    val useCount: Int = 0,
    val lastUsedAt: Long? = null,
)

@Entity(tableName = "routine", indices = [Index(value = ["uuid"], unique = true)])
data class RoutineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val name: String,
    val notes: String? = null,
    val sortOrder: Int = 0,
    val lastPerformedAt: Long? = null,
    val createdAt: Long,
    val updatedAt: Long,
    /** SPEC F12: the rule of this routine's exercises that follow it; null = the default in Settings (v17). */
    val progression: ProgressionRule? = null,
)

@Entity(
    tableName = "routine_exercise",
    foreignKeys = [
        ForeignKey(RoutineEntity::class, ["id"], ["routineId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(ExerciseEntity::class, ["id"], ["exerciseId"], onDelete = ForeignKey.RESTRICT),
    ],
    indices = [Index("routineId"), Index("exerciseId")],
)
data class RoutineExerciseEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val routineId: Long,
    val exerciseId: Long,
    val sortOrder: Int,
    /** Same number = superset. */
    val supersetGroup: Int? = null,
    val restSec: Int? = null,
    val notes: String? = null,
    /** Unused (M1 placeholder); [progression] replaced it in v6. Kept to avoid a table rebuild. */
    val progressionRuleId: Long? = null,
    /** SPEC F12: how the next prefill is suggested, used only when [progressionOwn]. */
    @ColumnInfo(defaultValue = "DOUBLE") val progression: ProgressionRule = ProgressionRule.DOUBLE,
    /** False = follow the routine's rule (v17); true = [progression] is this exercise's own choice. */
    @ColumnInfo(defaultValue = "0") val progressionOwn: Boolean = false,
) {
    /** This exercise's own rule, or null when it follows its routine. */
    val ownProgression: ProgressionRule? get() = progression.takeIf { progressionOwn }
}

@Entity(
    tableName = "routine_set",
    foreignKeys = [ForeignKey(RoutineExerciseEntity::class, ["id"], ["routineExerciseId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("routineExerciseId")],
)
data class RoutineSetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val routineExerciseId: Long,
    val setIndex: Int,
    val setType: SetType = SetType.WORKING,
    val targetRepsMin: Int? = null,
    val targetRepsMax: Int? = null,
    val targetWeightKg: Double? = null,
    val targetRpe: Double? = null,
    val targetDurationSec: Int? = null,
    val targetDistanceM: Double? = null,
)

@Entity(tableName = "program", indices = [Index(value = ["uuid"], unique = true)])
data class ProgramEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val name: String,
    val notes: String? = null,
    /** At most one active program (enforced in ProgramRepository). */
    val isActive: Boolean = false,
    val currentDayIndex: Int = 0,
    val scheduleMode: ScheduleMode = ScheduleMode.ROTATION,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "program_day",
    foreignKeys = [
        ForeignKey(ProgramEntity::class, ["id"], ["programId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(RoutineEntity::class, ["id"], ["routineId"], onDelete = ForeignKey.SET_NULL),
    ],
    indices = [Index("programId"), Index("routineId")],
)
data class ProgramDayEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val programId: Long,
    val dayIndex: Int,
    val label: String,
    val type: ProgramDayType,
    val routineId: Long? = null,
    val cardioPlan: String? = null,
    /** 1 = Monday … 7 = Sunday, WEEKDAYS mode only (M2). */
    val weekday: Int? = null,
)

@Entity(
    tableName = "session",
    foreignKeys = [ForeignKey(RoutineEntity::class, ["id"], ["routineId"], onDelete = ForeignKey.SET_NULL)],
    indices = [Index(value = ["uuid"], unique = true), Index("startedAt"), Index("status"), Index("routineId")],
)
data class SessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    /** null = freestyle. */
    val routineId: Long? = null,
    /** Program day this session was started from (advances the rotation on finish). */
    val programDayId: Long? = null,
    val name: String,
    val startedAt: Long,
    val endedAt: Long? = null,
    val zoneId: String,
    val notes: String? = null,
    val bodyweightKg: Double? = null,
    val status: SessionStatus = SessionStatus.IN_PROGRESS,
    val perceivedEffort: Int? = null,
    /** M3: GYM, or CARDIO for a standalone manual cardio entry (S19). */
    @ColumnInfo(defaultValue = "GYM") val kind: SessionKind = SessionKind.GYM,
    /** Where an imported session came from ("jefit"); null = logged in IronLog. Since DB v5. */
    val importSource: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    /** Active kcal typed by the user (a watch, say); null = the app's estimate, which is never stored. Since DB v14. */
    val caloriesManual: Int? = null,
)

@Entity(
    tableName = "session_exercise",
    foreignKeys = [
        ForeignKey(SessionEntity::class, ["id"], ["sessionId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(ExerciseEntity::class, ["id"], ["exerciseId"], onDelete = ForeignKey.RESTRICT),
    ],
    indices = [Index("sessionId"), Index("exerciseId")],
)
data class SessionExerciseEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val exerciseId: Long,
    val sortOrder: Int,
    val supersetGroup: Int? = null,
    val notes: String? = null,
    val swappedFromExerciseId: Long? = null,
    /** Original card kept its done sets and the rest moved to a swapped-in card (SPEC F5.4). */
    val isSwappedOut: Boolean = false,
    /** Template slot this card fills. */
    val routineExerciseId: Long? = null,
    val skipped: Boolean = false,
    val restSec: Int? = null,
)

@Entity(
    tableName = "set_log",
    foreignKeys = [ForeignKey(SessionExerciseEntity::class, ["id"], ["sessionExerciseId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("sessionExerciseId"), Index(value = ["uuid"], unique = true)],
)
data class SetLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val sessionExerciseId: Long,
    val setIndex: Int,
    val setType: SetType = SetType.WORKING,
    val weightKg: Double? = null,
    val reps: Int? = null,
    val durationSec: Int? = null,
    val distanceM: Double? = null,
    /** 6–10 in 0.5 steps, always optional. */
    val rpe: Double? = null,
    val rir: Int? = null,
    val isCompleted: Boolean = false,
    val completedAt: Long? = null,
    val notes: String? = null,
    val isPr: Boolean = false,
    /** Rep target carried from the routine (shown as a hint, kept across swaps). */
    val targetRepsMin: Int? = null,
    val targetRepsMax: Int? = null,
    // Manual cardio extras (M3, SPEC F6.1); all optional.
    val calories: Int? = null,
    val avgHr: Int? = null,
    val maxHr: Int? = null,
    val inclinePct: Double? = null,
    val level: Double? = null,
    /** Per-side reps for exercises logged left/right (v6); [reps] holds the lower of the two. */
    val repsLeft: Int? = null,
    val repsRight: Int? = null,
    /**
     * Per-side weights (v9, Dec 2026), for dumbbell / cable / kettlebell work logged left and right with different
     * loads. [weightKg] and [reps] then hold the weaker side (see [app.ironlog.domain.calc.Sides]).
     */
    val weightLeftKg: Double? = null,
    val weightRightKg: Double? = null,
    /** Per-side times (v16, Dec 2026) of a timed exercise logged left / right; [durationSec] holds the shorter one. */
    val durationLeftSec: Int? = null,
    val durationRightSec: Int? = null,
    /** Progression chip text written at prefill time ("↑ +5 lb"); cleared when the set is edited (SPEC F12.4). */
    val hint: String? = null,
)

/** Plates keep their nominal unit so a 45 lb plate stays exactly 45 lb (SPEC §5.5). */
@Entity(tableName = "plate_inventory")
data class PlateEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val weight: Double,
    val nominalUnit: WeightUnit,
    val pairs: Int,
    val color: String? = null,
)

@Entity(tableName = "bar")
data class BarEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val weight: Double,
    val nominalUnit: WeightUnit,
    val isDefault: Boolean = false,
)

/**
 * Body measurement (SPEC §5.5, F10). [date] is the local ISO date (yyyy-MM-dd). [value] is canonical:
 * kg for WEIGHT, meters for lengths, percent for BODY_FAT_PCT.
 */
@Entity(
    tableName = "body_metric",
    indices = [Index(value = ["uuid"], unique = true), Index(value = ["type", "date"])],
)
data class BodyMetricEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val date: String,
    val type: BodyMetricType,
    val value: Double,
    val notes: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    /** Body fat only: scale or calipers; null for every other type. */
    val method: BodyFatMethod? = null,
    /** Calipers: the skinfolds behind [value], null when only the result is known (Jefit). See [app.ironlog.domain.calc.Skinfolds]. */
    val details: String? = null,
)

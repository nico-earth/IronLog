package app.ironlog.domain.model

/** How a set of this exercise is logged (SPEC §5.1). */
enum class TrackingType {
    WEIGHT_REPS,
    BODYWEIGHT_REPS,
    WEIGHTED_BODYWEIGHT,
    ASSISTED_BODYWEIGHT,
    DURATION,
    DISTANCE_DURATION,
    REPS_ONLY,
    ;

    val usesWeight: Boolean get() = this == WEIGHT_REPS || this == WEIGHTED_BODYWEIGHT || this == ASSISTED_BODYWEIGHT
    val usesReps: Boolean get() = this != DURATION && this != DISTANCE_DURATION
    val usesDuration: Boolean get() = this == DURATION || this == DISTANCE_DURATION
    val usesDistance: Boolean get() = this == DISTANCE_DURATION

    /** Swap compatibility family: exercises in different families can't replace each other. */
    val family: Int
        get() = when (this) {
            DURATION -> 1
            DISTANCE_DURATION -> 2
            else -> 0
        }
}

enum class ExerciseCategory(val label: String) {
    STRENGTH("Strength"),
    CARDIO("Cardio"),
    MOBILITY("Mobility"),
    PLYO("Plyometrics"),
    OTHER("Other"),
}

enum class Equipment(val label: String) {
    BARBELL("Barbell"),
    DUMBBELL("Dumbbell"),
    MACHINE("Machine"),
    CABLE("Cable"),
    SMITH("Smith machine"),
    KETTLEBELL("Kettlebell"),
    BAND("Band"),
    BODYWEIGHT("Bodyweight"),
    EZ_BAR("EZ bar"),
    TRAP_BAR("Trap bar"),
    PLATE("Plate"),
    MEDICINE_BALL("Medicine ball"),
    CARDIO_MACHINE("Cardio machine"),
    OTHER("Other"),
    ;

    /** "No machines" swap chip keeps free weights, bodyweight and cables (SPEC F5.2). */
    val isMachine: Boolean get() = this == MACHINE || this == SMITH || this == CARDIO_MACHINE
}

enum class MovementPattern(val label: String) {
    HORIZONTAL_PUSH("Horizontal push"),
    VERTICAL_PUSH("Vertical push"),
    HORIZONTAL_PULL("Horizontal pull"),
    VERTICAL_PULL("Vertical pull"),
    SQUAT("Squat"),
    HINGE("Hinge"),
    LUNGE("Lunge"),
    CARRY("Carry"),
    ISOLATION_UPPER("Isolation (upper)"),
    ISOLATION_LOWER("Isolation (lower)"),
    CORE("Core"),
    CARDIO("Cardio"),
}

enum class Mechanic(val label: String) {
    COMPOUND("Compound"),
    ISOLATION("Isolation"),
}

enum class MuscleGroup(val label: String) {
    CHEST("Chest"),
    BACK("Back"),
    SHOULDERS("Shoulders"),
    ARMS("Arms"),
    LEGS("Legs"),
    CORE("Core"),
    OTHER("Other"),
}

enum class Muscle(val label: String, val group: MuscleGroup) {
    CHEST("Chest", MuscleGroup.CHEST),
    FRONT_DELTS("Front delts", MuscleGroup.SHOULDERS),
    SIDE_DELTS("Side delts", MuscleGroup.SHOULDERS),
    REAR_DELTS("Rear delts", MuscleGroup.SHOULDERS),
    TRICEPS("Triceps", MuscleGroup.ARMS),
    BICEPS("Biceps", MuscleGroup.ARMS),
    FOREARMS("Forearms", MuscleGroup.ARMS),
    UPPER_BACK("Upper back", MuscleGroup.BACK),
    LATS("Lats", MuscleGroup.BACK),
    LOWER_BACK("Lower back", MuscleGroup.BACK),
    ABS("Abs", MuscleGroup.CORE),
    OBLIQUES("Obliques", MuscleGroup.CORE),
    GLUTES("Glutes", MuscleGroup.LEGS),
    QUADS("Quads", MuscleGroup.LEGS),
    HAMSTRINGS("Hamstrings", MuscleGroup.LEGS),
    ADDUCTORS("Adductors", MuscleGroup.LEGS),
    ABDUCTORS("Abductors", MuscleGroup.LEGS),
    CALVES("Calves", MuscleGroup.LEGS),
    NECK("Neck", MuscleGroup.OTHER),
    CARDIO("Cardio", MuscleGroup.OTHER),
}

enum class MuscleRole { PRIMARY, SECONDARY }

enum class AlternativeSource { USER, LEARNED }

enum class SetType(val badge: String, val label: String) {
    WARMUP("W", "Warm-up"),
    WORKING("", "Working"),
    DROP("D", "Drop set"),
    FAILURE("F", "Failure"),
    AMRAP("A", "AMRAP"),
    ;

    /** Working sets count toward volume and PRs; warm-ups don't (SPEC §13). */
    val isWorking: Boolean get() = this != WARMUP
}

enum class SessionStatus { IN_PROGRESS, FINISHED, DISCARDED }

/** How a routine exercise's next prefill is suggested (SPEC F12). Rules only change prefills, never block logging. */
enum class ProgressionRule(val label: String) {
    DOUBLE("Double progression"),
    LINEAR("Linear"),
    OFF("Off"),
}

enum class ProgramDayType(val label: String) {
    ROUTINE("Workout"),
    CARDIO("Cardio"),
    RUN("Run"),
    REST("Rest"),
}

enum class ScheduleMode { ROTATION, WEEKDAYS }

enum class WeightUnit(val label: String) { LB("lb"), KG("kg") }

enum class DistanceUnit(val label: String) { KM("km"), MI("mi") }

enum class ThemeMode { DARK, LIGHT, SYSTEM }

enum class E1rmFormula { EPLEY, BRZYCKI }

/** Body metrics (SPEC §5.5). [kind] decides the display unit. */
enum class BodyMetricType(val label: String, val kind: MetricKind) {
    WEIGHT("Body weight", MetricKind.WEIGHT),
    BODY_FAT_PCT("Body fat", MetricKind.PERCENT),
    WAIST("Waist", MetricKind.LENGTH),
    CHEST("Chest", MetricKind.LENGTH),
    ARM("Arm", MetricKind.LENGTH),
    THIGH("Thigh", MetricKind.LENGTH),
    NECK("Neck", MetricKind.LENGTH),
    HIPS("Hips", MetricKind.LENGTH),
    CALVES("Calves", MetricKind.LENGTH),
    SHOULDERS("Shoulders", MetricKind.LENGTH),
    FOREARMS("Forearms", MetricKind.LENGTH),
}

/** How a body fat entry was measured (F10.3). Entries from before Dec 2026 and from Jefit have none. */
enum class BodyFatMethod(val label: String) {
    SCALE("Smart scale"),
    CALIPERS("Calipers"),
    ;

    companion object {
        /** For entries that don't say: older backups and Jefit, where it was always calipers. */
        fun unstated(type: BodyMetricType): BodyFatMethod? = CALIPERS.takeIf { type == BodyMetricType.BODY_FAT_PCT }
    }
}

enum class MetricKind { WEIGHT, PERCENT, LENGTH }

/** A finished session is a gym workout or a standalone manual cardio entry (SPEC F6.3, S19). */
enum class SessionKind { GYM, CARDIO }

/** GPS activity type (SPEC §5.4, F7.1). Max plausible speed feeds the point filter (F7.6). */
enum class ActivityType(val label: String, val maxSpeedMps: Double) {
    RUN("Run", 12.0),
    WALK("Walk", 12.0),
    HIKE("Hike", 12.0),
    RIDE("Ride", 25.0),
}

enum class ActivityStatus { RECORDING, PAUSED, FINISHED, DISCARDED }

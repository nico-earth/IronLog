package app.ironlog.domain.model

/** Pure-Kotlin view of an exercise used by the calculators (picker ranking, search, swap scoring). */
data class ExerciseInfo(
    val id: Long,
    val name: String,
    val aliases: List<String> = emptyList(),
    val category: ExerciseCategory = ExerciseCategory.STRENGTH,
    val equipment: Equipment = Equipment.OTHER,
    val trackingType: TrackingType = TrackingType.WEIGHT_REPS,
    val movementPattern: MovementPattern? = null,
    val mechanic: Mechanic? = null,
    val primaryMuscles: Set<Muscle> = emptySet(),
    val secondaryMuscles: Set<Muscle> = emptySet(),
    val isFavorite: Boolean = false,
    val isHidden: Boolean = false,
    val isDeleted: Boolean = false,
    /** Curated "common lift" from the seed list: small boost in swap ranking so mainstream lifts beat obscure variants. */
    val isCommon: Boolean = false,
    val weightIncrementKg: Double? = null,
    val defaultRestSec: Int? = null,
    /** Per-exercise weight unit override (M2); null = the global setting. */
    val weightUnit: WeightUnit? = null,
    /** free-exercise-db id: the bundled photos live in assets/exercise_img/<sourceId>/. */
    val sourceId: String? = null,
    /** The user's own photo file name (filesDir/exercise_photos/), or null. */
    val photoPath: String? = null,
    /** Reps are logged left and right separately (M5 per-side logging). */
    val isUnilateral: Boolean = false,
    /** Permanent note on the exercise (seat height, grip…), shown on its card in every workout. */
    val notes: String? = null,
) {
    /** The unit this exercise's weights are entered and shown in. */
    fun unit(global: WeightUnit): WeightUnit = weightUnit ?: global
}

/** Derived usage stats (SPEC §5.6 `exercise_usage`). */
data class ExerciseUsage(
    val exerciseId: Long,
    val lastUsedAt: Long?,
    val sessionCount90d: Int,
    val setCount90d: Int,
)

/** One logged set from a past session, used for "previous" column, prefill and last-performance subtitles. */
data class PastSet(
    val setIndex: Int,
    val setType: SetType,
    val weightKg: Double?,
    val reps: Int?,
    val durationSec: Int? = null,
    val distanceM: Double? = null,
    val rpe: Double? = null,
    val repsLeft: Int? = null,
    val repsRight: Int? = null,
    val weightLeftKg: Double? = null,
    val weightRightKg: Double? = null,
    val durationLeftSec: Int? = null,
    val durationRightSec: Int? = null,
) {
    /**
     * The set as its exercise is logged now. Jefit and Adidas sets of a timed exercise can have both a time and reps
     * ("2 × 60 s" side plank); there the time is what counts, and the reps would hide it.
     */
    fun shownAs(tracking: TrackingType?): PastSet =
        if (tracking == TrackingType.DURATION && durationSec != null) {
            copy(weightKg = null, reps = null, repsLeft = null, repsRight = null, weightLeftKg = null, weightRightKg = null)
        } else {
            this
        }
}

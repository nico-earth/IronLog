package app.ironlog.domain.calc

import app.ironlog.domain.model.Muscle
import app.ironlog.domain.model.SetType

/** A completed or pending set in the current session, for header/summary stats. */
data class StatSet(
    val exerciseId: Long,
    val setType: SetType,
    val weightKg: Double?,
    val reps: Int?,
    val completed: Boolean,
)

/** Header + finish-summary maths (SPEC F4.5, F4.8). Volume = Σ weight × reps of completed working sets. */
object WorkoutStats {

    fun volumeKg(sets: List<StatSet>): Double =
        sets.filter { it.completed && it.setType.isWorking && it.weightKg != null && it.reps != null }
            .sumOf { it.weightKg!! * it.reps!! }

    fun completedSets(sets: List<StatSet>): Int = sets.count { it.completed }

    fun musclesTrained(sets: List<StatSet>, primaryMuscles: Map<Long, Set<Muscle>>): Set<Muscle> =
        sets.filter { it.completed }.flatMap { primaryMuscles[it.exerciseId].orEmpty() }.toSet()
}

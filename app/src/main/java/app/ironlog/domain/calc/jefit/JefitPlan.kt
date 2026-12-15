package app.ironlog.domain.calc.jefit

import app.ironlog.domain.calc.ExerciseSearch
import java.time.LocalDate

/** One exercise of a Jefit plan day, as Jefit's "workout plan" CSV lists it (built against a real file). */
data class JefitPlanExercise(
    val order: Int,
    val name: String,
    val muscleGroup: String,
    /** Jefit's rest timer between sets ("Timer Seconds"); for cardio rows it is the planned duration instead. */
    val timerSec: Int?,
    /** Blank for cardio rows. */
    val sets: Int?,
) {
    val isCardio: Boolean get() = muscleGroup.equals("Cardio", ignoreCase = true)
}

data class JefitPlanDay(val number: Int, val name: String, val exercises: List<JefitPlanExercise>)

/**
 * Jefit's workout plan export: one table, columns `Day Number, Day Name, Exercise Order, Muscle Group, Exercise Name,
 * Timer, Timer Seconds, Sets, Reps, Total Reps`. Reps are past logs rather than targets (by design:
 * import the set count only), so they are not read.
 */
object JefitPlanCsv {
    private val REQUIRED = listOf("Day Number", "Day Name", "Exercise Order", "Exercise Name", "Sets")

    /** null when [text] isn't a Jefit plan export. */
    fun parse(text: String): List<JefitPlanDay>? {
        val records = JefitCsv.records(text.removePrefix("\uFEFF")).filter { r -> r.any { it.isNotBlank() } }
        val header = records.firstOrNull()?.map { it.trim() } ?: return null
        if (!header.containsAll(REQUIRED)) return null
        val rows = records.drop(1).map { r -> header.indices.associate { header[it] to r.getOrElse(it) { "" }.trim() } }
        return rows
            .mapNotNull { r ->
                val day = r["Day Number"]?.toIntOrNull() ?: return@mapNotNull null
                val name = r["Exercise Name"].orEmpty().ifBlank { return@mapNotNull null }
                Triple(
                    day,
                    r["Day Name"].orEmpty().ifBlank { "Day $day" },
                    JefitPlanExercise(
                        order = r["Exercise Order"]?.toIntOrNull() ?: Int.MAX_VALUE,
                        name = name,
                        muscleGroup = r["Muscle Group"].orEmpty(),
                        timerSec = r["Timer Seconds"]?.toIntOrNull(),
                        sets = r["Sets"]?.toIntOrNull()?.takeIf { it > 0 },
                    ),
                )
            }
            .groupBy { it.first }
            .toSortedMap()
            .map { (number, list) ->
                JefitPlanDay(
                    number = number,
                    name = list.first().second,
                    // Jefit days can list the same exercise twice (e.g. Running): keep the first
                    exercises = list.map { it.third }.sortedBy { it.order }.distinctBy { ExerciseSearch.normalize(it.name) },
                )
            }
            .takeIf { it.isNotEmpty() }
    }
}

/** Which plan exercises start ticked on the import screen. */
object JefitPlanSelection {
    const val RECENT_MONTHS = 6L

    /**
     * An exercise is pre-ticked when it was logged in a workout carrying the same name as the Jefit day (Jefit names
     * sessions after the routine day) on or after [since]. A day with nothing recent starts with nothing ticked,
     * so it isn't imported unless the user ticks something.
     */
    fun preselect(
        dayName: String,
        exerciseId: Long?,
        lastDone: Map<Pair<String, Long>, LocalDate>,
        since: LocalDate,
    ): Boolean {
        val id = exerciseId ?: return false
        val last = lastDone[dayName.trim().lowercase() to id] ?: return false
        return !last.isBefore(since)
    }
}

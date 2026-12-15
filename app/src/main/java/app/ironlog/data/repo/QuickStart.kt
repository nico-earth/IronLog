package app.ironlog.data.repo

import app.ironlog.domain.model.ProgramDayType
import app.ironlog.domain.model.ScheduleMode
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/** Where one tap on "Start next" (home widget) leads. */
sealed interface QuickTarget {
    data class Workout(val sessionId: Long) : QuickTarget

    data object LiveRun : QuickTarget

    data class PreRun(val programDayId: Long) : QuickTarget

    data class Cardio(val programDayId: Long) : QuickTarget

    data object Home : QuickTarget
}

/** What the home widget shows. [button] is null when there is nothing to start (rest day, no program). */
data class QuickInfo(val title: String, val subtitle: String, val button: String?)

/**
 * "Start next workout" for the home widget (M5): the same rules as Home's Next-up card. A workout or run in
 * progress always wins (Resume); otherwise the active program's next day: a routine is started at once, run and
 * cardio days open their screen.
 */
@Singleton
class QuickStart @Inject constructor(
    private val workouts: WorkoutRepository,
    private val programs: ProgramRepository,
    private val runs: RunRepository,
) {
    suspend fun info(): QuickInfo {
        workouts.getInProgress()?.let { return QuickInfo("Workout in progress", it.name, "Resume") }
        runs.unfinishedFlow.first()?.let { return QuickInfo("Run in progress", it.type.label, "Resume") }
        val next = programs.nextDay.first() ?: return QuickInfo("IronLog", "No active program", null)
        val day = next.day
        if (next.mode == ScheduleMode.WEEKDAYS && !next.isToday) {
            val whenText = if (next.daysUntil == 1) "tomorrow" else "in ${next.daysUntil} days"
            return QuickInfo("Rest today", "Next: ${day.label} $whenText", null)
        }
        val title = if (next.mode == ScheduleMode.WEEKDAYS) "Today: ${day.label}" else "Next: ${day.label}"
        val subtitle = "${next.programName} · day ${next.index + 1}/${next.count}"
        val button = when (day.type) {
            ProgramDayType.ROUTINE -> if (day.routineId != null) "Start" else null
            ProgramDayType.RUN -> "Start run"
            ProgramDayType.CARDIO -> "Log cardio"
            ProgramDayType.REST -> null
        }
        return QuickInfo(title, subtitle, button)
    }

    /** Starts the next routine if that's what the widget offered, and says where to go. */
    suspend fun go(): QuickTarget {
        workouts.getInProgress()?.let { return QuickTarget.Workout(it.id) }
        if (runs.unfinishedFlow.first() != null) return QuickTarget.LiveRun
        val next = programs.nextDay.first() ?: return QuickTarget.Home
        if (next.mode == ScheduleMode.WEEKDAYS && !next.isToday) return QuickTarget.Home
        val day = next.day
        return when (day.type) {
            ProgramDayType.ROUTINE -> day.routineId?.let { QuickTarget.Workout(workouts.start(it, day.id)) } ?: QuickTarget.Home
            ProgramDayType.RUN -> QuickTarget.PreRun(day.id)
            ProgramDayType.CARDIO -> QuickTarget.Cardio(day.id)
            ProgramDayType.REST -> QuickTarget.Home
        }
    }
}

package app.ironlog.domain.calc

/** Rotation pointer logic for custom programs (SPEC F3.4). Days are identified by their id. */
object ProgramScheduler {

    /** Next index after completing or skipping the current day (wraps around). */
    fun advance(currentIndex: Int, dayCount: Int): Int = if (dayCount <= 0) 0 else (currentIndex.coerceIn(0, dayCount - 1) + 1) % dayCount

    /**
     * After the program is edited (days added, removed, reordered) keep the pointer on the same day.
     * If that day was deleted, stay at the same position (clamped).
     */
    fun indexAfterEdit(currentDayId: Long?, oldIndex: Int, newDayIds: List<Long>): Int {
        if (newDayIds.isEmpty()) return 0
        val found = currentDayId?.let { newDayIds.indexOf(it) } ?: -1
        return if (found >= 0) found else oldIndex.coerceIn(0, newDayIds.lastIndex)
    }

    /** "day 4 of 7" label uses 1-based numbering. */
    fun dayLabel(index: Int, count: Int): String = "day ${index + 1}/$count"
}

/** Weekday mode (SPEC F3.4b): day N is pinned to a weekday instead of rotating. */
object WeekdaySchedule {
    /** A day pinned to a weekday (1 = Monday … 7 = Sunday). */
    data class Pinned(val index: Int, val weekday: Int)

    /** Index of the day pinned to [today], or null (rest day). First match wins if two share a weekday. */
    fun todayIndex(days: List<Pinned>, today: java.time.DayOfWeek): Int? = days.firstOrNull { it.weekday == today.value }?.index

    /** Next pinned day strictly after [today] (wrapping a week), with the number of days until it. */
    fun nextAfter(days: List<Pinned>, today: java.time.DayOfWeek): Pair<Int, Int>? {
        if (days.isEmpty()) return null
        return (1..7).firstNotNullOfOrNull { ahead ->
            val wd = (today.value - 1 + ahead) % 7 + 1
            days.firstOrNull { it.weekday == wd }?.let { it.index to ahead }
        }
    }

    /** Default weekdays when switching a rotation to weekday mode: Mon, Tue, … in order (wrapping). */
    fun defaultWeekdays(count: Int): List<Int> = List(count) { it % 7 + 1 }
}

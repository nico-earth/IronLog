package app.ironlog.domain.calc

import java.time.LocalDate
import kotlin.math.roundToInt

/** Averages over the daily step counts. */
object StepStats {
    /**
     * Average of the last [n] full days before [today]. Days without a count are left out rather than read as 0, and so is
     * the very first day, when counting usually started half-way. Null = no full day yet.
     */
    fun average(days: Map<LocalDate, Int>, today: LocalDate, n: Int): Int? {
        val first = days.keys.minOrNull() ?: return null
        return days.filterKeys { it > first && it < today && it >= today.minusDays(n.toLong()) }.values
            .takeIf { it.isNotEmpty() }?.average()?.roundToInt()
    }

    /** Today can be recounted freely; a past day never loses steps (Health Connect may have cleared part of it). */
    fun merged(date: LocalDate, today: LocalDate, stored: Int?, read: Int): Int =
        if (date < today && stored != null) maxOf(stored, read) else read
}

package app.ironlog.domain.calc

/** What to do with a workout that may have run past the max duration setting. */
sealed interface AutoFinish {
    data object None : AutoFinish

    /** Save it as finished, ending at [endedAt] (the last logged set). */
    data class Finish(val endedAt: Long) : AutoFinish

    /** Nothing was logged: throw it away rather than keep an empty workout. */
    data object Discard : AutoFinish
}

/**
 * Max workout duration (default 2 h): a workout still open past the limit was most likely forgotten.
 * It is finished with its end at the last logged set, so it doesn't show as a 2-hour session; with nothing logged it
 * is discarded. 0 minutes = off.
 */
object WorkoutLimit {
    const val MS_PER_MIN = 60_000L

    fun dueAt(startedAt: Long, maxMin: Int): Long? = if (maxMin <= 0) null else startedAt + maxMin * MS_PER_MIN

    fun decide(startedAt: Long, lastLoggedAt: Long?, now: Long, maxMin: Int): AutoFinish {
        val due = dueAt(startedAt, maxMin) ?: return AutoFinish.None
        return when {
            now < due -> AutoFinish.None
            lastLoggedAt == null -> AutoFinish.Discard
            else -> AutoFinish.Finish(lastLoggedAt.coerceIn(startedAt, now))
        }
    }
}

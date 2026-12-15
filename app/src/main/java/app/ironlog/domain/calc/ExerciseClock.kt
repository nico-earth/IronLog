package app.ironlog.domain.calc

import kotlin.math.ceil

enum class ClockMode { COUNTDOWN, STOPWATCH }

enum class ClockPhase { IDLE, GET_READY, RUNNING, PAUSED, DONE }

/**
 * Timer for timed exercises: a countdown to [targetSec] after a [LEAD_IN_MS] get-ready, or a
 * stopwatch. Kept as timestamps, not ticks, so it is right whenever it's read (rotation, screen off). [elapsedMs] is
 * the time run before the current start; [runningSince] is when it was (re)started, null while stopped.
 */
data class ExerciseClock(
    val mode: ClockMode,
    val targetSec: Int = 0,
    val runningSince: Long? = null,
    val elapsedMs: Long = 0,
) {
    fun totalMs(now: Long): Long = elapsedMs + (runningSince?.let { now - it } ?: 0)

    private fun leadIn() = if (mode == ClockMode.COUNTDOWN) LEAD_IN_MS else 0L

    /** Exercise time so far, after the get-ready. */
    fun activeMs(now: Long): Long = (totalMs(now) - leadIn()).coerceAtLeast(0)

    fun phase(now: Long): ClockPhase {
        val total = totalMs(now)
        return when {
            mode == ClockMode.COUNTDOWN && targetSec > 0 && total - leadIn() >= targetSec * MS -> ClockPhase.DONE
            runningSince == null && total == 0L -> ClockPhase.IDLE
            runningSince == null -> ClockPhase.PAUSED
            total < leadIn() -> ClockPhase.GET_READY
            else -> ClockPhase.RUNNING
        }
    }

    /** Big number on screen, in seconds: get-ready 3·2·1, countdown remaining (rounded up), stopwatch elapsed. */
    fun displaySec(now: Long): Int {
        val total = totalMs(now)
        return when {
            mode == ClockMode.STOPWATCH -> (total / MS).toInt()
            total < leadIn() && runningSince != null -> ceil((leadIn() - total) / MS.toDouble()).toInt()
            else -> ceil((targetSec * MS - activeMs(now)) / MS.toDouble()).toInt().coerceAtLeast(0).let {
                // Before any start the countdown shows its full target.
                if (total == 0L) targetSec else it
            }
        }
    }

    /** The time to write into the set: the target when a countdown finished, else the whole seconds done. */
    fun resultSec(now: Long): Int {
        val active = (activeMs(now) / MS).toInt()
        return if (mode == ClockMode.COUNTDOWN && targetSec > 0) active.coerceAtMost(targetSec) else active
    }

    fun start(now: Long) = if (runningSince != null || phase(now) == ClockPhase.DONE) this else copy(runningSince = now)

    fun pause(now: Long) = if (runningSince == null) this else copy(runningSince = null, elapsedMs = totalMs(now))

    fun reset() = copy(runningSince = null, elapsedMs = 0)

    /** Countdown target, only while it hasn't started. */
    fun withTarget(sec: Int) = if (elapsedMs == 0L && runningSince == null) copy(targetSec = sec.coerceIn(0, MAX_TARGET_SEC)) else this

    companion object {
        const val LEAD_IN_MS = 3_000L
        const val MS = 1_000L
        const val MAX_TARGET_SEC = 59 * 60 + 59
        const val DEFAULT_TARGET_SEC = 60
    }
}

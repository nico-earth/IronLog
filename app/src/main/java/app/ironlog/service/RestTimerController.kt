package app.ironlog.service

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A running rest countdown. Times use the monotonic elapsedRealtime clock. */
data class RestTimerState(
    val endsAtElapsed: Long,
    val totalSec: Int,
    val label: String,
) {
    fun remainingMs(nowElapsed: Long = SystemClock.elapsedRealtime()): Long = (endsAtElapsed - nowElapsed).coerceAtLeast(0)
}

/**
 * Single source of truth for the rest timer (SPEC F4.4). The UI shows [state] as a bottom bar; the
 * foreground [RestTimerService] mirrors it in an ongoing notification and fires the alert at 0, so it works
 * with the screen off or the app in the background.
 */
@Singleton
class RestTimerController @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val _state = MutableStateFlow<RestTimerState?>(null)
    val state: StateFlow<RestTimerState?> = _state.asStateFlow()

    /** Length of the last rest started, for the Quick Settings tile (in memory only). */
    var lastSeconds: Int? = null
        private set

    fun start(seconds: Int, label: String) {
        if (seconds <= 0) return
        lastSeconds = seconds
        _state.value = RestTimerState(SystemClock.elapsedRealtime() + seconds * 1000L, seconds, label)
        startService()
    }

    /** ±15 s in the app, +30 s from the notification. Going to 0 or below ends the rest. */
    fun add(seconds: Int) {
        val s = _state.value ?: return
        val end = s.endsAtElapsed + seconds * 1000L
        if (end <= SystemClock.elapsedRealtime()) {
            skip()
        } else {
            _state.value = s.copy(endsAtElapsed = end, totalSec = (s.totalSec + seconds).coerceAtLeast(1))
        }
    }

    fun skip() {
        _state.value = null
    }

    /** Called by the service when the countdown reached 0 (alert already fired). */
    internal fun completed(endsAtElapsed: Long) {
        if (_state.value?.endsAtElapsed == endsAtElapsed) _state.value = null
    }

    private fun startService() {
        ContextCompat.startForegroundService(context, Intent(context, RestTimerService::class.java).setAction(RestTimerService.ACTION_SYNC))
    }
}

package app.ironlog.service

import android.annotation.SuppressLint
import android.app.ForegroundServiceStartNotAllowedException
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dagger.hilt.android.AndroidEntryPoint
import app.ironlog.MainActivity
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.Units
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Quick Settings tile for the rest timer (M5). Idle: tap starts a rest of the last length used (else the default
 * compound rest). Running: the subtitle counts down while the panel is open, tap skips. The countdown itself
 * stays in [RestTimerController] / [RestTimerService], so the tile adds no timer of its own.
 */
@AndroidEntryPoint
class RestTimerTile : TileService() {
    @Inject lateinit var controller: RestTimerController

    @Inject lateinit var settings: SettingsRepository

    private var scope: CoroutineScope? = null
    private var ticker: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope = it }
        ticker = s.launch {
            controller.state.collectLatest { st ->
                while (true) {
                    render(st)
                    if (st == null) break
                    delay(TICK_MS)
                }
            }
        }
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
        ticker = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (controller.state.value != null) {
            controller.skip()
            return
        }
        val seconds = controller.lastSeconds ?: runBlocking { settings.current().defaultRestCompoundSec }
        try {
            controller.start(seconds, "Rest")
        } catch (e: IllegalStateException) {
            // Android may refuse a foreground service from here (it shouldn't after a tile tap); open the app instead.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e !is ForegroundServiceStartNotAllowedException) throw e
            controller.skip()
            openApp()
        }
    }

    // The Intent overload is the only one before Android 14; the PendingIntent one is used from 14 on.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun render(st: RestTimerState?) {
        val tile = qsTile ?: return
        tile.label = "Rest timer"
        if (st == null) {
            tile.state = Tile.STATE_INACTIVE
            val next = controller.lastSeconds
            tile.subtitle = next?.let { "Tap: ${Units.formatDuration(it.toLong())}" } ?: "Tap to start"
        } else {
            tile.state = Tile.STATE_ACTIVE
            tile.subtitle = "${Units.formatDuration((st.remainingMs() + MS_ROUND) / MS)} · tap to skip"
        }
        tile.updateTile()
    }

    private companion object {
        const val TICK_MS = 1000L
        const val MS = 1000L
        const val MS_ROUND = 999L
    }
}

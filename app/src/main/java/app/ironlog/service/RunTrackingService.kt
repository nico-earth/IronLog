package app.ironlog.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import app.ironlog.MainActivity
import app.ironlog.R
import app.ironlog.data.repo.RunRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.Fix
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.DistanceUnit
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * GPS run recording (SPEC F7.2): foreground service of type `location`, started from the visible app so it
 * keeps while-in-use location access with the screen off or the app swiped away (no background location
 * permission). Ongoing notification with time, distance and pace, Pause/Resume and Stop (Stop opens the app
 * to confirm). Runs the GPS stall watchdog (F7.4a) and the per-km audio cues (F7.12).
 */
@AndroidEntryPoint
class RunTrackingService : LifecycleService() {

    @Inject lateinit var controller: RunController

    @Inject lateinit var sources: LocationSources

    @Inject lateinit var repo: RunRepository

    @Inject lateinit var settings: SettingsRepository

    private var primaryJob: Job? = null
    private var fallbackJob: Job? = null
    private var primaryName = ""
    private var subscribedAt = 0L
    private var lastFixElapsed = 0L
    private var lastAccuracy: Double? = null
    private var stallStage = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private var cues: AudioCues? = null
    private var started = false

    override fun onCreate() {
        super.onCreate()
        startForegroundCompat(buildNotification(controller.state.value))
        lifecycleScope.launch {
            // Subscribe while recording or auto-paused (auto-resume needs fixes); not while paused by hand.
            controller.state.map { it?.let { s -> s.status != RunStatus.PAUSED } }.distinctUntilChanged().collect { wantFixes ->
                when (wantFixes) {
                    null -> stopTracking()
                    true -> subscribe()
                    false -> unsubscribe()
                }
            }
        }
        lifecycleScope.launch { settings.settings.collect { cachedUnit = it.unitDistance } }
        lifecycleScope.launch { controller.cues.collect { cue -> if (settings.current().gpsAudioCues) speak(cue) } }
        lifecycleScope.launch { tick() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        startForegroundCompat(buildNotification(controller.state.value))
        if (!started) {
            started = true
            acquireWakeLock()
        }
        when (intent?.action) {
            ACTION_TOGGLE_PAUSE -> lifecycleScope.launch { controller.togglePause() }
        }
        if (controller.state.value == null) stopTracking()
        // A restart after the process died can't re-acquire while-in-use location from the background, so
        // the app offers Resume / Finish on next launch instead (F7.9).
        return START_NOT_STICKY
    }

    private fun startForegroundCompat(n: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        try {
            ServiceCompat.startForeground(this, Notifications.ID_RUN, n, type)
        } catch (e: SecurityException) {
            // No location permission (revoked mid-run): don't crash, log and stop; the run stays unfinished.
            lifecycleScope.launch { repo.log("Service could not start", e.message, controller.state.value?.activityId) }
            stopSelf()
        }
    }

    private suspend fun subscribe() {
        if (!sources.hasPermission()) {
            repo.log("No location permission", null, controller.state.value?.activityId)
            return
        }
        if (primaryJob?.isActive == true) return
        startPrimary("subscribed")
    }

    private suspend fun startPrimary(reason: String) {
        primaryJob?.cancel()
        val source = sources.primary()
        primaryName = source.name
        subscribedAt = SystemClock.elapsedRealtime()
        primaryJob = lifecycleScope.launch { source.fixes().collect { onFix(it) } }
        repo.log("GPS $reason", source.name, controller.state.value?.activityId)
    }

    private suspend fun onFix(fix: Fix) {
        val now = SystemClock.elapsedRealtime()
        if (stallStage > 0) {
            val gap = (now - lastFixElapsed.coerceAtLeast(subscribedAt)) / 1000
            repo.log("Fixes resumed", "after $gap s", controller.state.value?.activityId)
            stallStage = 0
            fallbackJob?.cancel()
            fallbackJob = null
        }
        lastFixElapsed = now
        lastAccuracy = fix.accuracyM
        controller.onFix(fix)
    }

    private fun unsubscribe() {
        primaryJob?.cancel()
        fallbackJob?.cancel()
        primaryJob = null
        fallbackJob = null
        stallStage = 0
    }

    /** Every 5 s: watchdog (F7.4a), periodic flush (F7.9), notification refresh. */
    private suspend fun tick() {
        while (lifecycleScope.isActive) {
            delay(TICK_MS)
            val s = controller.state.value ?: continue
            controller.flush()
            if (primaryJob?.isActive == true) watchdog(s.activityId)
            showNotification(controller.state.value)
        }
    }

    private suspend fun watchdog(activityId: Long) {
        val since = maxOf(lastFixElapsed, subscribedAt)
        val quiet = SystemClock.elapsedRealtime() - since
        // Weak signal indoors (last accuracy > 30 m) isn't a stall: nothing to fix by re-subscribing.
        if ((lastAccuracy ?: 0.0) > INDOOR_ACCURACY_M) return
        if (quiet >= STALL_RESUBSCRIBE_MS && stallStage == 0) {
            stallStage = 1
            repo.log("No fix for ${quiet / 1000} s", "re-subscribing $primaryName", activityId)
            val keepSince = lastFixElapsed
            startPrimary("re-subscribed")
            lastFixElapsed = keepSince
            subscribedAt = since
        } else if (quiet >= STALL_FALLBACK_MS && stallStage == 1) {
            stallStage = 2
            val fb = sources.fallback()
            repo.log("No fix for ${quiet / 1000} s", "adding ${fb.name} in parallel", activityId)
            fallbackJob = lifecycleScope.launch { fb.fixes().collect { onFix(it) } }
        }
    }

    @SuppressLint("MissingPermission")
    private fun showNotification(s: LiveRun?) {
        if (canNotify()) NotificationManagerCompat.from(this).notify(Notifications.ID_RUN, buildNotification(s))
    }

    private fun buildNotification(s: LiveRun?): Notification {
        val now = System.currentTimeMillis()
        val unit = cachedUnit
        val b = NotificationCompat.Builder(this, Notifications.CHANNEL_RUN)
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openApp(false))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (s == null) return b.setContentTitle(getString(R.string.notif_run_title)).build()
        val paused = s.status != RunStatus.RECORDING
        b.setContentTitle(
            "${s.type.label} · ${Units.formatDistance(s.distanceM, unit, withUnit = true)}" +
                if (paused) " · ${getString(R.string.notif_run_paused)}" else "",
        )
        b.setContentText("${Units.formatPace(s.currentPaceSecPerKm, unit)} · avg ${Units.formatPace(s.avgPaceSecPerKm(now), unit)}")
        if (!paused) {
            b.setUsesChronometer(true).setShowWhen(true).setWhen(now - s.movingSec(now) * 1000)
        } else {
            b.setSubText(Units.formatDuration(s.movingSec(now)))
        }
        b.addAction(
            0,
            getString(if (paused) R.string.notif_action_resume else R.string.notif_action_pause),
            PendingIntent.getService(
                this,
                1,
                Intent(this, RunTrackingService::class.java).setAction(ACTION_TOGGLE_PAUSE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
        b.addAction(0, getString(R.string.notif_action_stop), openApp(true))
        return b.build()
    }

    /** Distance unit for the (synchronous) notification builder, kept current from settings. */
    private var cachedUnit = DistanceUnit.KM

    private fun openApp(stop: Boolean): PendingIntent = PendingIntent.getActivity(
        this,
        if (stop) 11 else 10,
        Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_OPEN_RUN, true)
            .putExtra(MainActivity.EXTRA_STOP_RUN, stop),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun speak(cue: SplitCue) {
        val c = cues ?: AudioCues(this).also { cues = it }
        c.speak(cue)
    }

    private fun stopTracking() {
        unsubscribe()
        releaseWakeLock()
        cues?.shutdown()
        cues = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /**
     * Keeps the CPU awake while recording so the flush timer and watchdog run with the screen off (Doze would
     * otherwise delay them). Bounded so a forgotten run can't drain the battery forever.
     */
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "IronLog:RunTracking")
            .apply { acquire(WAKELOCK_MAX_MS) }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    override fun onDestroy() {
        releaseWakeLock()
        cues?.shutdown()
        super.onDestroy()
    }

    private fun canNotify(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val ACTION_TOGGLE_PAUSE = "app.ironlog.run.TOGGLE_PAUSE"
        private const val TICK_MS = 5_000L
        const val STALL_RESUBSCRIBE_MS = 20_000L
        const val STALL_FALLBACK_MS = 60_000L
        private const val INDOOR_ACCURACY_M = 30.0
        private const val WAKELOCK_MAX_MS = 6L * 3600 * 1000
    }
}

package app.ironlog.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.RingtoneManager
import android.os.Build
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import app.ironlog.MainActivity
import app.ironlog.R
import app.ironlog.data.repo.SettingsRepository
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Foreground service for the rest timer (SPEC F4.4). Ongoing notification with a countdown chronometer and
 * +30 s / Skip actions; vibration (+ optional sound) at 0.
 *
 * Waking up at 0 with the screen off: an exact alarm when the user allowed "Alarms & reminders", otherwise a
 * partial wake lock bounded to the remaining rest time (a few minutes at most).
 */
@AndroidEntryPoint
class RestTimerService : LifecycleService() {

    @Inject lateinit var controller: RestTimerController

    @Inject lateinit var settingsRepository: SettingsRepository

    private var countdownJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var scheduledEnd: Long = -1
    private var firedFor: Long = -1

    override fun onCreate() {
        super.onCreate()
        lifecycleScope.launch {
            controller.state.collect { state ->
                if (state == null) {
                    stopTimer()
                } else {
                    showOngoing(state)
                    scheduleEnd(state)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val state = controller.state.value
        // Must call startForeground promptly after startForegroundService(), even if we stop right away.
        startForegroundCompat(buildOngoing(state))
        when (intent?.action) {
            ACTION_ADD_30 -> controller.add(30)
            ACTION_SKIP -> controller.skip()
            ACTION_FINISH -> state?.let { if (it.remainingMs() <= END_TOLERANCE_MS) finishRest(it) }
        }
        if (controller.state.value == null) stopTimer()
        return START_NOT_STICKY
    }

    private fun startForegroundCompat(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, Notifications.ID_REST, notification, type)
    }

    @SuppressLint("MissingPermission")
    private fun showOngoing(state: RestTimerState) {
        if (canNotify()) NotificationManagerCompat.from(this).notify(Notifications.ID_REST, buildOngoing(state))
    }

    private fun buildOngoing(state: RestTimerState?): Notification {
        val endWall = System.currentTimeMillis() + (state?.remainingMs() ?: 0)
        return NotificationCompat.Builder(this, Notifications.CHANNEL_REST)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notif_rest_title))
            .setContentText(state?.label.orEmpty())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setShowWhen(true)
            .setWhen(endWall)
            .setContentIntent(openAppIntent())
            .addAction(0, getString(R.string.notif_action_add30), serviceIntent(ACTION_ADD_30, 1))
            .addAction(0, getString(R.string.notif_action_skip), serviceIntent(ACTION_SKIP, 2))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun scheduleEnd(state: RestTimerState) {
        if (scheduledEnd == state.endsAtElapsed) return
        scheduledEnd = state.endsAtElapsed
        countdownJob?.cancel()
        val alarmManager = getSystemService(AlarmManager::class.java)
        val alarmIntent = serviceIntent(ACTION_FINISH, 3)
        alarmManager.cancel(alarmIntent)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()) {
            releaseWakeLock()
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, state.endsAtElapsed, alarmIntent)
        } else {
            acquireWakeLock(state.remainingMs() + WAKELOCK_MARGIN_MS)
        }
        countdownJob = lifecycleScope.launch {
            delay(state.remainingMs())
            controller.state.value?.takeIf { it.endsAtElapsed == state.endsAtElapsed }?.let { finishRest(it) }
        }
    }

    private fun finishRest(state: RestTimerState) {
        // The exact alarm and the in-process delay can both fire: alert once per countdown.
        if (firedFor == state.endsAtElapsed) return
        firedFor = state.endsAtElapsed
        lifecycleScope.launch {
            val settings = settingsRepository.current()
            if (settings.restTimerVibrate) vibrate()
            if (settings.restTimerSound) playSound()
            postDoneNotification()
            controller.completed(state.endsAtElapsed)
        }
    }

    private fun vibrate() {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            getSystemService(Vibrator::class.java)
        } ?: return
        vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 400, 200, 400, 200, 600), -1))
    }

    private fun playSound() {
        runCatching {
            RingtoneManager.getRingtone(this, Notifications.defaultSoundUri())?.apply {
                audioAttributes = Notifications.alarmAudio
                play()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun postDoneNotification() {
        if (!canNotify()) return
        val n = NotificationCompat.Builder(this, Notifications.CHANNEL_REST_DONE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notif_rest_done_title))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setTimeoutAfter(DONE_TIMEOUT_MS)
            .setContentIntent(openAppIntent())
            .build()
        NotificationManagerCompat.from(this).notify(Notifications.ID_REST_DONE, n)
    }

    private fun stopTimer() {
        countdownJob?.cancel()
        scheduledEnd = -1
        getSystemService(AlarmManager::class.java).cancel(serviceIntent(ACTION_FINISH, 3))
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireWakeLock(timeoutMs: Long) {
        releaseWakeLock()
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "IronLog:RestTimer")
            .apply { acquire(timeoutMs) }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    private fun canNotify(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun serviceIntent(action: String, requestCode: Int): PendingIntent = PendingIntent.getService(
        this,
        requestCode,
        Intent(this, RestTimerService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val ACTION_SYNC = "app.ironlog.rest.SYNC"
        const val ACTION_ADD_30 = "app.ironlog.rest.ADD_30"
        const val ACTION_SKIP = "app.ironlog.rest.SKIP"
        const val ACTION_FINISH = "app.ironlog.rest.FINISH"
        private const val END_TOLERANCE_MS = 1_500L
        private const val WAKELOCK_MARGIN_MS = 5_000L
        private const val DONE_TIMEOUT_MS = 30_000L
    }
}

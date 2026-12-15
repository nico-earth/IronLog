package app.ironlog.service

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import app.ironlog.MainActivity
import app.ironlog.R
import app.ironlog.data.repo.AutoFinished
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.WorkoutRepository
import app.ironlog.domain.calc.AutoFinish
import app.ironlog.domain.calc.WorkoutLimit
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WorkoutLimitEntryPoint {
    fun limit(): WorkoutLimitChecker
}

/** Wakes up when the open workout reaches the max duration and closes it (the app may be in the background). */
class WorkoutLimitWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val limit = EntryPointAccessors.fromApplication(applicationContext, WorkoutLimitEntryPoint::class.java).limit()
        // Not due yet (the limit was raised meanwhile): wait for the new due time.
        if (limit.checkNow() == null) limit.schedule()
        return Result.success()
    }
}

/**
 * Max workout duration (Dec 2026). [checkNow] runs from the worker, at app start and every 30 s on the workout screen;
 * [schedule] (re)arms the worker for the open workout's due time. WorkManager may run late under Doze; the other
 * checks catch it as soon as the app is opened.
 */
@Singleton
class WorkoutLimitChecker @Inject constructor(
    @ApplicationContext private val context: Context,
    private val workouts: WorkoutRepository,
    private val settings: SettingsRepository,
    private val restTimer: RestTimerController,
) {
    private val work: WorkManager get() = WorkManager.getInstance(context)

    suspend fun checkNow(): AutoFinished? {
        val max = settings.current().maxWorkoutMin
        val result = workouts.autoFinishIfOverdue(max)
        if (result != null) {
            restTimer.skip()
            work.cancelUniqueWork(WORK)
            notifyClosed(result, max)
        }
        return result
    }

    /** Arms the worker for the open workout's due time; cancels it when there's none or the limit is off. */
    suspend fun schedule() {
        val open = workouts.getInProgress()
        val due = open?.let { WorkoutLimit.dueAt(it.startedAt, settings.current().maxWorkoutMin) }
        if (due == null) {
            work.cancelUniqueWork(WORK)
            return
        }
        val delay = (due - System.currentTimeMillis()).coerceAtLeast(0)
        work.enqueueUniqueWork(
            WORK,
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<WorkoutLimitWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build(),
        )
    }

    private fun notifyClosed(r: AutoFinished, max: Int) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(
            context,
            REQUEST_OPEN,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val limit = when {
            max < MIN_PER_H -> "$max min"
            max % MIN_PER_H == 0 -> "${max / MIN_PER_H} h"
            else -> "${max / MIN_PER_H} h ${max % MIN_PER_H} min"
        }
        val text = when (val w = r.what) {
            is AutoFinish.Finish -> {
                val at = Instant.ofEpochMilli(w.endedAt).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))
                "${r.name} was open over $limit, so it was saved, ending at your last set ($at)."
            }
            else -> "${r.name} was open over $limit with no set logged, so it was discarded."
        }
        val n = NotificationCompat.Builder(context, Notifications.CHANNEL_WORKOUT)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Workout closed automatically")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n)
    }

    companion object {
        const val WORK = "workout-limit"
        const val NOTIFICATION_ID = 3002
        const val REQUEST_OPEN = 32
        private const val MIN_PER_H = 60
    }
}

package app.ironlog.service

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import app.ironlog.MainActivity
import app.ironlog.R
import app.ironlog.data.ai.AiOutcome
import app.ironlog.data.ai.AiReviewRepository
import app.ironlog.data.ai.AiStore
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@EntryPoint
@InstallIn(SingletonComponent::class)
interface AiReviewEntryPoint {
    fun repo(): AiReviewRepository
}

/** AI weekly review (M5 block 5): a daily check that writes last week's review once it is due. Needs network. */
class AiReviewWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val repo = EntryPointAccessors.fromApplication(applicationContext, AiReviewEntryPoint::class.java).repo()
        return when (val outcome = repo.runIfDue()) {
            is AiOutcome.Saved -> {
                notifyReady(applicationContext)
                Result.success()
            }
            is AiOutcome.Error -> if (outcome.retry && runAttemptCount + 1 < MAX_ATTEMPTS) Result.retry() else Result.failure()
            else -> Result.success()
        }
    }

    private fun notifyReady(context: Context) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(
            context,
            REQUEST_OPEN,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, Notifications.CHANNEL_AI)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Your weekly review is ready")
            .setContentText("Open Progress to read it.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n)
    }

    companion object {
        const val MAX_ATTEMPTS = 4
        const val NOTIFICATION_ID = 3001
        const val REQUEST_OPEN = 31
    }
}

@Singleton
class AiReviewScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: AiStore,
) {
    private val work: WorkManager get() = WorkManager.getInstance(context)
    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Daily check while turned on (the review itself happens once a week). Safe to call at every launch. */
    suspend fun sync() {
        if (!store.current().enabled) {
            work.cancelUniqueWork(PERIODIC_WORK)
            return
        }
        work.enqueueUniquePeriodicWork(
            PERIODIC_WORK,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<AiReviewWorker>(1, TimeUnit.DAYS)
                .setConstraints(network)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_MIN, TimeUnit.MINUTES)
                .build(),
        )
    }

    /** A catch-up check now (e.g. right after turning it on on a due day). */
    fun checkNow() {
        work.enqueueUniqueWork(
            NOW_WORK,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<AiReviewWorker>().setConstraints(network).build(),
        )
    }

    companion object {
        const val PERIODIC_WORK = "ai-review-periodic"
        const val NOW_WORK = "ai-review-now"
        const val BACKOFF_MIN = 30L
    }
}

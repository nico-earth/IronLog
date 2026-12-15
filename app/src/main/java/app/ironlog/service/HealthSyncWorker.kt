package app.ironlog.service

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import app.ironlog.data.backup.AutoBackupScheduler
import app.ironlog.data.health.HealthStore
import app.ironlog.data.health.HealthSync
import app.ironlog.data.health.HealthSyncResult
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@EntryPoint
@InstallIn(SingletonComponent::class)
interface HealthSyncEntryPoint {
    fun sync(): HealthSync

    fun store(): HealthStore
}

/** One Health Connect sync pass (M5 block 4). Retries with backoff on errors (e.g. Health Connect rate limits). */
class HealthSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ep = EntryPointAccessors.fromApplication(applicationContext, HealthSyncEntryPoint::class.java)
        return try {
            when (ep.sync().run()) {
                is HealthSyncResult.Done, HealthSyncResult.Off -> Result.success()
                HealthSyncResult.NotReady -> Result.failure()
            }
        } catch (e: Exception) {
            ep.store().recordError("Last sync failed: ${e.message ?: e.javaClass.simpleName}")
            if (runAttemptCount + 1 < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        const val MAX_ATTEMPTS = 5
    }
}

/**
 * Schedules Health Connect syncs: 20 s after a finished workout, cardio entry, run, import or delete (a newer
 * request replaces a waiting one), at launch, and daily as a catch-up for edits.
 */
@Singleton
class HealthSyncScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: HealthStore,
) {
    private val work: WorkManager get() = WorkManager.getInstance(context)

    fun dataChanged() = enqueue(EVENT_DELAY_SEC)

    fun runNow() = enqueue(0)

    private fun enqueue(delaySec: Long) {
        work.enqueueUniqueWork(
            EVENT_WORK,
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<HealthSyncWorker>()
                .setInitialDelay(delaySec, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_MIN, TimeUnit.MINUTES)
                .build(),
        )
    }

    /** Daily job on while connected, off otherwise; plus one catch-up run at launch. Safe to call at every launch. */
    suspend fun sync() {
        if (!store.current().enabled) {
            work.cancelUniqueWork(PERIODIC_WORK)
            work.cancelUniqueWork(EVENT_WORK)
            return
        }
        work.enqueueUniquePeriodicWork(
            PERIODIC_WORK,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<HealthSyncWorker>(1, TimeUnit.DAYS).setInitialDelay(1, TimeUnit.DAYS).build(),
        )
        dataChanged()
    }

    companion object {
        const val EVENT_WORK = "health-sync-event"
        const val PERIODIC_WORK = "health-sync-periodic"
        const val EVENT_DELAY_SEC = 20L
        const val BACKOFF_MIN = 5L
    }
}

/** Repositories report changes once; both the auto-backup and Health Connect hear about it. */
@Singleton
class DataChanges @Inject constructor(
    private val backup: WorkAutoBackupScheduler,
    private val health: HealthSyncScheduler,
) : AutoBackupScheduler {
    override fun dataChanged() {
        backup.dataChanged()
        health.dataChanged()
    }
}

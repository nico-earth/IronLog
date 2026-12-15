package app.ironlog.service

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import app.ironlog.data.backup.AutoBackupOutcome
import app.ironlog.data.backup.AutoBackupRunner
import app.ironlog.data.backup.AutoBackupScheduler
import app.ironlog.data.backup.AutoBackupStore
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** The worker gets its dependencies through Hilt without hilt-work (no extra dependency, no custom WorkerFactory). */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface AutoBackupEntryPoint {
    fun runner(): AutoBackupRunner
}

/** One auto-backup run (SPEC F13.2). Retries with backoff on IO errors; gives up at once when the folder is gone. */
class AutoBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val runner = EntryPointAccessors.fromApplication(applicationContext, AutoBackupEntryPoint::class.java).runner()
        return when (val outcome = runner.run(force = inputData.getBoolean(KEY_FORCE, false))) {
            is AutoBackupOutcome.Failed -> when {
                outcome.permanent -> Result.failure()
                runAttemptCount + 1 < MAX_ATTEMPTS -> Result.retry()
                else -> {
                    runner.recordGaveUp(outcome.message)
                    Result.failure()
                }
            }
            else -> Result.success()
        }
    }

    companion object {
        const val KEY_FORCE = "force"
        const val MAX_ATTEMPTS = 3
    }
}

/**
 * Schedules auto-backups with WorkManager:
 * - after a finished workout, cardio entry or run: one run 30 s later (a newer request replaces a waiting one,
 *   so finishing two things in a row gives one backup);
 * - daily: a run that only writes when the data changed since the last backup;
 * - debug builds can switch the daily job to every 15 minutes, always writing, to check that 20 are kept.
 */
@Singleton
class WorkAutoBackupScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: AutoBackupStore,
) : AutoBackupScheduler {
    private val work: WorkManager get() = WorkManager.getInstance(context)

    override fun dataChanged() {
        work.enqueueUniqueWork(
            EVENT_WORK,
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<AutoBackupWorker>()
                .setInitialDelay(EVENT_DELAY_SEC, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_MIN, TimeUnit.MINUTES)
                .build(),
        )
    }

    /** "Back up now": runs at once and writes even when nothing changed. */
    fun runNow() {
        work.enqueueUniqueWork(
            NOW_WORK,
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<AutoBackupWorker>().setInputData(workDataOf(AutoBackupWorker.KEY_FORCE to true)).build(),
        )
    }

    /** Puts the periodic job in line with the settings: on with a folder, off without. Safe to call at every launch. */
    suspend fun sync() {
        val s = store.current()
        if (!s.enabled) {
            work.cancelUniqueWork(PERIODIC_WORK)
            work.cancelUniqueWork(EVENT_WORK)
            return
        }
        val debug = s.debugEvery15Min
        val request = if (debug) {
            PeriodicWorkRequestBuilder<AutoBackupWorker>(DEBUG_MINUTES, TimeUnit.MINUTES)
                .setInitialDelay(DEBUG_MINUTES, TimeUnit.MINUTES)
                .setInputData(workDataOf(AutoBackupWorker.KEY_FORCE to true))
        } else {
            // A new periodic job runs at once unless delayed; choosing the folder already backs up right away.
            PeriodicWorkRequestBuilder<AutoBackupWorker>(1, TimeUnit.DAYS)
                .setInitialDelay(1, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
        }
        // UPDATE keeps the current period's timing when nothing changed, and swaps daily/debug cleanly.
        work.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, request.build())
    }

    companion object {
        const val EVENT_WORK = "auto-backup-event"
        const val NOW_WORK = "auto-backup-now"
        const val PERIODIC_WORK = "auto-backup-periodic"
        const val EVENT_DELAY_SEC = 30L
        const val BACKOFF_MIN = 5L
        const val DEBUG_MINUTES = 15L
    }
}

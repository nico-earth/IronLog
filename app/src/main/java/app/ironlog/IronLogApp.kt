package app.ironlog

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import app.ironlog.data.repo.ExerciseRepository
import app.ironlog.data.repo.RunRepository
import app.ironlog.data.seed.SeedRepository
import app.ironlog.di.AppScope
import app.ironlog.service.AiReviewScheduler
import app.ironlog.service.HealthSyncScheduler
import app.ironlog.service.Notifications
import app.ironlog.service.WorkAutoBackupScheduler
import app.ironlog.ui.widget.WidgetRefresher
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.maplibre.android.MapLibre

@HiltAndroidApp
class IronLogApp : Application() {

    @Inject lateinit var seedRepository: SeedRepository

    @Inject lateinit var exerciseRepository: ExerciseRepository

    @Inject lateinit var autoBackup: WorkAutoBackupScheduler

    @Inject lateinit var widgets: WidgetRefresher

    @Inject lateinit var runs: RunRepository

    @Inject lateinit var healthSync: HealthSyncScheduler

    @Inject lateinit var aiReview: AiReviewScheduler

    @Inject lateinit var foodSeed: app.ironlog.data.seed.FoodSeedRepository

    @Inject lateinit var foods: app.ironlog.data.food.FoodRepository

    @Inject @AppScope
    lateinit var appScope: CoroutineScope

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
        // Map tiles (M3): MapLibre needs its singleton before any MapView. No API key, no telemetry.
        MapLibre.getInstance(this)
        // Seed the exercise library + default plates on first launch (idempotent, off the main thread).
        appScope.launch {
            seedRepository.ensureSeeded()
            foodSeed.ensureSeeded() // meal logger: default meal slots + USDA generic foods (MF0)
            foods.fillMicros() // vitamins and minerals for entries from before they were stored
            exerciseRepository.exercises.first() // warm the library cache so the picker opens instantly
            autoBackup.sync() // daily auto-backup job in line with the settings (F13.2)
            runs.backfillEfforts() // running PRs for runs from before v7, a restore or an import (M5)
            healthSync.sync() // Health Connect: daily job + a catch-up for edits made since the last run (M5)
            aiReview.sync() // AI weekly review: daily due-check while turned on (M5, opt-in)
        }
        appScope.launch { widgets.run() } // home widget follows the program while the app runs (M5)
    }
}

package app.ironlog.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import app.ironlog.BuildConfig
import app.ironlog.data.db.BackupDao
import app.ironlog.data.db.BodyMetricDao
import app.ironlog.data.db.ExerciseDao
import app.ironlog.data.db.GpsDao
import app.ironlog.data.db.IronLogDatabase
import app.ironlog.data.db.Migrations
import app.ironlog.data.db.PlateDao
import app.ironlog.data.db.ProgramDao
import app.ironlog.data.db.ProgressDao
import app.ironlog.data.db.RoutineDao
import app.ironlog.data.db.SessionDao
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AppScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): IronLogDatabase {
        val builder = Room.databaseBuilder(context, IronLogDatabase::class.java, IronLogDatabase.NAME).addMigrations(*Migrations.ALL)
        // Allowed in debug only. Never in release.
        if (BuildConfig.DEBUG) builder.fallbackToDestructiveMigration(dropAllTables = true)
        return builder.build()
    }

    @Provides fun exerciseDao(db: IronLogDatabase): ExerciseDao = db.exerciseDao()

    @Provides fun routineDao(db: IronLogDatabase): RoutineDao = db.routineDao()

    @Provides fun programDao(db: IronLogDatabase): ProgramDao = db.programDao()

    @Provides fun sessionDao(db: IronLogDatabase): SessionDao = db.sessionDao()

    @Provides fun plateDao(db: IronLogDatabase): PlateDao = db.plateDao()

    @Provides fun backupDao(db: IronLogDatabase): BackupDao = db.backupDao()

    @Provides fun progressDao(db: IronLogDatabase): ProgressDao = db.progressDao()

    @Provides fun bodyMetricDao(db: IronLogDatabase): BodyMetricDao = db.bodyMetricDao()

    @Provides fun gpsDao(db: IronLogDatabase): GpsDao = db.gpsDao()

    @Provides fun energyDao(db: IronLogDatabase): app.ironlog.data.db.EnergyDao = db.energyDao()

    @Provides fun healthDao(db: IronLogDatabase): app.ironlog.data.db.HealthDao = db.healthDao()

    @Provides fun stepDao(db: IronLogDatabase): app.ironlog.data.db.StepDao = db.stepDao()

    @Provides fun aiReviewDao(db: IronLogDatabase): app.ironlog.data.db.AiReviewDao = db.aiReviewDao()

    @Provides fun nutritionDao(db: IronLogDatabase): app.ironlog.data.db.NutritionDao = db.nutritionDao()

    @Provides fun targetDao(db: IronLogDatabase): app.ironlog.data.db.TargetDao = db.targetDao()

    @Provides fun nutritionBackupDao(db: IronLogDatabase): app.ironlog.data.db.NutritionBackupDao = db.nutritionBackupDao()

    @Provides
    @Singleton
    fun dataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create { context.preferencesDataStoreFile("settings") }

    @Provides fun httpEngine(engine: app.ironlog.data.off.UrlConnectionEngine): app.ironlog.data.off.HttpEngine = engine

    /** Long-lived scope for writes that must outlive a screen (e.g. finishing a workout). */
    @Provides
    @Singleton
    @AppScope
    fun appScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}

package app.ironlog.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * Schema history: 1 = M1; 2 = M2 (body_metric table, exercise.weightUnit); 3 = M3 (GPS tables, session.kind,
 * cardio extras on set_log); 4 = exercise.photoPath; 5 = M4 (session.importSource);
 * 6 = M5 progression + per-side; 7 = M5 run imports + best efforts;
 * 8 = M5 Health Connect sync state + AI weekly reviews; 9 = per-side weights; 10 = meal logger (MF0);
 * 11 = vitamins and minerals; 12 = how body fat was measured; 13 = old body fat
 * filed under calipers; 14 = own calories; 15 = daily steps, old cardio times;
 * 16 = left and right times; 17 = progression per routine and the Settings default. Every bump ships a Migration
 * with a MigrationTestHelper test (see Migrations.kt), even while debug builds still allow a destructive
 * fallback, so data survives upgrades.
 */
@Database(
    entities = [
        ExerciseEntity::class,
        ExerciseMuscleEntity::class,
        ExerciseAlternativeEntity::class,
        RoutineEntity::class,
        RoutineExerciseEntity::class,
        RoutineSetEntity::class,
        ProgramEntity::class,
        ProgramDayEntity::class,
        SessionEntity::class,
        SessionExerciseEntity::class,
        SetLogEntity::class,
        PlateEntity::class,
        BarEntity::class,
        BodyMetricEntity::class,
        GpsActivityEntity::class,
        GpsPointEntity::class,
        GpsSplitEntity::class,
        GpsBestEffortEntity::class,
        HealthSyncEntity::class,
        AiReviewEntity::class,
        DiagLogEntity::class,
        FoodEntity::class,
        FoodMeasureEntity::class,
        RecipeEntity::class,
        RecipeIngredientEntity::class,
        MealSlotEntity::class,
        FoodLogEntity::class,
        MealTemplateEntity::class,
        MealTemplateItemEntity::class,
        NutritionTargetEntity::class,
        NutritionDayEntity::class,
        StepDayEntity::class,
    ],
    version = IronLogDatabase.VERSION,
    exportSchema = true,
)
abstract class IronLogDatabase : RoomDatabase() {
    abstract fun exerciseDao(): ExerciseDao
    abstract fun routineDao(): RoutineDao
    abstract fun programDao(): ProgramDao
    abstract fun sessionDao(): SessionDao
    abstract fun plateDao(): PlateDao
    abstract fun backupDao(): BackupDao
    abstract fun progressDao(): ProgressDao
    abstract fun bodyMetricDao(): BodyMetricDao
    abstract fun gpsDao(): GpsDao

    abstract fun healthDao(): HealthDao

    abstract fun energyDao(): EnergyDao

    abstract fun stepDao(): StepDao

    abstract fun aiReviewDao(): AiReviewDao

    abstract fun nutritionDao(): NutritionDao

    abstract fun targetDao(): TargetDao

    abstract fun nutritionBackupDao(): NutritionBackupDao

    companion object {
        const val NAME = "ironlog.db"
        const val VERSION = 17
    }
}

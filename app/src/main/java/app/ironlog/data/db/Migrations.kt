package app.ironlog.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Room migrations (every schema change gets one). */
object Migrations {
    /** M2: per-exercise weight unit override and the body_metric table (SPEC F10). */
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `exercise` ADD COLUMN `weightUnit` TEXT")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `body_metric` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`uuid` TEXT NOT NULL, `date` TEXT NOT NULL, `type` TEXT NOT NULL, `value` REAL NOT NULL, `notes` TEXT, " +
                    "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)",
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_body_metric_uuid` ON `body_metric` (`uuid`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_body_metric_type_date` ON `body_metric` (`type`, `date`)")
        }
    }

    /** M3: GPS runs (SPEC §5.4), diagnostics log (F7.4a), standalone cardio sessions and cardio extras (F6). */
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `session` ADD COLUMN `kind` TEXT NOT NULL DEFAULT 'GYM'")
            listOf("`calories` INTEGER", "`avgHr` INTEGER", "`maxHr` INTEGER", "`inclinePct` REAL", "`level` REAL").forEach {
                db.execSQL("ALTER TABLE `set_log` ADD COLUMN $it")
            }
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `gps_activity` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `uuid` TEXT NOT NULL, " +
                    "`type` TEXT NOT NULL, `startedAt` INTEGER NOT NULL, `endedAt` INTEGER, `zoneId` TEXT NOT NULL, " +
                    "`status` TEXT NOT NULL, `distanceM` REAL NOT NULL, `movingTimeSec` INTEGER NOT NULL, " +
                    "`elapsedTimeSec` INTEGER NOT NULL, `elevationGainM` REAL, " +
                    "`avgPaceSecPerKm` REAL, `bestKmSec` REAL, `notes` TEXT, `polylineEncoded` TEXT, `activeSince` INTEGER, " +
                    "`segment` INTEGER NOT NULL, `programDayId` INTEGER, `sessionId` INTEGER, `createdAt` INTEGER NOT NULL, " +
                    "`updatedAt` INTEGER NOT NULL)",
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_gps_activity_uuid` ON `gps_activity` (`uuid`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_gps_activity_startedAt` ON `gps_activity` (`startedAt`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_gps_activity_status` ON `gps_activity` (`status`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `gps_point` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `activityId` INTEGER NOT NULL, " +
                    "`t` INTEGER NOT NULL, `lat` REAL NOT NULL, `lon` REAL NOT NULL, `altitudeM` REAL, `accuracyM` REAL NOT NULL, " +
                    "`speedMps` REAL, `bearing` REAL, `segment` INTEGER NOT NULL, `accepted` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`activityId`) REFERENCES `gps_activity`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_gps_point_activityId_t` ON `gps_point` (`activityId`, `t`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `gps_split` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `activityId` INTEGER NOT NULL, " +
                    "`index` INTEGER NOT NULL, `distanceM` REAL NOT NULL, `durationSec` REAL NOT NULL, `elevationDeltaM` REAL, " +
                    "FOREIGN KEY(`activityId`) REFERENCES `gps_activity`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_gps_split_activityId` ON `gps_split` (`activityId`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `diag_log` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `t` INTEGER NOT NULL, " +
                    "`activityId` INTEGER, `event` TEXT NOT NULL, `detail` TEXT)",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_diag_log_t` ON `diag_log` (`t`)")
        }
    }

    /** Exercise photos: the user's own photo per exercise (stock photos are assets, keyed by sourceId). */
    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `exercise` ADD COLUMN `photoPath` TEXT")
        }
    }

    /** M4: imported sessions remember their source (SPEC §8, Jefit import). */
    val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `session` ADD COLUMN `importSource` TEXT")
        }
    }

    /** M5: progression rule per routine exercise (SPEC F12), per-side reps and the progression chip on sets. */
    val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `routine_exercise` ADD COLUMN `progression` TEXT NOT NULL DEFAULT 'DOUBLE'")
            db.execSQL("ALTER TABLE `set_log` ADD COLUMN `repsLeft` INTEGER")
            db.execSQL("ALTER TABLE `set_log` ADD COLUMN `repsRight` INTEGER")
            db.execSQL("ALTER TABLE `set_log` ADD COLUMN `hint` TEXT")
        }
    }

    /** M5 block 3: run imports (GPX, Adidas) and running PRs. Efforts are filled in at the next launch. */
    val MIGRATION_6_7 = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `gps_activity` ADD COLUMN `importSource` TEXT")
            db.execSQL("ALTER TABLE `gps_activity` ADD COLUMN `sourceId` TEXT")
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_gps_activity_importSource_sourceId` " +
                    "ON `gps_activity` (`importSource`, `sourceId`)",
            )
            db.execSQL(CREATE_BEST_EFFORT)
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_gps_best_effort_activityId` ON `gps_best_effort` (`activityId`)")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_gps_best_effort_distanceM_durationSec` " +
                    "ON `gps_best_effort` (`distanceM`, `durationSec`)",
            )
        }
    }

    private const val CREATE_BEST_EFFORT = "CREATE TABLE IF NOT EXISTS `gps_best_effort` (" +
        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `activityId` INTEGER NOT NULL, `distanceM` REAL NOT NULL, " +
        "`durationSec` REAL NOT NULL, " +
        "FOREIGN KEY(`activityId`) REFERENCES `gps_activity`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"

    /** M5 blocks 4 and 5: what was written to Health Connect, and AI weekly reviews. Two new tables only. */
    val MIGRATION_7_8 = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `health_sync` (`clientId` TEXT NOT NULL, `version` INTEGER NOT NULL, " +
                    "`fingerprint` TEXT NOT NULL, PRIMARY KEY(`clientId`))",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `ai_review` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`weekStart` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `model` TEXT NOT NULL, `text` TEXT NOT NULL)",
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_ai_review_weekStart` ON `ai_review` (`weekStart`)")
        }
    }

    /** Dec 2026: per-side weights on sets (left / right logged with different loads). Two nullable columns. */
    val MIGRATION_8_9 = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `set_log` ADD COLUMN `weightLeftKg` REAL")
            db.execSQL("ALTER TABLE `set_log` ADD COLUMN `weightRightKg` REAL")
        }
    }

    /** Dec 2026: meal logger (MEAL-LOGGER-SPEC MF0): ten new, empty nutrition tables. SQL as exported in 10.json. */
    val MIGRATION_9_10 = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `food` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`uuid` TEXT NOT NULL, `name` TEXT NOT NULL, `brand` TEXT, `aliases` TEXT, `barcode` TEXT, " +
                    "`source` TEXT NOT NULL, `sourceId` TEXT, `basis` TEXT NOT NULL, `densityGPerMl` REAL, " +
                    "`lastUnit` TEXT, `kcal` REAL NOT NULL, `proteinG` REAL NOT NULL, `carbsG` REAL NOT NULL, " +
                    "`fatG` REAL NOT NULL, `fibreG` REAL, `sugarG` REAL, `satFatG` REAL, `saltG` REAL, " +
                    "`isFavorite` INTEGER NOT NULL, `isHidden` INTEGER NOT NULL, `isUserEdited` INTEGER NOT NULL, " +
                    "`fetchedAt` INTEGER, `dataQuality` TEXT, `deletedAt` INTEGER, `createdAt` INTEGER NOT NULL, " +
                    "`updatedAt` INTEGER NOT NULL)",
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_food_uuid` ON `food` (`uuid`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_food_name` ON `food` (`name`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_food_barcode` ON `food` (`barcode`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_food_sourceId` ON `food` (`sourceId`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `food_measure` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`uuid` TEXT NOT NULL, `foodId` INTEGER NOT NULL, `label` TEXT NOT NULL, `kind` TEXT NOT NULL, " +
                    "`unit` TEXT, `unitQty` REAL, `grams` REAL, `ml` REAL, `isDefault` INTEGER NOT NULL, " +
                    "`source` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`foodId`) REFERENCES `food`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_food_measure_foodId` ON `food_measure` (`foodId`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_food_measure_uuid` ON `food_measure` (`uuid`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `recipe` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`uuid` TEXT NOT NULL, `foodId` INTEGER NOT NULL, `portions` REAL NOT NULL, `cookedWeightG` REAL, " +
                    "`cookedWeightQty` REAL, `cookedWeightUnit` TEXT, `notes` TEXT, `isArchived` INTEGER NOT NULL, " +
                    "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)",
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_recipe_uuid` ON `recipe` (`uuid`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_recipe_foodId` ON `recipe` (`foodId`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `recipe_ingredient` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`uuid` TEXT NOT NULL, `recipeId` INTEGER NOT NULL, `foodId` INTEGER NOT NULL, " +
                    "`enteredQty` REAL NOT NULL, `enteredUnit` TEXT NOT NULL, `measureId` INTEGER, `amountG` REAL, " +
                    "`amountMl` REAL, `sortOrder` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`recipeId`) REFERENCES `recipe`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_recipe_ingredient_recipeId` ON `recipe_ingredient` (`recipeId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_recipe_ingredient_foodId` ON `recipe_ingredient` (`foodId`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_recipe_ingredient_uuid` ON `recipe_ingredient` (`uuid`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `meal_slot` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`uuid` TEXT NOT NULL, `name` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, " +
                    "`isActive` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)",
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_meal_slot_uuid` ON `meal_slot` (`uuid`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `food_log` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`uuid` TEXT NOT NULL, `date` TEXT NOT NULL, `zoneId` TEXT NOT NULL, `mealSlotId` INTEGER NOT NULL, " +
                    "`foodId` INTEGER, `name` TEXT NOT NULL, `brand` TEXT, `enteredQty` REAL NOT NULL, " +
                    "`enteredUnit` TEXT NOT NULL, `measureId` INTEGER, `measureLabel` TEXT, `amountG` REAL, " +
                    "`amountMl` REAL, `conversionNote` TEXT, `kcal` REAL NOT NULL, `proteinG` REAL NOT NULL, " +
                    "`carbsG` REAL NOT NULL, `fatG` REAL NOT NULL, `fibreG` REAL, `sugarG` REAL, `satFatG` REAL, " +
                    "`saltG` REAL, `method` TEXT NOT NULL, `templateId` INTEGER, `sortOrder` INTEGER NOT NULL, " +
                    "`note` TEXT, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)",
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_food_log_uuid` ON `food_log` (`uuid`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_food_log_date` ON `food_log` (`date`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_food_log_foodId` ON `food_log` (`foodId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_food_log_mealSlotId` ON `food_log` (`mealSlotId`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `meal_template` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`uuid` TEXT NOT NULL, `name` TEXT NOT NULL, `defaultMealSlotId` INTEGER, " +
                    "`isFavorite` INTEGER NOT NULL, `useCount` INTEGER NOT NULL, `lastUsedAt` INTEGER, " +
                    "`sortOrder` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)",
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_meal_template_uuid` ON `meal_template` (`uuid`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `meal_template_item` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`uuid` TEXT NOT NULL, `templateId` INTEGER NOT NULL, `foodId` INTEGER NOT NULL, " +
                    "`enteredQty` REAL NOT NULL, `enteredUnit` TEXT NOT NULL, `measureId` INTEGER, `amountG` REAL, " +
                    "`amountMl` REAL, `sortOrder` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`templateId`) REFERENCES `meal_template`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_meal_template_item_templateId` ON `meal_template_item` (`templateId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_meal_template_item_foodId` ON `meal_template_item` (`foodId`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_meal_template_item_uuid` ON `meal_template_item` (`uuid`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `nutrition_target` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`uuid` TEXT NOT NULL, `effectiveFrom` TEXT NOT NULL, `kcal` REAL NOT NULL, `proteinG` REAL NOT NULL, " +
                    "`carbsG` REAL NOT NULL, `fatG` REAL NOT NULL, `fibreG` REAL, `origin` TEXT NOT NULL, " +
                    "`inputsJson` TEXT, `createdAt` INTEGER NOT NULL)",
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_nutrition_target_uuid` ON `nutrition_target` (`uuid`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_nutrition_target_effectiveFrom` ON `nutrition_target` (`effectiveFrom`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `nutrition_day` (`date` TEXT NOT NULL, `trainingDayOverride` TEXT, " +
                    "`waterMl` REAL, `note` TEXT, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`date`))",
            )
        }
    }

    /** Vitamins, minerals and other details of foods and diary entries. */
    val MIGRATION_10_11 = object : Migration(10, 11) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `food` ADD COLUMN `micros` TEXT")
            db.execSQL("ALTER TABLE `food_log` ADD COLUMN `micros` TEXT")
        }
    }

    /** Body fat: smart scale or calipers, and the skinfolds. */
    val MIGRATION_11_12 = object : Migration(11, 12) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `body_metric` ADD COLUMN `method` TEXT")
            db.execSQL("ALTER TABLE `body_metric` ADD COLUMN `details` TEXT")
        }
    }

    /** Body fat from before the app asked how it was measured: all of it was taken with calipers. */
    val MIGRATION_12_13 = object : Migration(12, 13) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("UPDATE `body_metric` SET `method` = 'CALIPERS' WHERE `type` = 'BODY_FAT_PCT' AND `method` IS NULL")
        }
    }

    /** Calories burnt: the user's own number instead of the estimate. */
    val MIGRATION_13_14 = object : Migration(13, 14) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `session` ADD COLUMN `caloriesManual` INTEGER")
            db.execSQL("ALTER TABLE `gps_activity` ADD COLUMN `caloriesManual` INTEGER")
        }
    }

    /**
     * Daily steps; and Jefit cardio whose minutes were stored as hours (45 min as 45 h). No real entry is over 5 hours.
     * `updatedAt` moves so a connected Health Connect gets the corrected time too.
     */
    val MIGRATION_14_15 = object : Migration(14, 15) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `step_day` (`date` TEXT NOT NULL, `steps` INTEGER NOT NULL, " +
                    "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`date`))",
            )
            val wrong = "SELECT l.`id` FROM `set_log` l JOIN `session_exercise` x ON x.`id` = l.`sessionExerciseId` " +
                "JOIN `session` s ON s.`id` = x.`sessionId` WHERE s.`importSource` = 'jefit' AND l.`durationSec` > 18000"
            db.execSQL(
                "UPDATE `session` SET `updatedAt` = CAST(strftime('%s', 'now') AS INTEGER) * 1000 WHERE `id` IN " +
                    "(SELECT x.`sessionId` FROM `session_exercise` x JOIN `set_log` l ON l.`sessionExerciseId` = x.`id` " +
                    "WHERE l.`id` IN ($wrong))",
            )
            db.execSQL("UPDATE `set_log` SET `durationSec` = `durationSec` / 60 WHERE `id` IN ($wrong)")
        }
    }

    /** Dec 2026: left and right times on timed sets (side plank). Two nullable columns. */
    val MIGRATION_15_16 = object : Migration(15, 16) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `set_log` ADD COLUMN `durationLeftSec` INTEGER")
            db.execSQL("ALTER TABLE `set_log` ADD COLUMN `durationRightSec` INTEGER")
        }
    }

    /**
     * Progression defaults: a routine can pick a rule for its exercises (null = the Settings default),
     * and each exercise follows its routine unless it has its own. Exercises on Double, the old default, now follow;
     * those set to Linear or Off by hand keep their choice.
     */
    val MIGRATION_16_17 = object : Migration(16, 17) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `routine` ADD COLUMN `progression` TEXT")
            db.execSQL("ALTER TABLE `routine_exercise` ADD COLUMN `progressionOwn` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE `routine_exercise` SET `progressionOwn` = 1 WHERE `progression` != 'DOUBLE'")
        }
    }

    val ALL = arrayOf(
        MIGRATION_1_2,
        MIGRATION_2_3,
        MIGRATION_3_4,
        MIGRATION_4_5,
        MIGRATION_5_6,
        MIGRATION_6_7,
        MIGRATION_7_8,
        MIGRATION_8_9,
        MIGRATION_9_10,
        MIGRATION_10_11,
        MIGRATION_11_12,
        MIGRATION_12_13,
        MIGRATION_13_14,
        MIGRATION_14_15,
        MIGRATION_15_16,
        MIGRATION_16_17,
    )
}

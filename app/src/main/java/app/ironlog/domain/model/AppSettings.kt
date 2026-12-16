package app.ironlog.domain.model

import java.time.DayOfWeek

/** User settings (DataStore, SPEC §5.5 / F14). Defaults: lb for lifting, km for running. */
data class AppSettings(
    val unitWeight: WeightUnit = WeightUnit.LB,
    val unitDistance: DistanceUnit = DistanceUnit.KM,
    /** Body weight has its own unit, picked in the weigh-in logger; it doesn't follow [unitWeight]. */
    val unitBodyWeight: WeightUnit = WeightUnit.LB,
    val showRpeColumn: Boolean = true,
    val defaultRestCompoundSec: Int = 120,
    val defaultRestIsolationSec: Int = 90,
    val restTimerSound: Boolean = false,
    val restTimerVibrate: Boolean = true,
    val keepScreenOnDuringWorkout: Boolean = true,
    /** Seconds an open ✓ must be held to log a set in a live workout; 0 = a plain tap logs (Dec 2026). */
    val holdToLogSec: Int = 5,
    /** The user's id for the QR code in Settings (Dec 2026); blank until filled in. */
    val userId: String = "",
    /** A workout open longer than this is finished automatically (Dec 2026); 0 = off. */
    val maxWorkoutMin: Int = 120,
    val firstDayOfWeek: DayOfWeek = DayOfWeek.MONDAY,
    val e1rmFormula: E1rmFormula = E1rmFormula.EPLEY,
    /** Progression rule for routines that don't pick their own (SPEC F12). */
    val progressionDefault: ProgressionRule = ProgressionRule.DOUBLE,
    val secondaryMuscleSetWeight: Double = 0.5,
    /** Weekly hard-set target band per muscle (F9.4). */
    val weeklySetTargetMin: Int = 10,
    val weeklySetTargetMax: Int = 20,
    /** A week counts toward the streak with at least this many workouts (F9.5). */
    val streakMinSessions: Int = 3,
    val themeMode: ThemeMode = ThemeMode.DARK,
    // GPS (F14, F7.8, F7.12): auto-pause and audio cues off by default; map tiles on (OpenFreeMap).
    val gpsAutoPause: Boolean = false,
    val gpsAudioCues: Boolean = false,
    val mapTiles: Boolean = true,
    /** The one-time "Unrestricted battery" explainer before the first run (F7.4) was shown. */
    val batteryPromptShown: Boolean = false,
    /** Debug builds only: runs read a recorded GPX track instead of real GPS (SPEC §11 debug menu). */
    val debugGpsPlayback: Boolean = false,
    val onboardingDone: Boolean = false,
    /** The one-time health and safety notice was accepted (shown before anything else, once per install). */
    val healthNoticeAccepted: Boolean = false,
    /** Meal logger (MEAL-LOGGER-SPEC §4.7, Dec 2026). */
    val food: FoodSettings = FoodSettings(),
)

/**
 * Meal logger settings + the nutrition profile (MEAL-LOGGER-SPEC §4.5, §4.7). DataStore, like every setting, so they
 * ride in backups. Food units are per entry (N13); [measureSystem] only orders unit chips and names plain "cup".
 */
data class FoodSettings(
    val tabEnabled: Boolean = true,
    val energyUnit: EnergyUnit = EnergyUnit.KCAL,
    val measureSystem: MeasureSystem = MeasureSystem.US,
    /** Open Food Facts barcode / search lookups (N10.4). Off = local data only. */
    val onlineLookups: Boolean = true,
    /** Online text search shows this country's products first (N14.2). */
    val region: FoodRegion = FoodRegion.US,
    /** Product photos from OFF's image server; off avoids those extra requests. */
    val loadImages: Boolean = false,
    val showExtraNutrients: Boolean = false,
    /** A protein / carbs / fat pie on each meal of the diary. */
    val macroPies: Boolean = true,
    /** Weekly check-in day (MF2); null = the app's first day of the week. */
    val checkInDay: DayOfWeek? = null,
    /** Show the weekly check-in on the diary. */
    val checkInOn: Boolean = true,
    val profile: NutritionProfile = NutritionProfile(),
)

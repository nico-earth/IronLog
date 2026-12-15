package app.ironlog.domain.model

import java.time.LocalDate

// Meal logger ("Food", MEAL-LOGGER-SPEC.md §4). Canonical: kcal, grams, ml; a day is a local date.

/** Where a food came from. GENERIC = bundled USDA seed (not exported, re-linked by sourceId). */
enum class FoodSource { OFF, GENERIC, CUSTOM, RECIPE, AI_ESTIMATE, IMPORT }

/** Nutrients are stored per 100 g or per 100 ml. */
enum class FoodBasis(val label: String) { PER_100G("per 100 g"), PER_100ML("per 100 ml") }

enum class FoodDimension { MASS, VOLUME, MEASURE }

enum class MeasureSystem(val label: String) { METRIC("Metric"), US("US"), IMPERIAL("Imperial") }

/**
 * Units a food amount can be typed in (N13.1), each with its exact size in grams (mass) or ml (volume). A US cup and
 * an imperial cup are different units, never mixed up. [system] null = the same in every system.
 */
enum class FoodUnit(val dimension: FoodDimension, val factor: Double, val short: String, val system: MeasureSystem?) {
    G(FoodDimension.MASS, 1.0, "g", null),
    KG(FoodDimension.MASS, 1000.0, "kg", null),
    OZ(FoodDimension.MASS, 28.349523125, "oz", null),
    LB(FoodDimension.MASS, 453.59237, "lb", null),
    ML(FoodDimension.VOLUME, 1.0, "ml", null),
    L(FoodDimension.VOLUME, 1000.0, "l", null),
    TSP_METRIC(FoodDimension.VOLUME, 5.0, "tsp", MeasureSystem.METRIC),
    TBSP_METRIC(FoodDimension.VOLUME, 15.0, "tbsp", MeasureSystem.METRIC),
    CUP_METRIC(FoodDimension.VOLUME, 250.0, "cup", MeasureSystem.METRIC),
    TSP_US(FoodDimension.VOLUME, 4.92892159375, "tsp", MeasureSystem.US),
    TBSP_US(FoodDimension.VOLUME, 14.78676478125, "tbsp", MeasureSystem.US),
    FLOZ_US(FoodDimension.VOLUME, 29.5735295625, "fl oz", MeasureSystem.US),
    CUP_US(FoodDimension.VOLUME, 236.5882365, "cup", MeasureSystem.US),
    CUP_US_LABEL(FoodDimension.VOLUME, 240.0, "cup (label)", MeasureSystem.US),
    PINT_US(FoodDimension.VOLUME, 473.176473, "pint", MeasureSystem.US),
    QUART_US(FoodDimension.VOLUME, 946.352946, "quart", MeasureSystem.US),
    GAL_US(FoodDimension.VOLUME, 3785.411784, "gal", MeasureSystem.US),
    FLOZ_IMP(FoodDimension.VOLUME, 28.4130625, "fl oz", MeasureSystem.IMPERIAL),
    CUP_IMP(FoodDimension.VOLUME, 284.130625, "cup", MeasureSystem.IMPERIAL),
    PINT_IMP(FoodDimension.VOLUME, 568.26125, "pint", MeasureSystem.IMPERIAL),
    QUART_IMP(FoodDimension.VOLUME, 1136.5225, "quart", MeasureSystem.IMPERIAL),
    GAL_IMP(FoodDimension.VOLUME, 4546.09, "gal", MeasureSystem.IMPERIAL),

    /** A food-specific measure (scoop, slice, egg, portion): size in `food_measure`. */
    MEASURE(FoodDimension.MEASURE, 1.0, "", null),
}

/** COUNT = a piece / scoop / portion; VOLUME = a standard volume of this food (gives its density). */
enum class MeasureKind { COUNT, VOLUME }

enum class MeasureSource { OFF, SEED, USER, LABEL, RECIPE_PORTION }

/** How a diary entry was made. IMPORT_MFP = MyFitnessPal import (MF1). */
enum class LogMethod { MANUAL, RECENT, COPY, TEMPLATE, BARCODE, QUICK_ADD, AI_PHOTO, IMPORT_MFP }

enum class DataQuality { COMPLETE, MISSING_MACROS, COMPUTED_KCAL }

enum class TargetOrigin { MANUAL, WIZARD, CHECK_IN }

enum class NutritionGoal(val label: String) { BULK("Bulk"), MAINTAIN("Maintain"), CUT("Cut") }

/** Sex used by the BMR formula only; UNSPECIFIED averages the two constants. */
enum class FormulaSex(val label: String) { MALE("Male"), FEMALE("Female"), UNSPECIFIED("Unspecified") }

/** TDEE multiplier; AUTO derives it from the training log (N7.2). */
enum class ActivityLevel(val label: String, val factor: Double?) {
    AUTO("Auto (from training log)", null),
    SEDENTARY("Sedentary", 1.2),
    LIGHT("Light", 1.375),
    MODERATE("Moderate", 1.55),
    VERY("Very active", 1.725),
    EXTRA("Extra active", 1.9),
}

enum class TrainingDayMode { OFF, LIFT_DAYS }

enum class DayTypeOverride { TRAINING, REST }

/** Which products an online text search ranks first (N14.2). Barcodes are always looked up worldwide. */
enum class FoodRegion(val label: String, val offTag: String) {
    US("US", "en:united-states"),
    FRANCE("France", "en:france"),
}

enum class EnergyUnit(val label: String) { KCAL("kcal"), KJ("kJ") }

/** Nutrition profile for suggested targets (N7). Body weight comes from body_metric, never from here. */
data class NutritionProfile(
    val sex: FormulaSex = FormulaSex.UNSPECIFIED,
    val birthYear: Int? = null,
    val heightCm: Double? = null,
    val activity: ActivityLevel = ActivityLevel.AUTO,
    val goal: NutritionGoal = NutritionGoal.BULK,
    /** Signed % of body weight per week, e.g. +0.25 for a lean bulk. */
    val ratePctPerWeek: Double = 0.25,
    val proteinGPerKg: Double = 1.8,
    val fatPctKcal: Double = 25.0,
    val trainingDayBoostPct: Double = 10.0,
    val trainingDayMode: TrainingDayMode = TrainingDayMode.OFF,
    /** When it was switched on: weeks before that one keep the targets they had. */
    val trainingDaySince: LocalDate? = null,
)

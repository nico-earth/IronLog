package app.ironlog.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import app.ironlog.domain.model.DataQuality
import app.ironlog.domain.model.DayTypeOverride
import app.ironlog.domain.model.FoodBasis
import app.ironlog.domain.model.FoodSource
import app.ironlog.domain.model.FoodUnit
import app.ironlog.domain.model.LogMethod
import app.ironlog.domain.model.MeasureKind
import app.ironlog.domain.model.MeasureSource
import app.ironlog.domain.model.TargetOrigin

// Meal logger tables (DB v10, `micros` since v11, MEAL-LOGGER-SPEC.md §4). kcal; grams and ml as Double; nutrients per 100 g / 100 ml.
// Every amount the user types is kept as typed (enteredQty + enteredUnit [+ measureId]) and as grams / ml (N13.3).

@Entity(
    tableName = "food",
    indices = [Index(value = ["uuid"], unique = true), Index("name"), Index("barcode"), Index("sourceId")],
)
data class FoodEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val name: String,
    val brand: String? = null,
    /** `;`-separated extra search names ("white rice" for the USDA "Rice, white, long-grain…"). */
    val aliases: String? = null,
    /** Normalised EAN-13 / GTIN; unique among non-deleted foods (checked in code). */
    val barcode: String? = null,
    val source: FoodSource,
    /** OFF code or "fdc:<id>" for the USDA seed. */
    val sourceId: String? = null,
    val basis: FoodBasis = FoodBasis.PER_100G,
    val densityGPerMl: Double? = null,
    /** FoodUnit name or "measure:<uuid>" last used for this food (amount sheet default). */
    val lastUnit: String? = null,
    val kcal: Double,
    val proteinG: Double,
    val carbsG: Double,
    val fatG: Double,
    val fibreG: Double? = null,
    val sugarG: Double? = null,
    val satFatG: Double? = null,
    val saltG: Double? = null,
    /** Vitamins, minerals…: "CALCIUM=125.0;IRON=2.1" (`Micros`), per 100 g / ml for a food. Null = none stated. */
    val micros: String? = null,
    val isFavorite: Boolean = false,
    val isHidden: Boolean = false,
    /** The user corrected OFF data: an OFF refresh never overwrites it. */
    val isUserEdited: Boolean = false,
    val fetchedAt: Long? = null,
    val dataQuality: DataQuality? = null,
    val deletedAt: Long? = null,
    val createdAt: Long,
    val updatedAt: Long,
)

/** Servings and household measures: "1 scoop = 31 g", "1 cup (US), cooked = 158 g". A volume measure gives the density. */
@Entity(
    tableName = "food_measure",
    foreignKeys = [ForeignKey(FoodEntity::class, ["id"], ["foodId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("foodId"), Index(value = ["uuid"], unique = true)],
)
data class FoodMeasureEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val foodId: Long,
    val label: String,
    val kind: MeasureKind = MeasureKind.COUNT,
    /** For VOLUME measures: the standard unit and quantity (1 CUP_US). */
    val unit: FoodUnit? = null,
    val unitQty: Double? = null,
    val grams: Double? = null,
    val ml: Double? = null,
    val isDefault: Boolean = false,
    val source: MeasureSource = MeasureSource.USER,
    val createdAt: Long,
    val updatedAt: Long,
)

/** A dish logged through its own `food` row (source RECIPE). Nutrients are denormalised there on every change. */
@Entity(
    tableName = "recipe",
    indices = [Index(value = ["uuid"], unique = true), Index("foodId")],
)
data class RecipeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val foodId: Long,
    val portions: Double = 1.0,
    /** Weighed pot; per-100 g values use it when set. Kept as typed too ("4.2 lb"). */
    val cookedWeightG: Double? = null,
    val cookedWeightQty: Double? = null,
    val cookedWeightUnit: FoodUnit? = null,
    val notes: String? = null,
    val isArchived: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "recipe_ingredient",
    foreignKeys = [ForeignKey(RecipeEntity::class, ["id"], ["recipeId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("recipeId"), Index("foodId"), Index(value = ["uuid"], unique = true)],
)
data class RecipeIngredientEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val recipeId: Long,
    val foodId: Long,
    val enteredQty: Double,
    val enteredUnit: FoodUnit,
    val measureId: Long? = null,
    val amountG: Double? = null,
    val amountMl: Double? = null,
    val sortOrder: Int = 0,
)

/** Breakfast, Lunch, Dinner, Snacks by default; renameable, reorderable, up to 8. */
@Entity(tableName = "meal_slot", indices = [Index(value = ["uuid"], unique = true)])
data class MealSlotEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val name: String,
    val sortOrder: Int,
    val isActive: Boolean = true,
    val createdAt: Long,
    val updatedAt: Long,
)

/** One diary entry with a nutrient snapshot: editing the food later never rewrites it. */
@Entity(
    tableName = "food_log",
    indices = [Index(value = ["uuid"], unique = true), Index("date"), Index("foodId"), Index("mealSlotId")],
)
data class FoodLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    /** Local calendar date, ISO yyyy-MM-dd, and the zone it was logged in. */
    val date: String,
    val zoneId: String,
    val mealSlotId: Long,
    /** Null for quick add and imported meal totals. */
    val foodId: Long? = null,
    /** Snapshot of the display name ("Quick add" or the food's name). */
    val name: String,
    val brand: String? = null,
    val enteredQty: Double,
    val enteredUnit: FoodUnit,
    val measureId: Long? = null,
    /** Snapshot of the measure's label when [enteredUnit] is MEASURE ("scoop"). */
    val measureLabel: String? = null,
    val amountG: Double? = null,
    val amountMl: Double? = null,
    /** How a volume ↔ mass conversion was made, e.g. "1 cup cooked = 158 g (USDA)". */
    val conversionNote: String? = null,
    val kcal: Double,
    val proteinG: Double,
    val carbsG: Double,
    val fatG: Double,
    val fibreG: Double? = null,
    val sugarG: Double? = null,
    val satFatG: Double? = null,
    val saltG: Double? = null,
    /** Vitamins, minerals…: "CALCIUM=125.0;IRON=2.1" (`Micros`), per 100 g / ml for a food. Null = none stated. */
    val micros: String? = null,
    val method: LogMethod = LogMethod.MANUAL,
    val templateId: Long? = null,
    val sortOrder: Int = 0,
    val note: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(tableName = "meal_template", indices = [Index(value = ["uuid"], unique = true)])
data class MealTemplateEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val name: String,
    val defaultMealSlotId: Long? = null,
    val isFavorite: Boolean = false,
    val useCount: Int = 0,
    val lastUsedAt: Long? = null,
    val sortOrder: Int = 0,
    val createdAt: Long,
    val updatedAt: Long,
)

/** A template item keeps the unit it was saved with (N13.7); grams are recomputed when it's applied. */
@Entity(
    tableName = "meal_template_item",
    foreignKeys = [ForeignKey(MealTemplateEntity::class, ["id"], ["templateId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("templateId"), Index("foodId"), Index(value = ["uuid"], unique = true)],
)
data class MealTemplateItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val templateId: Long,
    val foodId: Long,
    val enteredQty: Double,
    val enteredUnit: FoodUnit,
    val measureId: Long? = null,
    val amountG: Double? = null,
    val amountMl: Double? = null,
    val sortOrder: Int = 0,
)

/** Daily targets in force from [effectiveFrom] (ISO date) on, so changing targets never rewrites history. */
@Entity(tableName = "nutrition_target", indices = [Index(value = ["uuid"], unique = true), Index("effectiveFrom")])
data class NutritionTargetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val effectiveFrom: String,
    val kcal: Double,
    val proteinG: Double,
    val carbsG: Double,
    val fatG: Double,
    val fibreG: Double? = null,
    val origin: TargetOrigin = TargetOrigin.MANUAL,
    /** What the calculator used, for the "why" sheet. */
    val inputsJson: String? = null,
    val createdAt: Long,
)

/** Optional per-day facts (training-day override, water later). Keyed by ISO date. */
@Entity(tableName = "nutrition_day")
data class NutritionDayEntity(
    @PrimaryKey val date: String,
    val trainingDayOverride: DayTypeOverride? = null,
    val waterMl: Double? = null,
    val note: String? = null,
    val updatedAt: Long,
)

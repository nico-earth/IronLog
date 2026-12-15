package app.ironlog.data.backup

import app.ironlog.domain.model.ActivityLevel
import app.ironlog.domain.model.DataQuality
import app.ironlog.domain.model.DayTypeOverride
import app.ironlog.domain.model.EnergyUnit
import app.ironlog.domain.model.FoodBasis
import app.ironlog.domain.model.FoodRegion
import app.ironlog.domain.model.FoodSource
import app.ironlog.domain.model.FoodUnit
import app.ironlog.domain.model.FormulaSex
import app.ironlog.domain.model.LogMethod
import app.ironlog.domain.model.MeasureKind
import app.ironlog.domain.model.MeasureSource
import app.ironlog.domain.model.MeasureSystem
import app.ironlog.domain.model.NutritionGoal
import app.ironlog.domain.model.TargetOrigin
import app.ironlog.domain.model.TrainingDayMode
import kotlinx.serialization.Serializable

/**
 * Meal logger section of the backup (format v5, MEAL-LOGGER-SPEC N9). Rows point at each other by uuid. A food is
 * referenced by [BFoodRef]: its uuid, or for the bundled USDA foods (never exported) their stable `sourceId`, so a
 * restore on a fresh install re-links them to the seed.
 */
@Serializable
data class BNutrition(
    /** Custom, scanned, recipe and imported foods, plus seed foods the user edited. */
    val foods: List<BFood> = emptyList(),
    val measures: List<BMeasure> = emptyList(),
    /** Favourite / hidden / last unit of untouched seed foods. */
    val seedFoodState: List<BSeedFoodState> = emptyList(),
    val recipes: List<BRecipe> = emptyList(),
    val mealSlots: List<BMealSlot> = emptyList(),
    val logs: List<BFoodLog> = emptyList(),
    val templates: List<BMealTemplate> = emptyList(),
    val targets: List<BNutritionTarget> = emptyList(),
    val days: List<BNutritionDay> = emptyList(),
)

@Serializable
data class BFoodRef(val uuid: String? = null, val sourceId: String? = null)

@Serializable
data class BFood(
    val uuid: String,
    val name: String,
    val brand: String? = null,
    val aliases: String? = null,
    val barcode: String? = null,
    val source: FoodSource,
    val sourceId: String? = null,
    val basis: FoodBasis,
    val densityGPerMl: Double? = null,
    val lastUnit: String? = null,
    val kcal: Double,
    val proteinG: Double,
    val carbsG: Double,
    val fatG: Double,
    val fibreG: Double? = null,
    val sugarG: Double? = null,
    val satFatG: Double? = null,
    val saltG: Double? = null,
    val micros: String? = null,
    val isFavorite: Boolean = false,
    val isHidden: Boolean = false,
    val isUserEdited: Boolean = false,
    val fetchedAt: Long? = null,
    val dataQuality: DataQuality? = null,
    val deletedAt: Long? = null,
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
data class BMeasure(
    val uuid: String,
    val food: BFoodRef,
    val label: String,
    val kind: MeasureKind,
    val unit: FoodUnit? = null,
    val unitQty: Double? = null,
    val grams: Double? = null,
    val ml: Double? = null,
    val isDefault: Boolean = false,
    val source: MeasureSource,
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
data class BSeedFoodState(val sourceId: String, val isFavorite: Boolean, val isHidden: Boolean, val lastUnit: String? = null)

@Serializable
data class BRecipe(
    val uuid: String,
    val foodUuid: String,
    val portions: Double,
    val cookedWeightG: Double? = null,
    val cookedWeightQty: Double? = null,
    val cookedWeightUnit: FoodUnit? = null,
    val notes: String? = null,
    val isArchived: Boolean = false,
    val ingredients: List<BAmountItem> = emptyList(),
    val createdAt: Long,
    val updatedAt: Long,
)

/** A food + amount as typed (recipe ingredient, template item). */
@Serializable
data class BAmountItem(
    val uuid: String,
    val food: BFoodRef,
    val enteredQty: Double,
    val enteredUnit: FoodUnit,
    val measureUuid: String? = null,
    val amountG: Double? = null,
    val amountMl: Double? = null,
    val sortOrder: Int = 0,
)

@Serializable
data class BMealSlot(
    val uuid: String,
    val name: String,
    val sortOrder: Int,
    val isActive: Boolean = true,
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
data class BFoodLog(
    val uuid: String,
    val date: String,
    val zoneId: String,
    val slotUuid: String,
    val food: BFoodRef? = null,
    val name: String,
    val brand: String? = null,
    val enteredQty: Double,
    val enteredUnit: FoodUnit,
    val measureUuid: String? = null,
    val measureLabel: String? = null,
    val amountG: Double? = null,
    val amountMl: Double? = null,
    val conversionNote: String? = null,
    val kcal: Double,
    val proteinG: Double,
    val carbsG: Double,
    val fatG: Double,
    val fibreG: Double? = null,
    val sugarG: Double? = null,
    val satFatG: Double? = null,
    val saltG: Double? = null,
    val micros: String? = null,
    val method: LogMethod,
    val templateUuid: String? = null,
    val sortOrder: Int = 0,
    val note: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
data class BMealTemplate(
    val uuid: String,
    val name: String,
    val defaultSlotUuid: String? = null,
    val isFavorite: Boolean = false,
    val useCount: Int = 0,
    val lastUsedAt: Long? = null,
    val sortOrder: Int = 0,
    val items: List<BAmountItem> = emptyList(),
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
data class BNutritionTarget(
    val uuid: String,
    val effectiveFrom: String,
    val kcal: Double,
    val proteinG: Double,
    val carbsG: Double,
    val fatG: Double,
    val fibreG: Double? = null,
    val origin: TargetOrigin,
    val inputsJson: String? = null,
    val createdAt: Long,
)

@Serializable
data class BNutritionDay(
    val date: String,
    val trainingDayOverride: DayTypeOverride? = null,
    val waterMl: Double? = null,
    val note: String? = null,
    val updatedAt: Long,
)

/** Food settings + nutrition profile (in [BSettings] since v5). */
@Serializable
data class BFoodSettings(
    val tabEnabled: Boolean = true,
    val energyUnit: EnergyUnit = EnergyUnit.KCAL,
    val measureSystem: MeasureSystem = MeasureSystem.US,
    val onlineLookups: Boolean = true,
    val loadImages: Boolean = false,
    val showExtraNutrients: Boolean = false,
    val checkInDay: String? = null,
    val sex: FormulaSex = FormulaSex.UNSPECIFIED,
    val birthYear: Int? = null,
    val heightCm: Double? = null,
    val activity: ActivityLevel = ActivityLevel.AUTO,
    val goal: NutritionGoal = NutritionGoal.BULK,
    val ratePctPerWeek: Double = 0.25,
    val proteinGPerKg: Double = 1.8,
    val fatPctKcal: Double = 25.0,
    val trainingDayBoostPct: Double = 10.0,
    val trainingDayMode: TrainingDayMode = TrainingDayMode.OFF,
    val region: FoodRegion = FoodRegion.US,
    val macroPies: Boolean = true,
    val checkInOn: Boolean = true,
    val trainingDaySince: String? = null,
)

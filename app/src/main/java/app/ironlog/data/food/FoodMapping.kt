package app.ironlog.data.food

import app.ironlog.data.db.FoodEntity
import app.ironlog.data.db.FoodLogEntity
import app.ironlog.data.db.FoodMeasureEntity
import app.ironlog.domain.calc.FoodSpec
import app.ironlog.domain.calc.MeasureInfo
import app.ironlog.domain.calc.Micros
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.calc.TypedAmount
import app.ironlog.domain.model.FoodBasis
import app.ironlog.domain.model.FoodSource

/** A food with its measures, ready for the amount math. */
data class FoodDetail(val food: FoodEntity, val measures: List<FoodMeasureEntity>) {
    val id: Long get() = food.id
    val spec: FoodSpec by lazy { FoodSpec(food.basis, food.per100(), food.densityGPerMl, measures.map { it.toInfo() }) }

    fun measureLabel(id: Long?): String? = measures.firstOrNull { it.id == id }?.label
}

/** A food and an amount as typed: what the picker returns to the diary, a template or a recipe. */
data class FoodPick(val foodId: Long, val amount: TypedAmount)

fun FoodEntity.per100() = Nutrients(kcal, proteinG, carbsG, fatG, fibreG, sugarG, satFatG, saltG, Micros.decode(micros))

fun FoodEntity.withNutrients(n: Nutrients) = copy(
    kcal = n.kcal,
    proteinG = n.proteinG,
    carbsG = n.carbsG,
    fatG = n.fatG,
    fibreG = n.fibreG,
    sugarG = n.sugarG,
    satFatG = n.satFatG,
    saltG = n.saltG,
    micros = Micros.encode(n.micros),
)

fun FoodMeasureEntity.toInfo() = MeasureInfo(id, label, kind, unit, unitQty, grams, ml, isDefault, source)

fun FoodLogEntity.nutrients() = Nutrients(kcal, proteinG, carbsG, fatG, fibreG, sugarG, satFatG, saltG, Micros.decode(micros))

fun FoodLogEntity.withNutrients(n: Nutrients) = copy(
    kcal = n.kcal,
    proteinG = n.proteinG,
    carbsG = n.carbsG,
    fatG = n.fatG,
    fibreG = n.fibreG,
    sugarG = n.sugarG,
    satFatG = n.satFatG,
    saltG = n.saltG,
    micros = Micros.encode(n.micros),
)

fun FoodLogEntity.typed() = TypedAmount(enteredQty, enteredUnit, measureId)

/**
 * The food as it was when [log] was made: changing an entry's amount scales its own snapshot, so a later edit of the
 * food doesn't slip into history (spec principle 4).
 */
fun FoodDetail.asLogged(log: FoodLogEntity): FoodDetail {
    val amount = (if (food.basis == FoodBasis.PER_100G) log.amountG else log.amountMl)?.takeIf { it > 0 } ?: return this
    return copy(food = food.withNutrients(log.nutrients() * (100 / amount)))
}

val FoodSource.label: String
    get() = when (this) {
        FoodSource.OFF -> "Open Food Facts"
        FoodSource.GENERIC -> "USDA"
        FoodSource.CUSTOM -> "My food"
        FoodSource.RECIPE -> "Recipe"
        FoodSource.AI_ESTIMATE -> "Estimate"
        FoodSource.IMPORT -> "Imported"
    }

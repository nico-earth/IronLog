package app.ironlog.domain.calc

import app.ironlog.domain.model.FoodBasis

/** One ingredient: the food and its canonical amount. */
data class IngredientAmount(val food: FoodSpec, val amount: ResolvedAmount)

/** [per100] and [portionG] use the cooked weight when the pot was weighed, else the raw ingredient sum. */
data class RecipeTotals(val total: Nutrients, val weightG: Double, val portionG: Double, val perPortion: Nutrients, val per100: Nutrients)

/** Recipes (N5.2): sums ingredients, then splits by portions and by weight. */
object RecipeMath {
    fun totals(ingredients: List<IngredientAmount>, portions: Double, cookedWeightG: Double?): RecipeTotals {
        val total = ingredients.fold(Nutrients()) { acc, i -> acc + FoodUnits.nutrients(i.food, i.amount) }
        val raw = ingredients.sumOf { rawWeight(it) }
        val weight = cookedWeightG?.takeIf { it > 0 } ?: raw
        val p = portions.takeIf { it > 0 } ?: 1.0
        return RecipeTotals(total, weight, weight / p, total * (1 / p), if (weight > 0) total * (100 / weight) else Nutrients())
    }

    /** Liquids without a known density count 1 g per ml in the raw sum (weighing the pot replaces this estimate). */
    private fun rawWeight(i: IngredientAmount): Double =
        i.amount.grams ?: i.amount.ml?.times(if (i.food.basis == FoodBasis.PER_100ML) i.food.densityGPerMl ?: 1.0 else 1.0) ?: 0.0

    /** True if putting [ingredient] into [recipe] would make a recipe contain itself. Keys are the recipes' food ids. */
    fun wouldCycle(recipe: Long, ingredient: Long, ingredientsOf: Map<Long, List<Long>>): Boolean {
        val seen = HashSet<Long>()
        val todo = ArrayDeque(listOf(ingredient))
        while (todo.isNotEmpty()) {
            val f = todo.removeFirst()
            if (f == recipe) return true
            if (seen.add(f)) todo += ingredientsOf[f].orEmpty()
        }
        return false
    }
}

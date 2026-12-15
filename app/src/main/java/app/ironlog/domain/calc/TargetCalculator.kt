package app.ironlog.domain.calc

import app.ironlog.domain.model.ActivityLevel
import app.ironlog.domain.model.NutritionGoal
import app.ironlog.domain.model.NutritionProfile
import kotlin.math.max
import kotlin.math.roundToInt

/** Suggested daily targets and everything needed to show "why" (N7.1). */
data class TargetSuggestion(
    val kcal: Int,
    val proteinG: Int,
    val carbsG: Int,
    val fatG: Int,
    val fibreG: Int,
    val bmr: Double,
    val activityFactor: Double,
    val tdee: Double,
    /** kcal/day added (bulk) or removed (cut). */
    val surplus: Double,
    val why: List<String>,
)

/** Mifflin-St Jeor + activity + goal rate (MEAL-LOGGER-SPEC N7.2). Suggestions only: the user can always type their own. */
object TargetCalculator {
    private const val KCAL_PER_KG = 7700.0
    private const val DAYS = 7
    private const val KCAL_G_PROTEIN = 4
    private const val KCAL_G_CARB = 4
    private const val KCAL_G_FAT = 9
    private const val MIN_FAT_G_PER_KG = 0.6
    private const val FIBRE_PER_1000 = 14
    private const val SITTING = 1.2

    const val BULK_RATE = 0.25
    const val CUT_RATE = -0.5

    fun defaultRate(goal: NutritionGoal): Double = when (goal) {
        NutritionGoal.BULK -> BULK_RATE
        NutritionGoal.MAINTAIN -> 0.0
        NutritionGoal.CUT -> CUT_RATE
    }

    /** AUTO: sessions + runs per week over the last 4 weeks → factor. */
    fun autoActivity(perWeek: Double): ActivityLevel = when {
        perWeek < 2 -> ActivityLevel.SEDENTARY
        perWeek < 4 -> ActivityLevel.LIGHT
        perWeek < 6 -> ActivityLevel.MODERATE
        else -> ActivityLevel.VERY
    }

    /** The part of [tdee] that stands for training: what's above a day of mostly sitting. */
    fun trainingPart(bmr: Double, tdee: Double): Double = max(0.0, tdee - bmr * SITTING)

    fun suggest(p: NutritionProfile, weightKg: Double, age: Int, trainingDaysPerWeek: Double): TargetSuggestion? {
        val cm = p.heightCm ?: return null
        val s = RestingEnergy.sexConstant(p.sex)
        val bmr = RestingEnergy.mifflin(weightKg, cm, age, p.sex)
        val level = if (p.activity == ActivityLevel.AUTO) autoActivity(trainingDaysPerWeek) else p.activity
        val factor = level.factor ?: SITTING
        val tdee = bmr * factor
        val rate = if (p.goal == NutritionGoal.MAINTAIN) 0.0 else p.ratePctPerWeek
        val surplus = weightKg * rate / 100 * KCAL_PER_KG / DAYS
        val kcal = ((tdee + surplus) / 10).roundToInt() * 10
        val protein = (weightKg * p.proteinGPerKg).roundToInt()
        val fat = max(kcal * p.fatPctKcal / 100 / KCAL_G_FAT, weightKg * MIN_FAT_G_PER_KG).roundToInt()
        val carbs = max(0.0, (kcal - protein * KCAL_G_PROTEIN - fat * KCAL_G_FAT) / KCAL_G_CARB.toDouble()).roundToInt()
        val fibre = (kcal * FIBRE_PER_1000 / 1000.0).roundToInt()
        val n = FoodUnits::number
        val why = listOf(
            "Resting energy (Mifflin-St Jeor): 10 × ${n(weightKg)} kg + 6.25 × ${n(cm)} cm − 5 × $age years " +
                "${if (s < 0) "−" else "+"} ${kotlin.math.abs(s)} = ${bmr.roundToInt()} kcal",
            "Activity: × ${BigDecimalText.of(factor)} (${level.label.lowercase()}" +
                (if (p.activity == ActivityLevel.AUTO) ", based on ${n(trainingDaysPerWeek)} training days/week" else "") +
                ") = ${tdee.roundToInt()} kcal to maintain",
            if (surplus == 0.0) {
                "Goal: maintain, so nothing added"
            } else {
                "Goal: ${if (rate > 0) "+" else "−"}${n(kotlin.math.abs(rate))} % body weight per week = " +
                    "${if (surplus > 0) "+" else "−"}${kotlin.math.abs(surplus).roundToInt()} kcal/day"
            },
            "Protein: ${n(p.proteinGPerKg)} g per kg of body weight",
            "Fat: ${n(p.fatPctKcal)} % of calories, at least $MIN_FAT_G_PER_KG g per kg",
            "Carbs: the rest. Fibre: $FIBRE_PER_1000 g per 1,000 kcal",
        )
        return TargetSuggestion(kcal, protein, carbs, fat, fibre, bmr, factor, tdee, surplus, why)
    }
}

/** 1.375 must not be shown as 1.38. */
private object BigDecimalText {
    fun of(v: Double): String = java.math.BigDecimal.valueOf(v).stripTrailingZeros().toPlainString()
}

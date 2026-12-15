package app.ironlog.domain.model

enum class NutrientGroup(val label: String) {
    MAIN("Energy and macros"),
    DETAIL("Sugars, fats and fibre"),
    MINERAL("Minerals"),
    VITAMIN("Vitamins"),
    OTHER("Other"),
}

/**
 * Everything a food can tell about itself. [dailyValue] is the US FDA Daily Value (adults), the reference behind the
 * "%" on American labels; [isLimit] marks the ones to stay under. Those with [off] keys are "micros": stored together
 * in one text column (see `Micros`), so a later nutrient needs no migration. Their names are the stored keys: never
 * rename them. [off] = Open Food Facts keys, best first; OFF gives every one of them in grams.
 */
enum class Nutrient(
    val label: String,
    val unit: String,
    val group: NutrientGroup,
    val dailyValue: Double? = null,
    val isLimit: Boolean = false,
    val off: List<String> = emptyList(),
) {
    KCAL("Calories", "kcal", NutrientGroup.MAIN),
    PROTEIN("Protein", "g", NutrientGroup.MAIN, 50.0),
    CARBS("Carbs", "g", NutrientGroup.MAIN, 275.0),
    FAT("Fat", "g", NutrientGroup.MAIN, 78.0),

    SUGAR("Sugars", "g", NutrientGroup.DETAIL),
    ADDED_SUGAR("Added sugars", "g", NutrientGroup.DETAIL, 50.0, true, listOf("added-sugars")),
    FIBRE("Fibre", "g", NutrientGroup.DETAIL, 28.0),
    SAT_FAT("Saturated fat", "g", NutrientGroup.DETAIL, 20.0, true),
    MONO_FAT("Monounsaturated fat", "g", NutrientGroup.DETAIL, off = listOf("monounsaturated-fat")),
    POLY_FAT("Polyunsaturated fat", "g", NutrientGroup.DETAIL, off = listOf("polyunsaturated-fat")),
    TRANS_FAT("Trans fat", "g", NutrientGroup.DETAIL, off = listOf("trans-fat")),
    CHOLESTEROL("Cholesterol", "mg", NutrientGroup.DETAIL, 300.0, true, listOf("cholesterol")),

    SODIUM("Sodium", "mg", NutrientGroup.MINERAL, 2300.0, true),
    POTASSIUM("Potassium", "mg", NutrientGroup.MINERAL, 4700.0, off = listOf("potassium")),
    CALCIUM("Calcium", "mg", NutrientGroup.MINERAL, 1300.0, off = listOf("calcium")),
    IRON("Iron", "mg", NutrientGroup.MINERAL, 18.0, off = listOf("iron")),
    MAGNESIUM("Magnesium", "mg", NutrientGroup.MINERAL, 420.0, off = listOf("magnesium")),
    PHOSPHORUS("Phosphorus", "mg", NutrientGroup.MINERAL, 1250.0, off = listOf("phosphorus")),
    ZINC("Zinc", "mg", NutrientGroup.MINERAL, 11.0, off = listOf("zinc")),
    COPPER("Copper", "mg", NutrientGroup.MINERAL, 0.9, off = listOf("copper")),
    MANGANESE("Manganese", "mg", NutrientGroup.MINERAL, 2.3, off = listOf("manganese")),
    SELENIUM("Selenium", "µg", NutrientGroup.MINERAL, 55.0, off = listOf("selenium")),
    IODINE("Iodine", "µg", NutrientGroup.MINERAL, 150.0, off = listOf("iodine")),

    VITAMIN_A("Vitamin A", "µg", NutrientGroup.VITAMIN, 900.0, off = listOf("vitamin-a")),
    VITAMIN_B1("Vitamin B1 (thiamin)", "mg", NutrientGroup.VITAMIN, 1.2, off = listOf("vitamin-b1")),
    VITAMIN_B2("Vitamin B2 (riboflavin)", "mg", NutrientGroup.VITAMIN, 1.3, off = listOf("vitamin-b2")),
    VITAMIN_B3("Vitamin B3 (niacin)", "mg", NutrientGroup.VITAMIN, 16.0, off = listOf("vitamin-pp")),
    VITAMIN_B5("Vitamin B5 (pantothenic acid)", "mg", NutrientGroup.VITAMIN, 5.0, off = listOf("pantothenic-acid")),
    VITAMIN_B6("Vitamin B6", "mg", NutrientGroup.VITAMIN, 1.7, off = listOf("vitamin-b6")),
    BIOTIN("Vitamin B7 (biotin)", "µg", NutrientGroup.VITAMIN, 30.0, off = listOf("biotin")),
    FOLATE("Vitamin B9 (folate)", "µg", NutrientGroup.VITAMIN, 400.0, off = listOf("vitamin-b9", "folates")),
    VITAMIN_B12("Vitamin B12", "µg", NutrientGroup.VITAMIN, 2.4, off = listOf("vitamin-b12")),
    VITAMIN_C("Vitamin C", "mg", NutrientGroup.VITAMIN, 90.0, off = listOf("vitamin-c")),
    VITAMIN_D("Vitamin D", "µg", NutrientGroup.VITAMIN, 20.0, off = listOf("vitamin-d")),
    VITAMIN_E("Vitamin E", "mg", NutrientGroup.VITAMIN, 15.0, off = listOf("vitamin-e")),
    VITAMIN_K("Vitamin K", "µg", NutrientGroup.VITAMIN, 120.0, off = listOf("vitamin-k")),
    CHOLINE("Choline", "mg", NutrientGroup.VITAMIN, 550.0, off = listOf("choline")),

    CAFFEINE("Caffeine", "mg", NutrientGroup.OTHER, off = listOf("caffeine")),
    ;

    /** Units of this nutrient in one gram. */
    val perGram: Double
        get() = when (unit) {
            "mg" -> 1e3
            "µg" -> 1e6
            else -> 1.0
        }

    companion object {
        val MICROS: List<Nutrient> = entries.filter { it.off.isNotEmpty() }
    }
}

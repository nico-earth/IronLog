package app.ironlog.domain.calc

import app.ironlog.domain.model.FoodUnit
import app.ironlog.domain.model.MeasureKind

/** A label serving. [unit] + [unitQty] only for household volumes ("2 tbsp"); grams / ml as the label states them. */
data class ParsedServing(
    val label: String,
    val kind: MeasureKind,
    val unit: FoodUnit? = null,
    val unitQty: Double? = null,
    val grams: Double? = null,
    val ml: Double? = null,
)

/**
 * Serving sizes as printed on labels (N13.8): "30 g", "1 scoop (31 g)", "2 tbsp (32 g)", "1 cup (240 ml)",
 * "8 fl oz (240 mL)", "1 oz (28g)", "2,5 g", "½ cup". A metric amount on the label always wins over the theoretical
 * size of the household unit (US labels round). Unreadable text keeps its label without an amount.
 */
object ServingParser {
    private val FRACTIONS = mapOf('½' to 0.5, '¼' to 0.25, '¾' to 0.75, '⅓' to 1.0 / 3, '⅔' to 2.0 / 3, '⅛' to 0.125)
    private const val NUM = """(\d+\s+\d+/\d+|\d+/\d+|\d+(?:[.,]\d+)?\s*[½¼¾⅓⅔⅛]?|[½¼¾⅓⅔⅛])"""
    private val QTY = Regex("""$NUM\s*(fl\.?\s?oz|fluid ounces?|[a-zA-Zµ]+)\.?""", RegexOption.IGNORE_CASE)

    /** "100.0g" → "100g". */
    private val TRAILING_ZEROS = Regex("""(\d)[.,]0+(?!\d)""")
    private const val US_LABEL_CUP_ML = 240.0

    private enum class Kind { G, ML, VOLUME, MASS }

    private data class Found(val kind: Kind, val qty: Double, val unit: FoodUnit)

    private fun unitOf(raw: String): Pair<Kind, FoodUnit>? = when (raw.lowercase().replace(Regex("[.\\s]"), "")) {
        "g", "gr", "gram", "grams", "gramme", "grammes", "grm" -> Kind.G to FoodUnit.G
        "kg" -> Kind.G to FoodUnit.KG
        "ml", "millilitre", "milliliter", "milliliters", "millilitres", "mlt" -> Kind.ML to FoodUnit.ML
        "l", "litre", "liter", "litres", "liters" -> Kind.ML to FoodUnit.L
        "oz", "onz", "ounce", "ounces" -> Kind.MASS to FoodUnit.OZ
        "lb", "lbs", "pound", "pounds" -> Kind.MASS to FoodUnit.LB
        "cup", "cups" -> Kind.VOLUME to FoodUnit.CUP_US
        "tbsp", "tbsps", "tbs", "tablespoon", "tablespoons" -> Kind.VOLUME to FoodUnit.TBSP_US
        "tsp", "tsps", "teaspoon", "teaspoons" -> Kind.VOLUME to FoodUnit.TSP_US
        "floz", "fluidounce", "fluidounces" -> Kind.VOLUME to FoodUnit.FLOZ_US
        else -> null
    }

    fun number(raw: String): Double? {
        val s = raw.trim()
        s.lastOrNull()?.let { last ->
            FRACTIONS[last]?.let { f -> return (s.dropLast(1).trim().replace(',', '.').toDoubleOrNull() ?: 0.0) + f }
        }
        if ('/' in s) {
            val parts = s.split(Regex("\\s+"))
            val (a, b) = parts.last().split('/').map { it.toDoubleOrNull() ?: return null }
            if (b == 0.0) return null
            return (if (parts.size > 1) parts.first().toDoubleOrNull() ?: 0.0 else 0.0) + a / b
        }
        return s.replace(',', '.').toDoubleOrNull()
    }

    fun parse(text: String): ParsedServing {
        val label = text.trim().replace(Regex("\\s+"), " ").replace(TRAILING_ZEROS, "$1")
        val found = QTY.findAll(label).mapNotNull { m ->
            val (kind, unit) = unitOf(m.groupValues[2]) ?: return@mapNotNull null
            number(m.groupValues[1])?.takeIf { it > 0 }?.let { Found(kind, it, unit) }
        }.toList()
        val grams = found.firstOrNull { it.kind == Kind.G }?.let { it.qty * it.unit.factor }
            ?: found.firstOrNull { it.kind == Kind.MASS }?.let { it.qty * it.unit.factor }
        val statedMl = found.firstOrNull { it.kind == Kind.ML }?.let { it.qty * it.unit.factor }
        val vol = found.firstOrNull { it.kind == Kind.VOLUME }
        if (vol != null) {
            // "1 cup (240 ml)": the label's own 240 ml cup, not the 236.6 ml customary one.
            val labelCup = vol.unit == FoodUnit.CUP_US && statedMl != null && statedMl == vol.qty * US_LABEL_CUP_ML
            val unit = if (labelCup) FoodUnit.CUP_US_LABEL else vol.unit
            return ParsedServing(label, MeasureKind.VOLUME, unit, vol.qty, grams, statedMl ?: (vol.qty * unit.factor))
        }
        // A bare "30 g" reads better as "1 serving (30 g)".
        val bare = found.size == 1 && QTY.matchEntire(label) != null
        return ParsedServing(
            if (bare) {
                "1 serving ($label)"
            } else {
                label.ifEmpty {
                    "1 serving"
                }
            },
            MeasureKind.COUNT,
            null,
            null,
            grams,
            statedMl
        )
    }
}

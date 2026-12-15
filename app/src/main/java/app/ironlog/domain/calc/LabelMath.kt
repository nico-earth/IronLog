package app.ironlog.domain.calc

import app.ironlog.domain.model.FoodBasis
import app.ironlog.domain.model.FoodDimension
import app.ironlog.domain.model.FoodUnit
import app.ironlog.domain.model.MeasureKind
import kotlin.math.abs

/** "Per 2 tbsp (32 g)": the amount the label's numbers are for. [metric] = the amount in brackets, in g or ml. */
data class LabelAmount(
    val qty: Double,
    val unit: FoodUnit,
    /** For a serving, scoop, bar…: its name. */
    val name: String = "serving",
    val metric: Double? = null,
    val metricIsMl: Boolean = false,
)

data class LabelResult(val basis: FoodBasis, val per100: Nutrients, val serving: ParsedServing?)

/** Turns the numbers as printed on a label into per 100 g / 100 ml, and keeps the serving as a measure (N5.1). */
object LabelMath {
    private const val PER = 100.0
    private const val US_CUP_LABEL_ML = 240.0
    private const val EPS = 1e-9

    /** Null when the amount isn't known yet: a serving or scoop needs its g or ml from the label. */
    fun toPer100(values: Nutrients, a: LabelAmount): LabelResult? {
        if (a.qty <= 0) return null
        val stated = a.metric?.takeIf { it > 0 }
        val grams = if (a.metricIsMl) null else stated
        val ml = if (a.metricIsMl) stated else null
        return when (a.unit.dimension) {
            FoodDimension.MASS -> {
                // "1 oz (28 g)": labels round, and their values are for the rounded weight.
                val g = grams ?: (a.qty * a.unit.factor)
                result(values, FoodBasis.PER_100G, g, if (abs(g - PER) < EPS) null else count("${text(a)} (${n(g)} g)", g, null, a))
            }
            FoodDimension.VOLUME -> volume(values, a, grams, ml)
            FoodDimension.MEASURE -> {
                val one = "${FoodUnits.number(1.0)} ${a.name.trim().ifEmpty { "serving" }}"
                when {
                    grams != null -> result(values, FoodBasis.PER_100G, grams, ParsedServing(one, MeasureKind.COUNT, grams = grams / a.qty))
                    ml != null -> result(values, FoodBasis.PER_100ML, ml, ParsedServing(one, MeasureKind.COUNT, ml = ml / a.qty))
                    else -> null
                }
            }
        }
    }

    private fun volume(values: Nutrients, a: LabelAmount, grams: Double?, ml: Double?): LabelResult {
        val labelCup = a.unit == FoodUnit.CUP_US && ml != null && abs(ml - a.qty * US_CUP_LABEL_ML) < EPS
        val unit = if (labelCup) FoodUnit.CUP_US_LABEL else a.unit
        val volume = ml ?: (a.qty * unit.factor)
        // With a weight it's a solid ("2 tbsp (32 g)"), and the pair gives its density.
        if (grams != null) {
            val s = ParsedServing("${text(a)} (${n(grams)} g)", MeasureKind.VOLUME, unit, a.qty, grams, volume)
            return result(values, FoodBasis.PER_100G, grams, s)
        }
        val s = ParsedServing(if (ml != null) "${text(a)} (${n(volume)} ml)" else text(a), MeasureKind.VOLUME, unit, a.qty, null, volume)
        return result(values, FoodBasis.PER_100ML, volume, if (a.unit == FoodUnit.ML && abs(volume - PER) < EPS) null else s)
    }

    private fun count(label: String, g: Double?, ml: Double?, a: LabelAmount) =
        ParsedServing(if (a.unit == FoodUnit.G) "1 serving (${n(g ?: 0.0)} g)" else label, MeasureKind.COUNT, grams = g, ml = ml)

    private fun result(v: Nutrients, basis: FoodBasis, amount: Double, s: ParsedServing?) = LabelResult(basis, v * (PER / amount), s)

    private fun text(a: LabelAmount) = "${n(a.qty)} ${a.unit.short}"

    private fun n(v: Double) = FoodUnits.number(v)
}

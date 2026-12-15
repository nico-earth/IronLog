package app.ironlog.domain.calc

import app.ironlog.domain.model.EnergyUnit
import app.ironlog.domain.model.FoodBasis
import app.ironlog.domain.model.FoodDimension
import app.ironlog.domain.model.FoodUnit
import app.ironlog.domain.model.MeasureKind
import app.ironlog.domain.model.MeasureSource
import app.ironlog.domain.model.MeasureSystem
import app.ironlog.domain.model.Nutrient
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** Energy, macros and the optional extras of some amount of food. Grams, kcal. */
data class Nutrients(
    val kcal: Double = 0.0,
    val proteinG: Double = 0.0,
    val carbsG: Double = 0.0,
    val fatG: Double = 0.0,
    val fibreG: Double? = null,
    val sugarG: Double? = null,
    val satFatG: Double? = null,
    val saltG: Double? = null,
    /** Vitamins, minerals and other details, each in its own unit; absent = not stated. */
    val micros: Map<Nutrient, Double> = emptyMap(),
) {
    operator fun times(k: Double) = Nutrients(
        kcal * k,
        proteinG * k,
        carbsG * k,
        fatG * k,
        fibreG?.times(k),
        sugarG?.times(k),
        satFatG?.times(k),
        saltG?.times(k),
        micros.mapValues { it.value * k },
    )

    operator fun plus(o: Nutrients) = Nutrients(
        kcal + o.kcal,
        proteinG + o.proteinG,
        carbsG + o.carbsG,
        fatG + o.fatG,
        add(fibreG, o.fibreG),
        add(sugarG, o.sugarG),
        add(satFatG, o.satFatG),
        add(saltG, o.saltG),
        (micros.keys + o.micros.keys).associateWith { (micros[it] ?: 0.0) + (o.micros[it] ?: 0.0) },
    )

    private fun add(a: Double?, b: Double?): Double? = if (a == null && b == null) null else (a ?: 0.0) + (b ?: 0.0)
}

/** A food-specific measure: "1 scoop = 31 g", "1 cup, cooked = 158 g" (VOLUME: also gives the density). */
data class MeasureInfo(
    val id: Long,
    val label: String,
    val kind: MeasureKind = MeasureKind.COUNT,
    val unit: FoodUnit? = null,
    val unitQty: Double? = null,
    val grams: Double? = null,
    val ml: Double? = null,
    val isDefault: Boolean = false,
    val source: MeasureSource = MeasureSource.USER,
)

/** What the amount math needs to know about a food. */
data class FoodSpec(
    val basis: FoodBasis,
    val per100: Nutrients,
    val densityGPerMl: Double? = null,
    val measures: List<MeasureInfo> = emptyList(),
)

/** Canonical amount of an entry. [note] says how a volume ↔ weight conversion was made. */
data class ResolvedAmount(val grams: Double?, val ml: Double?, val note: String? = null)

/** An amount as typed: 1 CUP_US, 0.5 LB, 1.5 × measure 12. */
data class TypedAmount(val qty: Double, val unit: FoodUnit, val measureId: Long? = null)

/**
 * Food amounts (MEAL-LOGGER-SPEC N13). Mass ↔ mass and volume ↔ volume are exact. Volume ↔ mass needs the food's
 * density; when nothing gives one, [resolve] returns null and the UI asks once. Never assumes 1 g = 1 ml.
 */
object FoodUnits {
    private const val PER = 100.0

    private data class Density(val gPerMl: Double, val note: String)

    private fun rank(s: MeasureSource) = when (s) {
        MeasureSource.USER -> 0
        MeasureSource.LABEL -> 1
        MeasureSource.OFF -> 2
        MeasureSource.RECIPE_PORTION -> 3
        MeasureSource.SEED -> 4
    }

    private fun origin(s: MeasureSource) = when (s) {
        MeasureSource.USER -> "your measure"
        MeasureSource.LABEL, MeasureSource.OFF -> "label"
        MeasureSource.SEED -> "USDA"
        MeasureSource.RECIPE_PORTION -> "recipe"
    }

    private fun noteOf(m: MeasureInfo) = "${m.label.withOne()} = ${number(m.grams ?: 0.0)} g (${origin(m.source)})"

    /** Volume measures that know their weight, best source first; [prefer] = the unit being converted. */
    private fun volumeMeasures(food: FoodSpec, prefer: FoodUnit?): List<MeasureInfo> =
        food.measures.filter { it.kind == MeasureKind.VOLUME && (it.grams ?: 0.0) > 0 && (it.ml ?: 0.0) > 0 }
            .sortedWith(compareBy({ rank(it.source) }, { if (it.unit == prefer) 0 else 1 }, { it.label.length }, { it.id }))

    private fun density(food: FoodSpec, unit: FoodUnit?): Density? {
        volumeMeasures(food, unit).firstOrNull()?.let { return Density(it.grams!! / it.ml!!, noteOf(it)) }
        food.densityGPerMl?.takeIf { it > 0 }?.let { d ->
            return Density(d, if (d == 1.0) "approx. 1 g = 1 ml" else "1 ml = ${number(d)} g")
        }
        return food.measures.firstOrNull { (it.grams ?: 0.0) > 0 && (it.ml ?: 0.0) > 0 }
            ?.let { Density(it.grams!! / it.ml!!, noteOf(it)) }
    }

    /** Canonical amount for the food's basis, or null when the weight of this measure / volume isn't known yet. */
    fun resolve(food: FoodSpec, a: TypedAmount): ResolvedAmount? {
        val byMass = food.basis == FoodBasis.PER_100G
        return when (a.unit.dimension) {
            FoodDimension.MASS -> {
                val g = a.qty * a.unit.factor
                if (byMass) ResolvedAmount(g, null) else density(food, null)?.let { ResolvedAmount(g, g / it.gPerMl, it.note) }
            }
            FoodDimension.VOLUME -> {
                val ml = a.qty * a.unit.factor
                if (!byMass) return ResolvedAmount(null, ml)
                // "1 cup = 158 g" applied to cups is exactly 158 g, without going through ml.
                val same = volumeMeasures(food, a.unit).firstOrNull()?.takeIf { it.unit == a.unit && (it.unitQty ?: 0.0) > 0 }
                if (same != null) return ResolvedAmount(a.qty / same.unitQty!! * same.grams!!, ml, noteOf(same))
                density(food, a.unit)?.let { ResolvedAmount(ml * it.gPerMl, ml, it.note) }
            }
            FoodDimension.MEASURE -> {
                val m = food.measures.firstOrNull { it.id == a.measureId } ?: return null
                val g = m.grams?.times(a.qty)
                val ml = m.ml?.times(a.qty)
                val note = if (m.kind == MeasureKind.VOLUME && m.grams != null) noteOf(m) else null
                when {
                    byMass && g != null -> ResolvedAmount(g, ml, note)
                    !byMass && ml != null -> ResolvedAmount(g, ml, note)
                    byMass -> ml?.let { v -> density(food, null)?.let { ResolvedAmount(v * it.gPerMl, v, it.note) } }
                    else -> g?.let { v -> density(food, null)?.let { ResolvedAmount(v, v / it.gPerMl, it.note) } }
                }
            }
        }
    }

    fun nutrients(food: FoodSpec, r: ResolvedAmount): Nutrients {
        val amount = if (food.basis == FoodBasis.PER_100G) r.grams else r.ml
        return food.per100 * ((amount ?: 0.0) / PER)
    }

    fun nutrients(food: FoodSpec, a: TypedAmount): Nutrients? = resolve(food, a)?.let { nutrients(food, it) }

    /** The same amount of food in another unit (100 g → 3.53 oz); null when there is no conversion yet. */
    fun convert(food: FoodSpec, a: TypedAmount, to: FoodUnit, measureId: Long? = null): Double? {
        if (a.unit == to && a.measureId == measureId) return a.qty
        if (a.unit.dimension == to.dimension && to.dimension != FoodDimension.MEASURE) return a.qty * a.unit.factor / to.factor
        val from = resolve(food, a) ?: return null
        val one = resolve(food, TypedAmount(1.0, to, measureId)) ?: return null
        val (x, y) = if (food.basis == FoodBasis.PER_100G) from.grams to one.grams else from.ml to one.ml
        return if (x == null || y == null || y <= 0) null else x / y
    }

    // --- Text ---

    /** "cup" in the preferred system, "cup (imp)" otherwise. Spoons are metric for imperial users too (N13.1). */
    fun label(u: FoodUnit, preferred: MeasureSystem): String {
        val s = u.system ?: return u.short
        if (u == FoodUnit.CUP_US_LABEL) return "cup (US label)"
        val spoon = u == FoodUnit.TSP_METRIC || u == FoodUnit.TBSP_METRIC
        if (s == preferred || (spoon && preferred == MeasureSystem.IMPERIAL)) return u.short
        return u.short + when (s) {
            MeasureSystem.METRIC -> " (metric)"
            MeasureSystem.US -> " (US)"
            MeasureSystem.IMPERIAL -> " (imp)"
        }
    }

    /** "0.5 lb", "1 cup", "1½ scoop"-style text exactly as typed, never converted. */
    fun amountText(a: TypedAmount, measureLabel: String?, preferred: MeasureSystem): String {
        if (a.unit != FoodUnit.MEASURE) return "${number(a.qty)} ${label(a.unit, preferred)}"
        val l = measureLabel ?: "serving"
        val bare = l.withoutOne()
        // "0.5 cup" or "2 cookies" keep their own number: 2 × 0.5 cup.
        return if (bare.firstOrNull()?.isDigit() == true) "${number(a.qty)} × $bare" else "${number(a.qty)} ${plural(bare, a.qty)}"
    }

    /** Only for the words the app writes itself; a label's own text stays as printed. */
    private fun plural(label: String, qty: Double) = if (qty > 1 && (label == "portion" || label == "serving")) "${label}s" else label

    private fun String.withoutOne() = trim().removePrefix("1 ").trim()

    private fun String.withOne() = trim().let { if (it.firstOrNull()?.isDigit() == true) it else "1 $it" }

    private const val EPS = 2e-3
    private val THIRDS = mapOf(1 to "⅓", 2 to "⅔")

    /** Up to 2 decimals; thirds as typed with the fraction keys ("1⅓"). */
    fun number(v: Double): String {
        val whole = floor(v)
        val third = ((v - whole) * 3)
        if (abs(third - third.roundToInt()) < EPS / 10) {
            THIRDS[third.roundToInt()]?.let { return if (whole == 0.0) it else "${whole.toLong()}$it" }
        }
        return BigDecimal(v).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    }

    /** Keypad text → quantity. ".333" / ".667" come from the ⅓ ⅔ keys and mean exactly that. */
    fun parseQty(text: String): Double? {
        val v = text.toDoubleOrNull() ?: return null
        return when {
            text.endsWith(".333") -> floor(v) + 1.0 / 3
            text.endsWith(".667") -> floor(v) + 2.0 / 3
            else -> v
        }
    }

    /** Text for the keypad from a stored quantity (inverse of [parseQty]). */
    fun qtyText(v: Double): String {
        val frac = v - floor(v)
        return when {
            abs(frac - 1.0 / 3) < EPS / 10 -> "${floor(v).toLong()}.333"
            abs(frac - 2.0 / 3) < EPS / 10 -> "${floor(v).toLong()}.667"
            else -> BigDecimal(v).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        }
    }

    const val KJ_PER_KCAL = 4.184

    fun energy(kcal: Double, unit: EnergyUnit): Int = (if (unit == EnergyUnit.KCAL) kcal else kcal * KJ_PER_KCAL).roundToInt()

    // --- Unit picker order (N13.5) ---

    fun common(system: MeasureSystem): List<FoodUnit> = when (system) {
        MeasureSystem.METRIC -> listOf(FoodUnit.G, FoodUnit.ML, FoodUnit.TBSP_METRIC, FoodUnit.TSP_METRIC, FoodUnit.CUP_METRIC)
        MeasureSystem.US ->
            listOf(FoodUnit.G, FoodUnit.OZ, FoodUnit.LB, FoodUnit.CUP_US, FoodUnit.TBSP_US, FoodUnit.TSP_US, FoodUnit.FLOZ_US, FoodUnit.ML)
        MeasureSystem.IMPERIAL ->
            listOf(
                FoodUnit.G,
                FoodUnit.OZ,
                FoodUnit.LB,
                FoodUnit.ML,
                FoodUnit.FLOZ_IMP,
                FoodUnit.PINT_IMP,
                FoodUnit.TBSP_METRIC,
                FoodUnit.TSP_METRIC,
            )
    }

    /** Every standard unit, grouped for "More units". */
    fun grouped(): List<Pair<String, List<FoodUnit>>> {
        val all = FoodUnit.entries.filter { it.dimension != FoodDimension.MEASURE }
        return listOf(
            "Metric" to (listOf(FoodUnit.G, FoodUnit.KG, FoodUnit.ML, FoodUnit.L) + all.filter { it.system == MeasureSystem.METRIC }),
            "US" to (listOf(FoodUnit.OZ, FoodUnit.LB) + all.filter { it.system == MeasureSystem.US }),
            "Imperial" to all.filter { it.system == MeasureSystem.IMPERIAL },
        )
    }

    /** Last-used unit, the food's measures (default first), then the preferred system's units. */
    fun chips(food: FoodSpec, last: TypedAmount?, system: MeasureSystem): List<TypedAmount> {
        val measures = food.measures.filter { !it.isPlainUnit() }.sortedByDescending { it.isDefault }
            .map { TypedAmount(1.0, FoodUnit.MEASURE, it.id) }
        val ids = food.measures.map { it.id }.toSet()
        val first = last?.takeIf { it.unit != FoodUnit.MEASURE || it.measureId in ids }?.copy(qty = 1.0)
        return (listOfNotNull(first) + measures + common(system).map { TypedAmount(1.0, it) }).distinctBy { it.unit to it.measureId }
    }

    /** "1 cup" adds nothing over the cup unit itself, so it gets no chip of its own. */
    private fun MeasureInfo.isPlainUnit(): Boolean =
        kind == MeasureKind.VOLUME && unit != null && unitQty == 1.0 && label.withoutOne().equals(unit.short, ignoreCase = true)

    /** First-time amount: the default serving, else 100 g / 100 ml. */
    fun defaultAmount(food: FoodSpec): TypedAmount {
        val m = food.measures.firstOrNull { it.isDefault && resolve(food, TypedAmount(1.0, FoodUnit.MEASURE, it.id)) != null }
        return when {
            m != null -> TypedAmount(1.0, FoodUnit.MEASURE, m.id)
            food.basis == FoodBasis.PER_100ML -> TypedAmount(PER, FoodUnit.ML)
            else -> TypedAmount(PER, FoodUnit.G)
        }
    }
}

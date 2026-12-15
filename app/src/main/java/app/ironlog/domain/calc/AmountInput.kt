package app.ironlog.domain.calc

import app.ironlog.domain.model.FoodUnit
import kotlin.math.floor

/**
 * What the amount sheet edits (N4, N13.5). [anchor] is the last amount typed: every unit change converts from it, so
 * going g → oz → cup → g comes back to exactly the same grams.
 */
data class AmountInput(
    val food: FoodSpec,
    val text: String,
    /** Exact quantity behind [text] (3.527… shown as 3.53); null = nothing typed. */
    val qty: Double?,
    val unit: FoodUnit,
    val measureId: Long? = null,
    val anchor: TypedAmount? = null,
    /** The next digit replaces the shown value. */
    val fresh: Boolean = true,
) {
    val amount: TypedAmount? get() = qty?.takeIf { it > 0 }?.let { TypedAmount(it, unit, measureId) }

    val nutrients: Nutrients? get() = amount?.let { FoodUnits.nutrients(food, it) }

    /** The weight of this unit isn't known for this food yet: ask once (N13.4 step 6). */
    val needsWeight: Boolean get() = FoodUnits.resolve(food, TypedAmount(1.0, unit, measureId)) == null

    private fun typed(t: String): AmountInput {
        val q = FoodUnits.parseQty(t)
        return copy(text = t, qty = q, anchor = q?.let { TypedAmount(it, unit, measureId) }, fresh = false)
    }

    fun digit(key: Char): AmountInput = typed(AmountText.type(text, key, fresh))

    fun backspace(): AmountInput = typed(if (fresh) "" else text.dropLast(1))

    fun fraction(f: Double): AmountInput = typed(AmountText.fraction(text, f, fresh))

    fun set(q: Double): AmountInput = typed(FoodUnits.qtyText(q)).copy(qty = q, anchor = TypedAmount(q, unit, measureId), fresh = true)

    /** Keeps the same amount of food in the new unit; with nothing typed it only sets the unit. */
    fun pickUnit(u: FoodUnit, measure: Long? = null): AmountInput {
        val next = copy(unit = u, measureId = measure, fresh = true)
        val from = anchor ?: return next
        val q = FoodUnits.convert(food, from, u, measure) ?: return next.copy(text = "", qty = null)
        return next.copy(text = FoodUnits.qtyText(q), qty = q)
    }

    /** The food got a new measure: redo the conversion that was waiting for it. */
    fun withFood(f: FoodSpec): AmountInput = copy(food = f).let { if (it.qty == null) it.pickUnit(unit, measureId) else it }

    companion object {
        fun of(food: FoodSpec, a: TypedAmount) =
            AmountInput(food, FoodUnits.qtyText(a.qty), a.qty, a.unit, a.measureId, anchor = a)
    }
}

/** Typing rules of the food number pads. */
object AmountText {
    private const val MAX_LEN = 7

    fun type(text: String, key: Char, fresh: Boolean): String {
        val base = if (fresh) "" else text
        return when {
            key == '.' && '.' in base -> base
            key == '.' && base.isEmpty() -> "0."
            base.length >= MAX_LEN -> base
            base == "0" && key != '.' -> key.toString()
            else -> base + key
        }
    }

    /** "1" then ¼ = 1.25; ⅓ is kept exact by [FoodUnits.parseQty]. */
    fun fraction(text: String, f: Double, fresh: Boolean): String {
        val whole = if (fresh) 0.0 else floor(FoodUnits.parseQty(text) ?: 0.0)
        return FoodUnits.qtyText(whole + f)
    }
}

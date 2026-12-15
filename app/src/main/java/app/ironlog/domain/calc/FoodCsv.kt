package app.ironlog.domain.calc

import app.ironlog.domain.calc.CsvExport.num
import app.ironlog.domain.calc.CsvExport.row
import app.ironlog.domain.model.Nutrient

/** Meal logger sheets of the CSV export (MEAL-LOGGER-SPEC N9.4). Quantities as typed, plus grams / ml. */
object FoodCsv {
    const val LOG = "food_log.csv"
    const val FOODS = "foods.csv"

    data class Log(
        val date: String,
        val slot: String,
        val slotOrder: Int,
        val order: Int,
        val food: String,
        val brand: String?,
        val qty: Double,
        val unit: String,
        val grams: Double?,
        val ml: Double?,
        val values: Nutrients,
        val method: String,
    )

    data class Food(
        val name: String,
        val brand: String?,
        val type: String,
        val barcode: String?,
        val per: String,
        val values: Nutrients,
    )

    /** "calcium_mg", "vitamin_d_ug"… after the columns that were there before, so older spreadsheets keep working. */
    private val MICRO_COLUMNS =
        Nutrient.MICROS.map { "${it.name.lowercase()}_${it.unit.replace('µ', 'u')}" }.toTypedArray()

    private fun micros(v: Nutrients) = Nutrient.MICROS.map { num(v.micros[it]) }.toTypedArray()

    fun logs(logs: List<Log>, out: Appendable) {
        out.row(
            "date", "slot", "food", "brand", "quantity", "unit", "grams", "ml", "kcal", "protein_g", "carbs_g", "fat_g",
            "fibre_g", "method", "sugar_g", "sat_fat_g", "salt_g", *MICRO_COLUMNS,
        )
        for (l in logs.sortedWith(compareBy({ it.date }, { it.slotOrder }, { it.order }))) {
            val v = l.values
            out.row(
                l.date, l.slot, l.food, l.brand, num(l.qty), l.unit, num(l.grams), num(l.ml), num(v.kcal), num(v.proteinG), num(v.carbsG),
                num(v.fatG), num(v.fibreG), l.method, num(v.sugarG), num(v.satFatG), num(v.saltG), *micros(v),
            )
        }
    }

    fun foods(foods: List<Food>, out: Appendable) {
        out.row(
            "name", "brand", "type", "barcode", "per", "kcal", "protein_g", "carbs_g", "fat_g", "fibre_g", "sugar_g", "sat_fat_g", "salt_g",
            *MICRO_COLUMNS,
        )
        for (f in foods.sortedBy { it.name.lowercase() }) {
            val v = f.values
            out.row(
                f.name, f.brand, f.type, f.barcode, f.per, num(v.kcal), num(v.proteinG), num(v.carbsG), num(v.fatG), num(v.fibreG),
                num(v.sugarG), num(v.satFatG), num(v.saltG), *micros(v),
            )
        }
    }
}

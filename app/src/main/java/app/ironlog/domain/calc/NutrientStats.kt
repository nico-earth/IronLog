package app.ironlog.domain.calc

import app.ironlog.domain.model.Nutrient
import java.time.LocalDate
import kotlin.math.floor

/** Text form of the vitamins, minerals and other details of a food or diary entry: "CALCIUM=125.0;IRON=2.1". */
object Micros {
    private val byName = Nutrient.MICROS.associateBy { it.name }

    /** Null when nothing is known. */
    fun encode(m: Map<Nutrient, Double>): String? =
        m.entries.sortedBy { it.key.ordinal }.joinToString(";") { "${it.key.name}=${it.value}" }.ifEmpty { null }

    /** Skips what it doesn't know, so data from a newer version still reads. */
    fun decode(text: String?): Map<Nutrient, Double> {
        if (text.isNullOrEmpty()) return emptyMap()
        return buildMap {
            for (part in text.split(';')) {
                val k = byName[part.substringBefore('=')] ?: continue
                part.substringAfter('=', "").toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }?.let { put(k, it) }
            }
        }
    }
}

const val SALT_PER_SODIUM = 2.5
private const val MG_PER_G = 1000

fun Nutrients.sodiumMg(): Double? = saltG?.let { it / SALT_PER_SODIUM * MG_PER_G }

fun saltFromSodiumMg(mg: Double): Double = mg * SALT_PER_SODIUM / MG_PER_G

/** Null = this food or entry doesn't say. */
operator fun Nutrients.get(n: Nutrient): Double? = when (n) {
    Nutrient.KCAL -> kcal
    Nutrient.PROTEIN -> proteinG
    Nutrient.CARBS -> carbsG
    Nutrient.FAT -> fatG
    Nutrient.SUGAR -> sugarG
    Nutrient.FIBRE -> fibreG
    Nutrient.SAT_FAT -> satFatG
    Nutrient.SODIUM -> sodiumMg()
    else -> micros[n]
}

/** Share of the calories from each macro, in whole percents that add up to 100. */
data class MacroSplit(val protein: Int, val carbs: Int, val fat: Int) {
    val parts: List<Int> get() = listOf(protein, carbs, fat)

    companion object {
        private const val KCAL_PROTEIN = 4.0
        private const val KCAL_CARB = 4.0
        private const val KCAL_FAT = 9.0
        private const val ALL = 100

        /** Null when there are no macros (black coffee, a quick add with calories only). */
        fun of(n: Nutrients): MacroSplit? {
            val kcal = listOf(n.proteinG * KCAL_PROTEIN, n.carbsG * KCAL_CARB, n.fatG * KCAL_FAT)
            val sum = kcal.sum()
            if (sum <= 0) return null
            val exact = kcal.map { it * ALL / sum }
            val whole = exact.map { floor(it).toInt() }.toMutableList()
            // Largest remainder: 33.4 + 33.3 + 33.3 shows 34 + 33 + 33, never 99.
            exact.indices.sortedByDescending { exact[it] - whole[it] }.take(ALL - whole.sum()).forEach { whole[it]++ }
            return MacroSplit(whole[0], whole[1], whole[2])
        }
    }
}

/** Total of one nutrient. [coverage] = share (0..1) of the calories whose foods state it; below 1 the total is "at least". */
data class NutrientTotal(val value: Double, val coverage: Double) {
    val isPartial: Boolean get() = coverage < ENOUGH

    private companion object {
        /** A little oil or spice without data doesn't make a day "incomplete". */
        const val ENOUGH = 0.95
    }
}

data class NutrientDay(val date: LocalDate, val total: NutrientTotal?)

/** A nutrient over a period. [days] has one item per calendar day, null where nothing is known. */
data class NutrientTrend(val days: List<NutrientDay>, val average: Double?, val averagedDays: Int, val coverage: Double)

object NutrientStats {
    /** Null when no entry states it. */
    fun total(entries: List<Nutrients>, n: Nutrient): NutrientTotal? {
        val known = entries.filter { it[n] != null }
        if (known.isEmpty()) return null
        val kcal = entries.sumOf { it.kcal }
        return NutrientTotal(known.sumOf { it[n] ?: 0.0 }, if (kcal > 0) known.sumOf { it.kcal } / kcal else 1.0)
    }

    /**
     * [from]..[today]. The average counts days with food logged, and leaves today out (it isn't over yet) unless today
     * is all there is.
     */
    fun trend(byDay: Map<LocalDate, List<Nutrients>>, n: Nutrient, from: LocalDate, today: LocalDate): NutrientTrend {
        val days = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(today) }
            .map { d -> NutrientDay(d, byDay[d]?.let { total(it, n) }) }.toList()
        val known = days.filter { it.total != null }
        val counted = known.filter { it.date != today }.ifEmpty { known }
        val totals = counted.mapNotNull { it.total }
        return NutrientTrend(
            days,
            if (totals.isEmpty()) null else totals.sumOf { it.value } / totals.size,
            totals.size,
            if (totals.isEmpty()) 0.0 else totals.sumOf { it.coverage } / totals.size,
        )
    }
}

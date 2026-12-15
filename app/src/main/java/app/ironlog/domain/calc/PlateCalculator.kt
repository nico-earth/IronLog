package app.ironlog.domain.calc

import kotlin.math.roundToLong

/** A plate size available in [pairs] pairs, in its nominal unit (45 lb stays exactly 45 lb). */
data class PlateSpec(val weight: Double, val pairs: Int)

/** Plates on ONE side of the bar, heaviest first, and the resulting total bar weight. */
data class PlateLoad(val perSide: List<Double>, val total: Double)

data class PlateResult(
    val target: Double,
    val bar: Double,
    /** Exact loading for [target], or null when it can't be loaded with the inventory. */
    val exact: PlateLoad?,
    /** Nearest loadable total below the target (only when not exact). */
    val lower: PlateLoad?,
    /** Nearest loadable total above the target (only when not exact). */
    val higher: PlateLoad?,
)

/**
 * Plate calculator (SPEC F11.1). Everything is computed in the plates' nominal unit using integer
 * milli-units, so there is no float drift: 225 lb on a 45 lb bar is exactly 45 + 45 per side.
 *
 * Loading prefers the largest plates first (what a lifter does), but checks feasibility so a limited
 * inventory never yields a wrong answer when another combination works.
 */
object PlateCalculator {

    fun calculate(target: Double, bar: Double, plates: List<PlateSpec>): PlateResult {
        val table = PlateTable(plates)
        val barM = toMilli(bar)
        val targetM = toMilli(target)
        val diff = targetM - barM
        val exact = if (diff >= 0 && diff % 2 == 0L) table.load(diff / 2, barM) else null
        if (exact != null) return PlateResult(target, bar, exact, null, null)

        val lowerUnits = (table.units downTo 0).firstOrNull { u -> barM + 2 * u * table.step < targetM && table.canMake(u) }
        val higherUnits = (0..table.units).firstOrNull { u -> barM + 2 * u * table.step > targetM && table.canMake(u) }
        return PlateResult(
            target = target,
            bar = bar,
            exact = null,
            lower = lowerUnits?.let { table.load(it * table.step, barM) },
            higher = higherUnits?.let { table.load(it * table.step, barM) },
        )
    }

    internal fun toMilli(v: Double): Long = (v * 1000).roundToLong()

    internal fun fromMilli(v: Long): Double = v / 1000.0

    /** Bounded subset-sum table over per-side loads, in units of the plates' gcd. */
    private class PlateTable(plates: List<PlateSpec>) {
        /** (plate weight in milli-units, pairs), heaviest first. */
        private val sizes: List<Pair<Long, Int>> = plates.filter { it.pairs > 0 && it.weight > 0 }
            .groupBy { toMilli(it.weight) }
            .map { (w, list) -> w to list.sumOf { it.pairs } }
            .sortedByDescending { it.first }

        val step: Long = sizes.fold(0L) { acc, (w, _) -> gcd(acc, w) }.takeIf { it > 0 } ?: 1L
        val units: Int = (sizes.sumOf { (w, n) -> w * n } / step).toInt()

        /** reachable[i][u]: u*step per side can be made with plate sizes i..end. */
        private val reachable: Array<BooleanArray> = Array(sizes.size + 1) { BooleanArray(units + 1) }.also { table ->
            table[sizes.size][0] = true
            for (i in sizes.indices.reversed()) {
                val wu = (sizes[i].first / step).toInt()
                val n = sizes[i].second
                for (u in 0..units) {
                    table[i][u] = (0..minOf(n, u / wu)).any { k -> table[i + 1][u - k * wu] }
                }
            }
        }

        fun canMake(u: Int): Boolean = reachable[0][u]

        /** Heaviest-first loading for [perSideM] milli-units per side, or null if impossible. */
        fun load(perSideM: Long, barM: Long): PlateLoad? {
            if (perSideM < 0 || perSideM % step != 0L) return null
            var u = (perSideM / step).toInt()
            if (u > units || !reachable[0][u]) return null
            val result = mutableListOf<Double>()
            for (i in sizes.indices) {
                val (w, n) = sizes[i]
                val wu = (w / step).toInt()
                var k = minOf(n, u / wu)
                while (k > 0 && !reachable[i + 1][u - k * wu]) k--
                repeat(k) { result += fromMilli(w) }
                u -= k * wu
            }
            return PlateLoad(result, fromMilli(barM + 2 * perSideM))
        }

        private tailrec fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)
    }
}

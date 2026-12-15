package app.ironlog.domain.calc.ocr

import app.ironlog.domain.calc.LabelAmount
import app.ironlog.domain.calc.ServingParser
import app.ironlog.domain.calc.ocr.LabelNames.Row
import app.ironlog.domain.model.FoodUnit
import app.ironlog.domain.model.Nutrient
import kotlin.math.abs
import kotlin.math.hypot

/**
 * What a photo of a nutrition label says. [values] are as printed, for [per] (null when the label's amount couldn't be read),
 * in each nutrient's own unit; salt is turned into sodium. [doubtful] = read, but worth a second look.
 */
data class LabelScan(
    val values: Map<Nutrient, Double>,
    val per: LabelAmount?,
    val doubtful: Set<Nutrient> = emptySet(),
    /** [per] isn't on the photo: 100 g is just what European labels are nearly always for. */
    val perGuessed: Boolean = false,
) {
    /** Enough to be worth showing: the energy or two of the three macros. */
    val useful: Boolean get() = Nutrient.KCAL in values || MACROS.count { it in values } >= 2

    val missing: Set<Nutrient> get() = (MACROS + Nutrient.KCAL).filterTo(mutableSetOf()) { it !in values }

    /** The calories the macros add up to are far from the printed ones, so one of them is probably misread. */
    val adds: Boolean
        get() {
            val kcal = values[Nutrient.KCAL] ?: return true
            if (MACROS.any { it !in values }) return true
            return LabelReader.energyGap(kcal, values) <= 1.0
        }

    companion object {
        val MACROS = listOf(Nutrient.PROTEIN, Nutrient.CARBS, Nutrient.FAT)
    }
}

/** Turns the text found on a nutrition label into numbers: US "Nutrition Facts" and European per 100 g tables. */
object LabelReader {
    private const val KJ_PER_KCAL = 4.184
    private const val SALT_PER_SODIUM = 2.5
    private const val MG = 1000.0

    private data class Amount(val value: Double, val unit: String, val x: Double, val y: Double)

    /** A piece of text in straightened coordinates. */
    private data class Cell(
        val text: String,
        val x: Double,
        val y: Double,
        val left: Double,
        val right: Double,
        val h: Double,
        val slope: Double
    )

    /** Read as a table and as a running sentence (small packs); the one that makes more sense wins. */
    fun read(lines: List<OcrLine>): LabelScan {
        val cells = straighten(lines)
        val text = inOrder(cells)
        val table = table(cells)
        val sentence = sentence(text)
        val best = if (sense(sentence) > sense(table)) sentence else table
        val per = best.per ?: table.per ?: sentence.per
        val european = Regex("""kj|kcal|valeurs? nutri|glucides""").containsMatchIn(LabelNames.plain(text))
        val guess = per == null && european && best.useful
        // What one way missed, the other may have.
        val other = if (best === sentence) table else sentence
        val extra = other.values.filterKeys { it !in best.values }
        val merged = best.copy(values = best.values + extra, doubtful = best.doubtful + other.doubtful.filter { it in extra })
        return possible(merged.copy(per = per ?: if (guess) LabelAmount(HUNDRED_G, FoodUnit.G) else null, perGuessed = guess))
    }

    /** Leaves out what can't be true (more fat than food, more calories than pure fat): an empty field beats a wrong one. */
    internal fun possible(s: LabelScan): LabelScan {
        val grams = s.per?.let { if (it.unit == FoodUnit.G || it.unit == FoodUnit.ML) it.qty else it.metric } ?: return s
        return s.copy(
            values = s.values.filter { (n, v) ->
                when {
                    n == Nutrient.KCAL -> v <= grams * MAX_KCAL_PER_G + MIN_GAP
                    else -> v / n.perGram <= grams + 1
                }
            },
        )
    }

    /** How complete and consistent a reading is; higher is better. */
    internal fun sense(s: LabelScan): Double =
        (LabelScan.MACROS + Nutrient.KCAL).count { it in s.values } * 2.0 + (if (s.missing.isEmpty() && s.adds) 3.0 else 0.0) +
            s.values.size * SMALL - s.doubtful.size * SMALL * 2 + (if (s.per != null && !s.perGuessed) 1.0 else 0.0)

    /** All the text as one reads it: line by line, left to right. */
    private fun inOrder(cells: List<Cell>): String {
        val left = cells.sortedBy { it.x }.toMutableList()
        val lines = mutableListOf<Pair<Double, String>>()
        while (left.isNotEmpty()) {
            val first = left.first()
            val line = listOf(first) + toTheRight(first, left, stopAtNames = false)
            left.removeAll { c -> line.any { it.x == c.x && it.y == c.y } }
            lines += first.y to line.joinToString(" ") { it.text }
        }
        return lines.sortedBy { it.first }.joinToString(" ") { it.second }
    }

    private fun sentence(text: String): LabelScan {
        val t = LabelNames.plain(tidy(text))
        val rows = mutableMapOf<Row, Amount>()
        val mentions = LabelNames.mentions(t)
        mentions.forEachIndexed { i, m ->
            val rest = t.substring(m.end, mentions.getOrNull(i + 1)?.start ?: t.length).take(MAX_REST)
            val after = AMOUNT.findAll(rest).map { amount(it) }.filterNotNull().filter { it.unit != "%" }.toList()
            val before = AMOUNT.findAll(t.substring((m.start - MAX_BEFORE).coerceAtLeast(0), m.start)).lastOrNull()?.let(::amount)
            val a = when (m.row) {
                Row.Energy -> after.firstOrNull { it.unit == "kcal" } ?: after.firstOrNull { it.unit == "kj" }?.let {
                    Amount(it.value / KJ_PER_KCAL, "kcal", 0.0, 0.0)
                } ?: after.firstOrNull()
                // "Incl. 9g Added Sugars"
                Row.Of(Nutrient.ADDED_SUGAR) -> before
                else -> after.firstOrNull { it.unit != "kcal" && it.unit != "kj" }
            }
            if (a != null && m.row !in rows) rows[m.row] = a
        }
        val kcal =
            rows[Row.Energy]?.value
                ?: Regex("""(\d+(?:[.,]\d+)?)\s?kcal""").find(t)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
        val per = HUNDRED.find(t)?.let { hundredAmount(it.value) }
            ?: Regex("""ser\w{0,5}\.?\s*size\s*:?|portion\s*:|(?:per|par|pour|amount per) (?:serving|portion)\s*:?""").findAll(t)
                .firstNotNullOfOrNull { size(t.substring(it.range.last + 1).take(MAX_REST)) }
        return scan(rows.mapValues { it.value }, kcal, per)
    }

    private fun table(cells: List<Cell>): LabelScan {
        val hundred = cells.mapNotNull(::hundredColumn).minByOrNull { it.first.y }
        val rows = mutableMapOf<Row, List<Amount>>()
        for (c in cells) {
            val row = LabelNames.row(c.text) ?: continue
            val amounts = amounts(c, cells, row)
            if (amounts.isNotEmpty() && row !in rows) rows[row] = amounts
        }
        if (rows[Row.Energy].isNullOrEmpty()) bigCalories(cells)?.let { rows[Row.Energy] = listOf(it) }
        val energy = energy(rows[Row.Energy].orEmpty(), cells, hundred?.second)
        val picked = rows.filterKeys { it != Row.Energy }.mapNotNull { (row, all) ->
            pick(all.filter { it.unit != "%" && it.unit != "kj" && it.unit != "kcal" }, hundred?.second)?.let { row to it }
        }.toMap()
        return scan(picked, energy, hundred?.first?.let { hundredAmount(it.text) } ?: serving(cells))
    }

    private fun scan(rows: Map<Row, Amount>, energy: Double?, per: LabelAmount?): LabelScan {
        val found = mutableMapOf<Nutrient, List<Double>>()
        for ((row, a) in rows) {
            val nutrient = when (row) {
                is Row.Of -> row.nutrient
                Row.Salt -> Nutrient.SODIUM
                Row.Energy -> continue
            }
            if (row == Row.Salt && Row.Of(Nutrient.SODIUM) in rows) continue
            found[nutrient] = candidates(a, nutrient, row == Row.Salt)
        }
        val values = choose(found, energy).toMutableMap()
        energy?.let { values[Nutrient.KCAL] = it }
        val fits = energy != null && LabelScan.MACROS.all { it in values } && energyGap(energy, values) <= 1.0
        val unsure = values.keys.filterTo(mutableSetOf()) {
            (found[it]?.size ?: 0) > 1 && !(fits && values[it] == found[it]?.max()) ||
                impossible(it, values)
        }
        return LabelScan(values, per, unsure)
    }

    // ---- Geometry ----

    private fun straighten(lines: List<OcrLine>): List<Cell> {
        fun slope(q: Quad) = (q.tr.y - q.tl.y) / (q.tr.x - q.tl.x).coerceAtLeast(1.0)
        val slopes = lines.filter { it.box.width > 3 * it.box.height }.map { slope(it.box) }.sorted()
        val tilt = if (slopes.isEmpty()) 0.0 else slopes[slopes.size / 2]
        val len = hypot(1.0, tilt)
        return lines.map { l ->
            val c = l.box.center
            val x = (c.x + c.y * tilt) / len
            val own = if (l.box.width > 3 * l.box.height) (slope(l.box) - tilt).coerceIn(-MAX_BEND, MAX_BEND) else 0.0
            Cell(l.text, x, (c.y - c.x * tilt) / len, x - l.box.width / 2, x + l.box.width / 2, l.box.height, own)
        }
    }

    /** The texts to the right of [from] on its line, followed piece by piece so a curved pack still works. */
    private fun toTheRight(from: Cell, cells: List<Cell>, stopAtNames: Boolean = true): List<Cell> {
        val out = mutableListOf<Cell>()
        var at = from
        while (out.size < if (stopAtNames) MAX_CELLS else cells.size) {
            val next = cells.filter { c ->
                val expected = at.y + (c.left - at.right).coerceAtLeast(0.0) * at.slope
                c !== at && c.x > at.x && c.left > at.right - at.h &&
                    minOf(abs(c.y - expected), abs(c.y - at.y)) < ROW * minOf(maxOf(from.h, at.h), maxOf(c.h, at.h))
            }.minByOrNull { (it.left - at.right).coerceAtLeast(0.0) + abs(it.y - at.y) * 2 } ?: break
            if (stopAtNames && LabelNames.row(next.text) != null) break
            out += next
            at = if (next.slope == 0.0) next.copy(slope = at.slope) else next
        }
        return out
    }

    // ---- Amounts ----

    private val AMOUNT = Regex("""(\d+(?:[.,]\d+)?)\s*(kcal|cal\b|kj|mcg|µg|μg|ug|mg|g\b|%)?""", RegexOption.IGNORE_CASE)

    /** "Og" and "O g" are zeros; "1 .5" and "1. 5" one number; "l0g" starts with a one. */
    internal fun tidy(text: String): String = text
        .replace(Regex("""(?<![\p{L}\d])[oO](?=\s?(?:g|mg|mcg|µg)\b|[.,]\d|$)"""), "0")
        .replace(Regex("""(?<=\d)[oO](?=\d|\s?(?:g|mg|mcg|µg)\b|%|$)"""), "0")
        .replace(Regex("""(?<![\p{L}\d])[lI|](?=[\d.,]+\s?(?:g|mg|mcg|%)\b)"""), "1")
        .replace(Regex("""(\d)\s?([.,])\s?(\d)"""), "$1$2$3")
        .replace(Regex("""(\d)\s(\d{3})(?=\s?k[jc])""", RegexOption.IGNORE_CASE), "$1$2")

    /** "Protein (23g per scoop)" */
    private val PER_SOMETHING = Regex("""\([^)]*\bper\b[^)]*\)?""", RegexOption.IGNORE_CASE)

    private fun amountsIn(c: Cell): List<Amount> {
        val t = tidy(c.text).replace(PER_SOMETHING, "").replace(Regex("""\b[bBkK]\s?1?[0-9]{1,2}\b(?!\s?(?:mg|g|mcg|µg))"""), "")
        if (Regex("(?i)^trac").containsMatchIn(t.trim())) return listOf(Amount(0.0, "g", c.x, c.y))
        return AMOUNT.findAll(t).mapNotNull { m ->
            val middle = (m.range.first + m.range.last + 1) / 2.0 / t.length
            amount(m)?.copy(x = c.left + (c.right - c.left) * middle, y = c.y)
        }.toList()
    }

    private fun amount(m: MatchResult): Amount? {
        // "1,050 mg" is a thousand and fifty; "1,05 g" a little over one.
        val raw = m.groupValues[1]
        val value = if (Regex("""\d,\d{3}""").matches(raw)) raw.replace(",", "") else raw.replace(',', '.')
        val unit = when (val u = m.groupValues[2].lowercase().replace("μ", "µ")) {
            "mcg", "ug" -> "µg"
            "cal" -> "kcal"
            else -> u
        }
        return value.toDoubleOrNull()?.let { Amount(it, unit, 0.0, 0.0) }
    }

    private fun amounts(c: Cell, cells: List<Cell>, row: Row): List<Amount> {
        val right = toTheRight(c, cells)
        // Vitamins carry digits in their names, "Vitamin B12": only the text after the name counts.
        val own = if (row is Row.Of &&
            row.nutrient.name.startsWith("VITAMIN_B")
        ) {
            amountsIn(c).filter { it.unit.isNotEmpty() }
        } else {
            amountsIn(c)
        }
        return own + right.flatMap(::amountsIn)
    }

    /** With a 100 g column, the amount under its heading; otherwise the first one. */
    private fun pick(all: List<Amount>, column: Double?): Amount? = if (column ==
        null
    ) {
        all.firstOrNull()
    } else {
        all.minByOrNull { abs(it.x - column) }
    }

    /** An amount in the nutrient's own unit. More than one when the "g" may have been read as a digit ("79" for "7g"). */
    private fun candidates(a: Amount, n: Nutrient, salt: Boolean): List<Double> {
        val printed = a.unit.ifEmpty { if (n.unit == "g" || salt) "g" else n.unit }
        val perGram = when (printed) {
            "mg" -> MG
            "µg" -> MG * MG
            else -> 1.0
        }
        fun own(v: Double) = v / perGram * n.perGram / if (salt) SALT_PER_SODIUM else 1.0
        val digits = a.value.toString().removeSuffix(".0")
        val cut = if (a.unit.isEmpty() && digits.length > 1 &&
            digits.last() in LIKE_G
        ) {
            digits.dropLast(1).removeSuffix(".").toDoubleOrNull()
        } else {
            null
        }
        return when {
            cut == null -> listOf(own(a.value))
            digits.last() == '9' || own(a.value) > MG && n.unit == "g" -> listOf(own(cut), own(a.value))
            else -> listOf(own(a.value), own(cut))
        }
    }

    /** Where an amount can be read two ways, the one that fits the calories; without calories, the first. */
    private fun choose(found: Map<Nutrient, List<Double>>, kcal: Double?): Map<Nutrient, Double> {
        var best = LabelScan.MACROS.mapNotNull { n -> found[n]?.let { n to it.first() } }.toMap()
        if (kcal != null && LabelScan.MACROS.all { it in found }) {
            for (p in found.getValue(Nutrient.PROTEIN)) {
                for (c in found.getValue(Nutrient.CARBS)) {
                    for (f in found.getValue(Nutrient.FAT)) {
                        val m = mapOf(Nutrient.PROTEIN to p, Nutrient.CARBS to c, Nutrient.FAT to f)
                        if (energyGap(kcal, m) < energyGap(kcal, best)) best = m
                    }
                }
            }
        }
        // If the macros only fit with the last digit dropped, the same happened to the rest of the label.
        val tooMuch = found.any { (n, v) -> n.unit == "g" && v.size > 1 && v.first() > HUNDRED_G }
        if (kcal == null && tooMuch) return found.mapValues { it.value.min() }
        val cut = LabelScan.MACROS.any { n -> found[n].orEmpty().let { it.size > 1 && best[n] == it.min() } }
        return found.mapValues { (n, v) -> best[n] ?: if (cut) v.min() else v.first() }
    }

    /** How far the macros' calories are from the printed ones; up to 1 is normal rounding (fibre, polyols and alcohol included). */
    internal fun energyGap(kcal: Double, v: Map<Nutrient, Double>): Double {
        val sum = 4 * (v[Nutrient.PROTEIN] ?: 0.0) + 4 * (v[Nutrient.CARBS] ?: 0.0) + 9 * (v[Nutrient.FAT] ?: 0.0)
        return abs(sum - kcal) / maxOf(MIN_GAP, GAP * kcal)
    }

    /** More sugar than carbs, or more saturated fat than fat: one of the two is misread. */
    private fun impossible(n: Nutrient, v: Map<Nutrient, Double>): Boolean {
        fun over(part: Nutrient, whole: Nutrient): Boolean = (v[part] ?: 0.0) > (v[whole] ?: Double.MAX_VALUE) + 1
        return when (n) {
            Nutrient.SAT_FAT, Nutrient.TRANS_FAT -> over(n, Nutrient.FAT)
            Nutrient.SUGAR, Nutrient.FIBRE -> over(n, Nutrient.CARBS)
            Nutrient.ADDED_SUGAR -> over(n, Nutrient.SUGAR)
            else -> false
        }
    }

    // ---- Energy ----

    /** US labels print the calories much bigger than the word, so the two aren't on one line. */
    private fun bigCalories(cells: List<Cell>): Amount? {
        val name = cells.firstOrNull { LabelNames.row(it.text) == Row.Energy } ?: return null
        return cells.filter {
            it.left > name.x && it.left - name.right < BIG_GAP * name.h &&
                abs(it.y - name.y) < BIG_ROW * maxOf(it.h, name.h)
        }
            .sortedBy { abs(it.y - name.y) }
            .firstNotNullOfOrNull { c -> amountsIn(c).singleOrNull()?.takeIf { it.unit.isEmpty() } }
    }

    private fun energy(row: List<Amount>, cells: List<Cell>, column: Double?): Double? {
        val all = row + cells.filter { LabelNames.row(it.text) == null }.flatMap { c ->
            // "2,000 calories a day" and the like are sentences, not values.
            if (c.text.count { it.isLetter() } >
                MAX_UNIT_LETTERS
            ) {
                emptyList()
            } else {
                amountsIn(c).filter { it.unit == "kcal" || it.unit == "kj" }
            }
        }
        pick(all.filter { it.unit == "kcal" }, column)?.let { return it.value }
        val kj = pick(all.filter { it.unit == "kj" }, column)
        // A number without a unit is US "Calories 230" when there are no kilojoules around.
        val bare = pick(row.filter { it.unit.isEmpty() }, column)
        return if (kj !=
            null
        ) {
            bare?.value?.takeIf { abs(it * KJ_PER_KCAL - kj.value) < kj.value * GAP } ?: (kj.value / KJ_PER_KCAL)
        } else {
            bare?.value
        }
    }

    // ---- What the numbers are for ----

    private val HUNDRED = Regex("""(?<![\d.,(])10[0oO]\s?(g|ml|grammes?|grams?)(?![a-z])""", RegexOption.IGNORE_CASE)

    /** The heading of the per 100 g / 100 ml column and where it is. */
    private fun hundredColumn(c: Cell): Pair<Cell, Double>? {
        val m = HUNDRED.find(c.text) ?: return null
        return c to c.left + (c.right - c.left) * (m.range.first + m.range.last + 1) / 2.0 / c.text.length
    }

    private fun hundredAmount(text: String) =
        LabelAmount(100.0, if ("ml" in HUNDRED.find(text)?.value.orEmpty().lowercase()) FoodUnit.ML else FoodUnit.G)

    private val SERVING =
        Regex(
            """se\w{2,6} size|portion size|taille de (?:la )?portion|(?:per|par|pour|amount per) (?:serving|portion)|portion de|^sizes?$"""
        )
    private val SIZE = Regex("""(?<![\p{L}\d])(\d+\s\d/\d|\d/\d|\d+(?:[.,]\d+)?|[½¼¾⅓⅔])\s*(.*)""")
    private val METRIC = Regex("""(?<![\d%])(\d+(?:[.,]\d+)?)\s*(g|ml|grams?|grammes?)(?![a-z])""", RegexOption.IGNORE_CASE)

    private fun serving(cells: List<Cell>): LabelAmount? {
        val head = cells.filter { SERVING.containsMatchIn(LabelNames.plain(it.text)) }
        for (c in head.sortedBy { if ("size" in it.text.lowercase()) 0 else 1 }) {
            val own = tidy(c.text.substring(SERVING.find(LabelNames.plain(c.text))?.range?.last?.plus(1)?.coerceAtMost(c.text.length) ?: 0))
            val rest = toTheRight(c, cells).joinToString(" ") { tidy(it.text) }
            val below = cells.filter { it.y > c.y && it.y - c.y < 2 * c.h && it.left < c.right && it.right > c.left }.map { tidy(it.text) }
            (listOf("$own $rest".trim()) + below).firstNotNullOfOrNull(::size)?.let { return it }
        }
        return null
    }

    /** "2/3 cup (55g)", "2 bars (42 g)", "30 g": the amount, its unit, and the weight in brackets. */
    internal fun size(text: String): LabelAmount? {
        val m = SIZE.find(text.trim()) ?: return null
        val qty = ServingParser.number(m.groupValues[1])?.takeIf { it > 0 } ?: return null
        val rest = m.groupValues[2]
        val metric = METRIC.find(rest)
        val grams = metric?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
        val ml = metric?.groupValues?.get(2)?.lowercase() == "ml"
        val word = rest.substringBefore('(').trim().trimEnd('.', ',')
        if (word == "T" && grams != null) return LabelAmount(qty, FoodUnit.TBSP_US, metric = grams, metricIsMl = ml)
        val unit = ServingParser.parse("1 $word".trim()).takeIf { word.isNotEmpty() }
        return when {
            unit?.unit != null -> LabelAmount(qty, unit.unit, metric = grams, metricIsMl = ml)
            unit?.grams == 1.0 -> LabelAmount(qty, FoodUnit.G)
            unit?.ml == 1.0 -> LabelAmount(qty, FoodUnit.ML)
            unit?.grams != null && Regex("(?i)^oz|^ounce").containsMatchIn(word) -> LabelAmount(qty, FoodUnit.OZ, metric = grams)
            word.none { it.isLetter() } -> null
            grams == null || qty > MAX_PIECES || word.length > MAX_WORD || mentionsFood(word) -> null
            else -> LabelAmount(qty, FoodUnit.MEASURE, single(word, qty), grams, ml)
        }
    }

    private fun mentionsFood(word: String) =
        LabelNames.row(word) != null || LabelNames.mentions(LabelNames.plain(word)).isNotEmpty() || "carb" in word.lowercase()

    private fun single(word: String, qty: Double): String {
        val w = word.replace(Regex("[^\\p{L} '-]"), " ").replace(Regex("\\s+"), " ").trim().lowercase()
        return if (qty > 1 && w.endsWith("s") && !w.endsWith("ss")) w.dropLast(1) else w
    }

    private const val LIKE_G = "9685"
    private const val MAX_PIECES = 60
    private const val MAX_WORD = 30
    private const val MAX_KCAL_PER_G = 9.2
    private const val HUNDRED_G = 100.0
    private const val SMALL = 0.1
    private const val MAX_REST = 60
    private const val MAX_BEFORE = 12
    private const val MAX_BEND = 0.2
    private const val ROW = 0.6
    private const val BIG_GAP = 8
    private const val BIG_ROW = 1.0
    private const val MAX_CELLS = 8
    private const val MIN_GAP = 25.0
    private const val GAP = 0.2
    private const val MAX_UNIT_LETTERS = 12
}

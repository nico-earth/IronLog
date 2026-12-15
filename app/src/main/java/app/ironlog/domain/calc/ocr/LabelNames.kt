package app.ironlog.domain.calc.ocr

import app.ironlog.domain.model.Nutrient
import java.text.Normalizer

/** The words English and French labels use for each nutrient, and finding them in text with a misread letter or two. */
internal object LabelNames {
    /** A row of the label: a nutrient, or salt (stored as sodium), or the energy. */
    sealed interface Row {
        data class Of(val nutrient: Nutrient) : Row

        data object Salt : Row

        data object Energy : Row
    }

    /** The more precise names come first: "saturated fat" before "fat". */
    private val NAMES: List<Pair<String, Row>> = listOf(
        n(Nutrient.POLY_FAT, "polyunsaturated", "polyinsatures"),
        n(Nutrient.MONO_FAT, "monounsaturated", "monoinsatures"),
        n(Nutrient.TRANS_FAT, "transfat", "grastrans", "transfattyacids"),
        n(
            Nutrient.SAT_FAT, "saturatedfat", "satfat", "saturates", "saturatedfattyacids", "acidesgrassatures", "dontsatures",
            "dontagsatures",
            "saturated", "satures", "gesattigtefettsauren", "acidigrassisaturi", "grasassaturadas", "verzadigde",
        ),
        n(Nutrient.ADDED_SUGAR, "addedsugars", "addedsugar", "sucresajoutes"),
        n(
            Nutrient.SUGAR, "totalsugars", "ofwhichsugars", "dontsucres", "sugars", "sucres", "sugar", "zucker", "zuccheri", "azucares",
            "suikers"
        ),
        n(Nutrient.FAT, "totalfat", "matieresgrasses", "lipides", "graisses", "fat", "fett", "grassi", "grasas", "vetten"),
        n(Nutrient.CHOLESTEROL, "cholesterol"),
        n(
            Nutrient.CARBS, "totalcarbohydrate", "totalcarb", "carbohydrates", "carbohydrate", "glucides", "kohlenhydrate", "carboidrati",
            "hidratosdecarbono", "koolhydraten"
        ),
        n(Nutrient.FIBRE, "dietaryfiber", "dietaryfibre", "fibresalimentaires", "fiber", "fibres", "fibre"),
        n(Nutrient.PROTEIN, "proteins", "proteines", "protein", "proteine", "eiweiss", "proteinas", "eiwitten"),
        n(Nutrient.SODIUM, "sodium"),
        listOf("salt", "sel", "salz", "sale", "sal", "zout").map { it to Row.Salt },
        n(Nutrient.POTASSIUM, "potassium"),
        n(Nutrient.CALCIUM, "calcium"),
        n(Nutrient.IRON, "iron", "fer"),
        n(Nutrient.MAGNESIUM, "magnesium"),
        n(Nutrient.PHOSPHORUS, "phosphorus", "phosphore"),
        n(Nutrient.ZINC, "zinc"),
        n(Nutrient.COPPER, "copper", "cuivre"),
        n(Nutrient.MANGANESE, "manganese"),
        n(Nutrient.SELENIUM, "selenium"),
        n(Nutrient.IODINE, "iodine", "iode"),
        n(Nutrient.VITAMIN_B12, "vitaminb12", "vitamineb12"),
        n(Nutrient.VITAMIN_B6, "vitaminb6", "vitamineb6"),
        n(Nutrient.VITAMIN_A, "vitamina", "vitaminea"),
        n(Nutrient.VITAMIN_C, "vitaminc", "vitaminec"),
        n(Nutrient.VITAMIN_D, "vitamind", "vitamined"),
        n(Nutrient.VITAMIN_E, "vitamine", "vitaminee"),
        n(Nutrient.VITAMIN_K, "vitamink", "vitaminek"),
        n(Nutrient.VITAMIN_B1, "thiamin", "thiamine", "vitaminb1", "vitamineb1"),
        n(Nutrient.VITAMIN_B2, "riboflavin", "riboflavine", "vitaminb2", "vitamineb2"),
        n(Nutrient.VITAMIN_B3, "niacin", "niacine", "vitaminb3", "vitamineb3"),
        n(Nutrient.VITAMIN_B5, "pantothenicacid", "acidepantothenique", "vitaminb5", "vitamineb5"),
        n(Nutrient.BIOTIN, "biotin", "biotine"),
        n(Nutrient.FOLATE, "folate", "folicacid", "acidefolique"),
        n(Nutrient.CHOLINE, "choline"),
        n(Nutrient.CAFFEINE, "caffeine", "cafeine"),
        listOf("energy", "energie", "valeurenergetique", "calories").map { it to Row.Energy },
    ).flatten()

    /** Shortened names of the labels printed as a sentence. */
    private val SHORT: List<Pair<String, Row>> = listOf(
        n(Nutrient.CHOLESTEROL, "cholest", "chol"),
        n(Nutrient.SAT_FAT, "dontagsatures", "sat.fat", "satfat"),
        n(Nutrient.POLY_FAT, "polyunsatfat", "polyunsat.fat"),
        n(Nutrient.MONO_FAT, "monounsatfat", "monounsat.fat"),
        n(Nutrient.POTASSIUM, "potas", "potass"),
        n(Nutrient.VITAMIN_D, "vit.d", "vitd"),
        n(Nutrient.VITAMIN_B12, "vit.b12", "vitb12"),
    ).flatten()

    private fun n(nutrient: Nutrient, vararg names: String): List<Pair<String, Row>> = names.map { it to Row.Of(nutrient) }

    private val MARKS = Regex("\\p{Mn}+")

    fun plain(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase()

    /** The word part before the first amount: "Total Fat 8g" → "Total Fat". */
    private val AMOUNT = Regex("""[<(]?\s*\b[0-9oO][0-9.,]*\s?(?:g|mg|mcg|µg|ug|kj|kcal|%)?(?![a-z0-9]).*""")

    /** "2% Protein 9g": the % belongs to the row to the left. */
    private val LEADING_PERCENT = Regex("""^\s*\d+\s?%\s*""")

    /** Which row of the label [text] starts, or null for other text. */
    fun row(text: String): Row? {
        val t = plain(text).replace(LEADING_PERCENT, "")
        if (OTHER.any { it in t }) return null
        // "Includes 10g Added Sugars" has its name after the amount.
        val name = if (t.startsWith("incl")) t else t.replace(AMOUNT, "")
        return name.split('/', '|', ',', ':').firstNotNullOfOrNull { part ->
            val word = part.filter { it.isLetter() || (it.isDigit() && "vitamin" in plain(part)) }
            if (word.length < 3) null else NAMES.firstOrNull { (alias, _) -> matches(word, alias) }?.second
        }
    }

    /** Sentences around the table that mention the same words. */
    private val OTHER =
        listOf(
            "from fat", "calories a day", "calorie diet", "calories per", "ingredient", "contribute", "not a significant", "fat free",
            "fat-free"
        )

    private fun matches(word: String, alias: String): Boolean {
        if (word == alias) return true
        if (alias.length >= MIN_INSIDE && alias in word) return word.length <= alias.length + SLACK
        // Short names ("fat", "sel", "salt") must stand alone, or "salt" would be found in "salted peanuts".
        val allowed = when {
            alias.length >= 10 -> 2
            alias.length >= 5 -> 1
            else -> 0
        }
        return allowed > 0 && word.first() == alias.first() && distance(word, alias) <= allowed
    }

    internal fun distance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[b.length]
    }

    data class Mention(val row: Row, val start: Int, val end: Int)

    /** Every nutrient named in a running text, in order: for labels printed as a sentence. [plain] has been through [plain]. */
    fun mentions(plain: String): List<Mention> {
        val all = PATTERNS.flatMap { (p, row) -> p.findAll(plain).map { Mention(row, it.range.first, it.range.last + 1) } }
        // "saturated fat" is one name, not also "fat".
        return all.filter { m -> all.none { it !== m && it.start <= m.start && it.end >= m.end && it.end - it.start > m.end - m.start } }
            .distinctBy { it.start }.sortedBy { it.start }
    }

    private val PATTERNS = (NAMES + SHORT).map { (alias, row) ->
        Regex("(?<![a-z])" + alias.toList().joinToString("\\s*") { Regex.escape(it.toString()) } + "(?![a-z])") to row
    }

    private const val MIN_INSIDE = 5
    private const val SLACK = 14
}

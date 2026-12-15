package app.ironlog.data.off

import app.ironlog.domain.calc.Barcodes
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.calc.ParsedServing
import app.ironlog.domain.calc.ServingParser
import app.ironlog.domain.model.DataQuality
import app.ironlog.domain.model.FoodBasis
import app.ironlog.domain.model.Nutrient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * A product as read from Open Food Facts. [kcal] / [proteinG] null = the product page lacks them, so the user fills them
 * in. Values are per 100 g or 100 ml.
 */
data class OffProduct(
    val code: String,
    val name: String,
    val brand: String?,
    val quantity: String?,
    val basis: FoodBasis,
    val kcal: Double?,
    val proteinG: Double?,
    val carbsG: Double?,
    val fatG: Double?,
    val fibreG: Double?,
    val sugarG: Double?,
    val satFatG: Double?,
    val saltG: Double?,
    val micros: Map<Nutrient, Double> = emptyMap(),
    val serving: ParsedServing?,
    val quality: DataQuality,
) {
    val isUsable: Boolean get() = name.isNotBlank() && kcal != null && proteinG != null

    val per100: Nutrients
        get() = Nutrients(kcal ?: 0.0, proteinG ?: 0.0, carbsG ?: 0.0, fatG ?: 0.0, fibreG, sugarG, satFatG, saltG, micros)
}

/** Pure parsing of OFF JSON (N3.5); works on product lookups and search hits alike. */
object OffParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val VOLUME = Regex("""\d\s*(ml|cl|dl|l|litres?|liters?|fl\.?\s?oz)\b""", RegexOption.IGNORE_CASE)
    private val MASS = Regex("""\d\s*(g|kg|gr|oz|lbs?)\b""", RegexOption.IGNORE_CASE)
    private const val KCAL_PROTEIN = 4
    private const val KCAL_CARB = 4
    private const val KCAL_FAT = 9
    private const val PER = 100.0

    /** Null = not found. */
    fun product(text: String): OffProduct? {
        val root = json.parseToJsonElement(text).jsonObject
        val p = root["product"] as? JsonObject ?: return null
        return parse(p, root.string("code"))
    }

    fun hits(text: String): List<OffProduct> {
        val root = json.parseToJsonElement(text).jsonObject
        val list = (root["hits"] ?: root["products"]) as? JsonArray ?: return emptyList()
        return list.mapNotNull { (it as? JsonObject)?.let { o -> parse(o, null) } }.filter { it.name.isNotBlank() && it.code.isNotBlank() }
    }

    private fun parse(p: JsonObject, fallbackCode: String?): OffProduct {
        val n = p["nutriments"] as? JsonObject ?: JsonObject(emptyMap())
        val servingText = p.string("serving_size")?.takeIf { it.isNotBlank() }
        val servingQty = p.number("serving_quantity")?.takeIf { it > 0 }
        val quantity = p.string("quantity")?.takeIf { it.isNotBlank() }
        val basis = basis(quantity, servingText, p.string("serving_quantity_unit"))
        val serving = serving(servingText, servingQty, basis)
        val size = servingQty ?: if (basis == FoodBasis.PER_100G) serving?.grams else serving?.ml

        fun value(key: String): Double? =
            (n.number("${key}_100g") ?: size?.let { s -> n.number("${key}_serving")?.let { it * PER / s } })?.takeIf { it >= 0 }

        val protein = value("proteins")
        val carbs = value("carbohydrates")
        val fat = value("fat")
        val stated = value("energy-kcal")
        // `energy_100g` is in kJ as well.
        val fromKj = (value("energy-kj") ?: value("energy"))?.let { it / FoodUnits.KJ_PER_KCAL }
        val fromMacros = if (protein != null && carbs != null && fat != null) {
            protein * KCAL_PROTEIN + carbs * KCAL_CARB + fat * KCAL_FAT
        } else {
            null
        }
        val quality = when {
            protein == null || carbs == null || fat == null -> DataQuality.MISSING_MACROS
            stated == null -> DataQuality.COMPUTED_KCAL
            else -> DataQuality.COMPLETE
        }
        val code = p.string("code") ?: fallbackCode.orEmpty()
        return OffProduct(
            code = Barcodes.normalise(code) ?: code,
            name = listOf("product_name", "product_name_en", "product_name_fr").firstNotNullOfOrNull { k ->
                p.string(k)?.trim()?.ifBlank { null }
            }.orEmpty(),
            brand = brand(p["brands"]),
            quantity = quantity,
            basis = basis,
            kcal = stated ?: fromKj ?: fromMacros,
            proteinG = protein,
            carbsG = carbs,
            fatG = fat,
            fibreG = value("fiber"),
            sugarG = value("sugars"),
            satFatG = value("saturated-fat"),
            saltG = value("salt"),
            micros = micros(::value),
            serving = serving,
            quality = quality,
        )
    }

    /** In grams like everything in OFF. More than the food itself weighs is a typing mistake on the product page. */
    private fun micros(value: (String) -> Double?): Map<Nutrient, Double> = buildMap {
        for (m in Nutrient.MICROS) m.off.firstNotNullOfOrNull(value)?.takeIf { it <= PER }?.let { put(m, it * m.perGram) }
    }

    /** The pack size says most reliably whether it's a liquid ("330 ml"); then the serving. */
    private fun basis(quantity: String?, serving: String?, servingUnit: String?): FoodBasis {
        val q = quantity.orEmpty()
        val s = serving.orEmpty()
        val liquid = when {
            VOLUME.containsMatchIn(q) -> true
            MASS.containsMatchIn(q) -> false
            servingUnit != null -> servingUnit.equals("ml", ignoreCase = true)
            else -> Regex("""\d\s*(ml|cl)\b""", RegexOption.IGNORE_CASE).containsMatchIn(s) && !MASS.containsMatchIn(s)
        }
        return if (liquid) FoodBasis.PER_100ML else FoodBasis.PER_100G
    }

    private fun serving(text: String?, qty: Double?, basis: FoodBasis): ParsedServing? {
        val p = text?.let(ServingParser::parse) ?: return null
        if (p.grams != null || (p.ml != null && basis == FoodBasis.PER_100ML) || qty == null) return p
        // "1 scoop" with serving_quantity 31: OFF's number is in the product's own basis.
        return if (basis == FoodBasis.PER_100G) p.copy(grams = qty) else p.copy(ml = qty)
    }

    /** "Ferrero, Nutella" → "Ferrero"; the search service sends ["xx:western-family"]. */
    private fun brand(e: JsonElement?): String? {
        val raw = when (e) {
            is JsonArray -> (e.firstOrNull() as? JsonPrimitive)?.contentOrNull
            is JsonPrimitive -> e.contentOrNull?.substringBefore(',')
            else -> null
        }?.trim().orEmpty()
        if (raw.isEmpty()) return null
        if (!raw.matches(Regex("[a-z]{2}:.+"))) return raw
        return raw.substring(3).split('-', ' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.number(key: String): Double? = string(key)?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it.isFinite() }
}

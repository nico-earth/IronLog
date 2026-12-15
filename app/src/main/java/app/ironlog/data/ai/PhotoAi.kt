package app.ironlog.data.ai

import com.anthropic.core.JsonValue
import com.anthropic.models.messages.Base64ImageSource
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.ImageBlockParam
import com.anthropic.models.messages.JsonOutputFormat
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.TextBlockParam
import app.ironlog.domain.calc.LabelAmount
import app.ironlog.domain.calc.ocr.LabelReader
import app.ironlog.domain.calc.ocr.LabelScan
import app.ironlog.domain.model.FoodUnit
import app.ironlog.domain.model.Nutrient
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One photo with fixed instructions; the answer is JSON that follows [schema]. [jpeg] is sent as it is. */
class PhotoQuestion(
    val apiKey: String,
    val model: String,
    val system: String,
    val text: String,
    val jpeg: ByteArray,
    val schema: Map<String, Any>,
)

/** The network call of the photo features (N12). Behind an interface so tests never touch the network. */
fun interface PhotoAiClient {
    suspend fun ask(q: PhotoQuestion): AiReply
}

/** Claude API with the user's own key. [baseUrl] is only for tests. */
@Singleton
class AnthropicPhotoClient(private val baseUrl: String?) : PhotoAiClient {
    @Inject constructor() : this(null)

    override suspend fun ask(q: PhotoQuestion): AiReply {
        val schema = JsonOutputFormat.Schema.builder()
            .apply { q.schema.forEach { (k, v) -> putAdditionalProperty(k, JsonValue.from(v)) } }.build()
        val image = ImageBlockParam.builder().source(
            Base64ImageSource.builder().mediaType(Base64ImageSource.MediaType.IMAGE_JPEG).data(Base64.getEncoder().encodeToString(q.jpeg))
                .build(),
        ).build()
        val params = MessageCreateParams.builder()
            .model(q.model)
            .maxTokens(MAX_TOKENS)
            .outputConfig(OutputConfig.builder().format(JsonOutputFormat.builder().schema(schema).build()).build())
            .system(q.system)
            .addUserMessageOfContentBlockParams(
                listOf(ContentBlockParam.ofImage(image), ContentBlockParam.ofText(TextBlockParam.builder().text(q.text).build())),
            )
            .build()
        return askClaude(q.apiKey, "estimate", "Check your internet and try again, or add the food by hand.", params, baseUrl)
    }

    companion object {
        /** The current Claude Sonnet when this was built (Dec 2026). */
        const val DEFAULT_MODEL = "claude-sonnet-5-5"

        /** Thinking counts too. */
        private const val MAX_TOKENS = 8_000L
    }
}

enum class Confidence(val label: String) {
    @SerialName("high")
    HIGH("Fairly sure"),

    @SerialName("medium")
    MEDIUM("Rough estimate"),

    @SerialName("low")
    LOW("Mostly a guess"),
}

/** A food on the photo, with the values of the whole portion. */
@Serializable
data class EstimatedItem(
    val name: String,
    val grams: Double,
    val kcal: Double,
    @SerialName("protein_g") val proteinG: Double,
    @SerialName("carbs_g") val carbsG: Double,
    @SerialName("fat_g") val fatG: Double,
    val confidence: Confidence = Confidence.LOW,
)

sealed interface PhotoAnswer<out T> {
    data class Ok<T>(val value: T) : PhotoAnswer<T>

    data class Problem(val message: String) : PhotoAnswer<Nothing>
}

/** Asks Claude about a photo: what's on a plate (N12), or what a label says when the phone's own reader fails. */
@Singleton
class PhotoAi @Inject constructor(private val keys: ApiKeyStore, private val store: AiStore, private val client: PhotoAiClient) {
    /** Off until there is a key and the switch is on; everything about it stays hidden until then. */
    val enabled: Flow<Boolean> = combine(store.state, keys.hasKey) { s, key -> s.photos && key }.distinctUntilChanged()

    suspend fun meal(jpeg: ByteArray, note: String): PhotoAnswer<List<EstimatedItem>> {
        val text =
            "Estimate this meal." + note.trim().take(MAX_NOTE).let { if (it.isEmpty()) "" else "\n\nNote from the person eating: $it" }
        return ask(jpeg, MEAL_SYSTEM, text, MEAL_SCHEMA) { json ->
            val items = JSON.decodeFromString<Meal>(json).items.filter { it.name.isNotBlank() && it.plausible() }
            if (items.isEmpty()) PhotoAnswer.Problem("Claude didn't see any food in this photo.") else PhotoAnswer.Ok(items)
        }
    }

    suspend fun label(jpeg: ByteArray): PhotoAnswer<LabelScan> = ask(
        jpeg,
        LABEL_SYSTEM,
        "Read this nutrition label.",
        LABEL_SCHEMA
    ) { json ->
        val scan = JSON.decodeFromString<Label>(json).toScan()
        if (scan.useful) PhotoAnswer.Ok(scan) else PhotoAnswer.Problem("Claude couldn't read a nutrition label in this photo.")
    }

    private suspend fun <T> ask(
        jpeg: ByteArray,
        system: String,
        text: String,
        schema: Map<String, Any>,
        read: (String) -> PhotoAnswer<T>,
    ): PhotoAnswer<T> {
        if (!enabled.first()) return PhotoAnswer.Problem("Turn photo estimates on in Settings → Claude (AI) first.")
        val key = keys.get() ?: return PhotoAnswer.Problem("The API key can't be read any more. Paste it again in Settings → Claude (AI).")
        return when (val reply = client.ask(PhotoQuestion(key, store.current().photoModel, system, text, jpeg, schema))) {
            is AiReply.Text -> runCatching { read(reply.text) }
                .getOrElse { PhotoAnswer.Problem("Claude's answer couldn't be read. Try again.") }
            is AiReply.BadKey -> PhotoAnswer.Problem(reply.message)
            is AiReply.Transient -> PhotoAnswer.Problem(reply.message)
            is AiReply.Failed -> PhotoAnswer.Problem(reply.message)
        }
    }

    @Serializable
    private data class Meal(val items: List<EstimatedItem>)

    @Serializable
    private data class LabelValue(val nutrient: String, val amount: Double)

    @Serializable
    private data class Label(
        val quantity: Double,
        val unit: String,
        @SerialName("piece_name") val pieceName: String,
        @SerialName("weight_g") val weightG: Double,
        @SerialName("volume_ml") val volumeMl: Double,
        val values: List<LabelValue>,
    ) {
        fun toScan(): LabelScan {
            val numbers = buildMap<Nutrient, Double> {
                for (v in this@Label.values) {
                    if (v.amount < 0) continue
                    val n = Nutrient.entries.firstOrNull { it.name == v.nutrient }
                    if (n !=
                        null
                    ) {
                        put(n, v.amount)
                    } else if (v.nutrient == SALT &&
                        Nutrient.SODIUM !in this
                    ) {
                        put(Nutrient.SODIUM, v.amount * MG_PER_SALT_G)
                    }
                }
            }
            val metric = weightG.takeIf { it > 0 } ?: volumeMl.takeIf { it > 0 }
            val u = UNITS[unit]
            val per = when {
                quantity <= 0 || u == null -> null
                u == FoodUnit.G || u == FoodUnit.ML -> LabelAmount(quantity, u)
                u == FoodUnit.MEASURE && metric == null -> null
                else -> LabelAmount(
                    quantity,
                    u,
                    pieceName.trim().ifEmpty {
                        "serving"
                    },
                    metric,
                    metricIsMl = weightG <= 0 && metric != null
                )
            }
            return LabelReader.possible(LabelScan(numbers, per))
        }
    }

    internal companion object {
        private val JSON = Json { ignoreUnknownKeys = true }
        const val MAX_NOTE = 300
        private const val SALT = "SALT_G"

        /** 1 g of salt holds 400 mg of sodium by the labelling rules (salt = sodium × 2.5). */
        private const val MG_PER_SALT_G = 400.0
        private const val MAX_GRAMS = 5_000.0
        private const val MAX_KCAL = 10_000.0

        private fun EstimatedItem.plausible() = grams > 0 && grams <= MAX_GRAMS && kcal in 0.0..MAX_KCAL &&
            listOf(proteinG, carbsG, fatG).all { it in 0.0..grams }

        private val UNITS = mapOf(
            "g" to FoodUnit.G,
            "ml" to FoodUnit.ML,
            "oz" to FoodUnit.OZ,
            "fl_oz" to FoodUnit.FLOZ_US,
            "cup" to FoodUnit.CUP_US,
            "tbsp" to FoodUnit.TBSP_US,
            "tsp" to FoodUnit.TSP_US,
            "piece" to FoodUnit.MEASURE,
        )

        private const val MEAL_SYSTEM =
            "You estimate what is on a photo of a meal for a food diary. List each food a person would log separately (for example " +
                "chicken, rice, sauce), with your best estimate of the portion as served: weight in grams, and the calories, " +
                "protein, carbohydrate and fat of that whole portion, not per 100 g. Include oil, butter, dressing and sauces you can " +
                "see or that the dish normally has. Judge size from plates, cutlery, packs and hands. If a pack shows its weight or " +
                "nutrition values, use them. A note may come with the photo: trust it about portion size, sharing and ingredients. " +
                "Use short plain names in the language of the note, English without one. confidence: high when food and amount are " +
                "clear, medium when the amount is uncertain, low when the food itself is. If there is no food, return an empty list."

        private val LABEL_SYSTEM =
            "You read the nutrition label on a food pack and copy its numbers exactly as printed. Never estimate or calculate: leave out " +
                "a nutrient you can't read. First pick the column: per 100 g or per 100 ml if there is one, otherwise per serving (not " +
                "per container, and as sold, not as prepared). quantity, unit and piece_name say what that column is for: 100 and g " +
                "for a per 100 g column; 2 and tbsp for “2 tbsp (32 g)”; 1, piece and bar for “1 bar (40 g)”. weight_g and " +
                "volume_ml are the amount printed in brackets, 0 when there is none. If the amount isn't readable, use quantity 0. " +
                "values holds one entry per nutrient of that column, in these units: " +
                Nutrient.entries.joinToString { "${it.name} ${it.unit}" } + ", SALT_G g. Energy only in kJ: divide by 4.184. " +
                "The row named salt goes in SALT_G, sodium in SODIUM. Skip nutrients given only as a percentage. If there is no label, return no values."

        private fun obj(vararg fields: Pair<String, Any>): Map<String, Any> = mapOf(
            "type" to "object",
            "properties" to mapOf(*fields),
            "required" to fields.map { it.first },
            "additionalProperties" to false,
        )

        private val NUMBER = mapOf("type" to "number")
        private val TEXT = mapOf("type" to "string")

        private val MEAL_SCHEMA = obj(
            "items" to mapOf(
                "type" to "array",
                "items" to obj(
                    "name" to TEXT,
                    "grams" to NUMBER,
                    "kcal" to NUMBER,
                    "protein_g" to NUMBER,
                    "carbs_g" to NUMBER,
                    "fat_g" to NUMBER,
                    "confidence" to mapOf("type" to "string", "enum" to listOf("high", "medium", "low")),
                ),
            ),
        )

        private val LABEL_SCHEMA = obj(
            "quantity" to NUMBER,
            "unit" to mapOf("type" to "string", "enum" to UNITS.keys.toList()),
            "piece_name" to TEXT,
            "weight_g" to NUMBER,
            "volume_ml" to NUMBER,
            "values" to mapOf(
                "type" to "array",
                "items" to obj(
                    "nutrient" to mapOf("type" to "string", "enum" to Nutrient.entries.map { it.name } + SALT),
                    "amount" to NUMBER,
                ),
            ),
        )
    }
}

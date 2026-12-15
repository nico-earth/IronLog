package app.ironlog.data.food

import androidx.room.withTransaction
import app.ironlog.data.backup.BAmountItem
import app.ironlog.data.backup.BFood
import app.ironlog.data.backup.BMealTemplate
import app.ironlog.data.backup.BMeasure
import app.ironlog.data.backup.BNutrition
import app.ironlog.data.backup.BRecipe
import app.ironlog.data.backup.NutritionBackup
import app.ironlog.data.db.IronLogDatabase
import app.ironlog.data.db.NutritionBackupDao
import app.ironlog.data.repo.TimeSource
import app.ironlog.domain.model.FoodSource
import app.ironlog.domain.model.MeasureSource
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * A recipe or meal template as a file for another phone (N11): `Chili.ironlog-food.json`. Only what's needed to cook or log
 * it: there is no field for diary entries, targets, profile or body weight, and traces of use (favourite, last amount, how
 * often, when) are blanked.
 */
@kotlinx.serialization.Serializable
data class BFoodShare(
    val format: String,
    val version: Int,
    val name: String,
    val foods: List<BFood> = emptyList(),
    val measures: List<BMeasure> = emptyList(),
    val recipes: List<BRecipe> = emptyList(),
    val templates: List<BMealTemplate> = emptyList(),
)

/** A received file, before anything is saved. */
data class SharePreview(
    val file: BFoodShare,
    val isTemplate: Boolean,
    /** "Beef mince", with whether this phone has it already. */
    val foods: List<Pair<String, Boolean>>,
    /** This phone has the recipe or template: importing would change nothing. */
    val isKnown: Boolean,
    /** Built-in foods this phone's version lacks; they'd be left out. */
    val missing: Int,
)

sealed interface ShareRead {
    data class Ok(val preview: SharePreview) : ShareRead
    data class Bad(val why: String) : ShareRead
}

@Singleton
class FoodShareRepository @Inject constructor(
    private val db: IronLogDatabase,
    private val dao: NutritionBackupDao,
    private val backup: NutritionBackup,
    private val foods: FoodRepository,
    private val time: TimeSource,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    // --- Sending ---

    suspend fun recipe(foodId: Long): BFoodShare? {
        val all = backup.export()
        val uuid = dao.foods().firstOrNull { it.id == foodId }?.uuid ?: return null
        val recipe = all.recipes.firstOrNull { it.foodUuid == uuid } ?: return null
        return share(all, all.foods.first { it.uuid == uuid }.name, listOf(uuid), recipe.ingredients, null)
    }

    suspend fun template(id: Long): BFoodShare? {
        val all = backup.export()
        val uuid = dao.templates().firstOrNull { it.id == id }?.uuid ?: return null
        val t = all.templates.firstOrNull { it.uuid == uuid } ?: return null
        val blank = t.copy(isFavorite = false, useCount = 0, lastUsedAt = null, sortOrder = 0, createdAt = 0, updatedAt = 0)
        return share(all, t.name, t.items.mapNotNull { it.food.uuid }, t.items, blank)
    }

    /** Everything [start] refers to, recipes inside recipes included. */
    private fun share(
        all: BNutrition,
        name: String,
        start: List<String>,
        items: List<BAmountItem>,
        template: BMealTemplate?,
    ): BFoodShare {
        val recipes = all.recipes.associateBy { it.foodUuid }
        val reached = LinkedHashSet<String>()
        val queue = ArrayDeque(start)
        val used = items.toMutableList()
        while (queue.isNotEmpty()) {
            val uuid = queue.removeFirst()
            if (!reached.add(uuid)) continue
            recipes[uuid]?.ingredients?.let { l ->
                used += l
                queue += l.mapNotNull { it.food.uuid }
            }
        }
        val usedMeasures = used.mapNotNull { it.measureUuid }.toSet()
        return BFoodShare(
            format = FORMAT,
            version = VERSION,
            name = name,
            foods = all.foods.filter { it.uuid in reached && it.source != FoodSource.GENERIC }.map { it.blank() },
            // Built-in foods travel without their measures, except one of your own that the recipe uses.
            measures = all.measures.filter { it.food.uuid in reached || (it.source != MeasureSource.SEED && it.uuid in usedMeasures) }
                .map { it.copy(createdAt = 0, updatedAt = 0) },
            recipes = all.recipes.filter { it.foodUuid in reached }.map { it.copy(isArchived = false, createdAt = 0, updatedAt = 0) },
            templates = listOfNotNull(template),
        )
    }

    private fun BFood.blank() = copy(
        isFavorite = false,
        isHidden = false,
        lastUnit = null,
        fetchedAt = null,
        deletedAt = null,
        createdAt = 0,
        updatedAt = 0,
    )

    fun text(s: BFoodShare): String = json.encodeToString(BFoodShare.serializer(), s)

    // --- Receiving ---

    suspend fun read(text: String): ShareRead {
        val s = try {
            json.decodeFromString(BFoodShare.serializer(), text)
        } catch (_: SerializationException) {
            return ShareRead.Bad(NOT_OURS)
        } catch (_: IllegalArgumentException) {
            return ShareRead.Bad(NOT_OURS)
        }
        if (s.format != FORMAT) return ShareRead.Bad(NOT_OURS)
        if (s.version > VERSION) return ShareRead.Bad("This file comes from a newer IronLog. Update the app on this phone first.")
        if (!s.isSound()) return ShareRead.Bad("This file is damaged. Ask for it again.")
        val local = dao.foods()
        val uuids = local.filter { it.deletedAt == null }.map { it.uuid }.toSet()
        val barcodes = local.filter { it.deletedAt == null }.mapNotNull { it.barcode }.toSet()
        val builtIn = local.mapNotNull { f -> f.sourceId.takeIf { f.source == FoodSource.GENERIC } }.toSet()
        val template = s.templates.singleOrNull()
        val known = if (template != null) dao.templates().any { it.uuid == template.uuid } else mainFood(s) in uuids
        val needed = (s.recipes.flatMap { it.ingredients } + s.templates.flatMap { it.items }).mapNotNull { it.food.sourceId }.toSet()
        val foods = s.foods.filter { template != null || it.uuid != mainFood(s) }.map {
            it.name to
                (it.uuid in uuids || it.barcode in barcodes)
        }
        return ShareRead.Ok(SharePreview(s, template != null, foods, known, (needed - builtIn).size))
    }

    /** The shared recipe is the one no other recipe of the file uses. */
    private fun mainFood(s: BFoodShare): String? {
        val inner = s.recipes.flatMap { r -> r.ingredients.mapNotNull { it.food.uuid } }.toSet()
        return s.recipes.firstOrNull { it.foodUuid !in inner }?.foodUuid
    }

    private fun BFoodShare.isSound(): Boolean {
        val amounts = recipes.flatMap { it.ingredients } + templates.flatMap { it.items }
        fun ok(vararg v: Double?) = v.all { it == null || it in 0.0..MAX }
        return recipes.size + templates.size > 0 && templates.size <= 1 && foods.size <= MAX_ROWS && amounts.size <= MAX_ROWS &&
            measures.size <= MAX_ROWS && (templates.isNotEmpty() || mainFood(this) != null) &&
            foods.all {
                it.name.isNotBlank() && ok(it.kcal, it.proteinG, it.carbsG, it.fatG, it.fibreG, it.sugarG, it.satFatG, it.saltG)
            } &&
            measures.all { ok(it.grams, it.ml, it.unitQty) } &&
            amounts.all { ok(it.enteredQty, it.amountG, it.amountMl) } &&
            recipes.all { r -> r.portions > 0 && ok(r.portions, r.cookedWeightG) && foods.any { it.uuid == r.foodUuid } }
    }

    /**
     * Adds what this phone doesn't have: same uuid or barcode = the food that's here is used and left as it is. Recipes then
     * count with this phone's foods.
     */
    suspend fun import(p: SharePreview): Unit = db.withTransaction {
        val now = time.now()
        val s = p.file
        // Built-in foods can't come from outside: they'd replace this phone's values.
        val incoming = s.foods.filter { it.source != FoodSource.GENERIC }.map { it.blank().copy(createdAt = now, updatedAt = now) }
        backup.import(
            BNutrition(
                foods = incoming,
                measures = s.measures.map { it.copy(createdAt = now, updatedAt = now) },
                recipes = s.recipes.map { it.copy(isArchived = false, createdAt = now, updatedAt = now) },
                templates = s.templates.map { it.copy(createdAt = now, updatedAt = now) },
            ),
            merge = true,
        )
        val sent = incoming.map { it.uuid }.toSet()
        val here = dao.foods().filter { it.uuid in sent }
        // Deleted here earlier, now wanted again.
        here.filter { it.deletedAt != null }.forEach { dao.updateFood(it.copy(deletedAt = null, updatedAt = now)) }
        val recipes = s.recipes.map { it.foodUuid }.toSet()
        foods.refreshRecipes(here.filter { it.uuid in recipes }.map { it.id })
    }

    companion object {
        const val FORMAT = "ironlog-food"
        const val VERSION = 1
        const val EXTENSION = ".ironlog-food.json"

        /** Far above any recipe; keeps a wrong file from filling the memory. */
        const val MAX_BYTES = 2 * 1024 * 1024
        private const val MAX_ROWS = 2_000
        private const val MAX = 1e7
        private const val NOT_OURS = "This isn't a recipe or template from IronLog."
    }
}

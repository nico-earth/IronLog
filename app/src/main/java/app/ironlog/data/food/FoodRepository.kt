package app.ironlog.data.food

import androidx.room.withTransaction
import app.ironlog.data.db.FoodEntity
import app.ironlog.data.db.FoodLogEntity
import app.ironlog.data.db.FoodMeasureEntity
import app.ironlog.data.db.IronLogDatabase
import app.ironlog.data.db.NutritionDao
import app.ironlog.data.db.RecipeEntity
import app.ironlog.data.db.RecipeIngredientEntity
import app.ironlog.data.off.OffClient
import app.ironlog.data.off.OffProduct
import app.ironlog.data.off.OffResult
import app.ironlog.data.repo.TimeSource
import app.ironlog.di.AppScope
import app.ironlog.domain.calc.Barcodes
import app.ironlog.domain.calc.FoodSearch
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.calc.FoodUse
import app.ironlog.domain.calc.IngredientAmount
import app.ironlog.domain.calc.Micros
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.calc.ParsedServing
import app.ironlog.domain.calc.RecipeMath
import app.ironlog.domain.calc.ResolvedAmount
import app.ironlog.domain.calc.SearchableFood
import app.ironlog.domain.calc.TypedAmount
import app.ironlog.domain.calc.get
import app.ironlog.domain.model.FoodBasis
import app.ironlog.domain.model.FoodRegion
import app.ironlog.domain.model.FoodSource
import app.ironlog.domain.model.FoodUnit
import app.ironlog.domain.model.MeasureKind
import app.ironlog.domain.model.MeasureSource
import app.ironlog.domain.model.Nutrient
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn

/** Everything the food form edits. [id] 0 = new. [servings] are added as measures (label servings give the density). */
data class FoodDraft(
    val id: Long = 0,
    val name: String,
    val brand: String? = null,
    val barcode: String? = null,
    val basis: FoodBasis = FoodBasis.PER_100G,
    val per100: Nutrients,
    val servings: List<ParsedServing> = emptyList(),
)

data class RecipeDraft(
    /** The recipe's food id; 0 = new. */
    val foodId: Long = 0,
    val name: String,
    val portions: Double,
    val cookedQty: Double? = null,
    val cookedUnit: FoodUnit? = null,
    val notes: String? = null,
    val ingredients: List<FoodPick>,
)

/** Result of a barcode (N3.4). */
sealed interface ScanResult {
    data class Found(val foodId: Long, val fromCache: Boolean) : ScanResult

    /** OFF knows it but kcal or protein is missing: the form opens with what there is. */
    data class Incomplete(val product: OffProduct) : ScanResult
    data class NotFound(val barcode: String) : ScanResult

    /** Offline, slow-down or lookups off: create it by hand or retry later. */
    data class Unavailable(val barcode: String, val reason: String, val canRetry: Boolean) : ScanResult
    data object Invalid : ScanResult
}

/** Foods, measures and recipes (N2–N5). Every food once seen stays on the phone and works offline. */
@Singleton
class FoodRepository @Inject constructor(
    private val db: IronLogDatabase,
    private val dao: NutritionDao,
    private val off: OffClient,
    private val time: TimeSource,
    @AppScope scope: CoroutineScope,
) {
    /** Search index with every name pre-split into words, so a keystroke only compares strings. */
    val index: Flow<List<SearchableFood>> = dao.observeFoodNames().distinctUntilChanged().conflate()
        .map { rows -> rows.map { SearchableFood(it.id, it.name, it.brand, it.aliases, it.source, it.isFavorite, it.isArchived) } }
        .shareIn(scope, SharingStarted.WhileSubscribed(INDEX_KEEP_MS), replay = 1)

    fun uses(): Flow<List<FoodUse>> =
        dao.observeUses(time.now() - NINETY_DAYS_MS).map { l -> l.map { FoodUse(it.foodId, it.slotId, it.lastAt, it.count90) } }

    suspend fun detail(id: Long): FoodDetail? = dao.food(id)?.let { FoodDetail(it, dao.measures(id)) }

    fun observeDetail(id: Long): Flow<FoodDetail?> =
        combine(dao.observeFood(id), dao.observeMeasures(id)) { f, m -> f?.let { FoodDetail(it, m) } }

    /** In the order of [ids]. */
    suspend fun details(ids: List<Long>): List<FoodDetail> {
        if (ids.isEmpty()) return emptyList()
        val foods = dao.foods(ids).associateBy { it.id }
        val measures = dao.measuresOf(ids).groupBy { it.foodId }
        return ids.mapNotNull { id -> foods[id]?.let { FoodDetail(it, measures[id].orEmpty()) } }
    }

    suspend fun lastLogs(ids: List<Long>): Map<Long, FoodLogEntity> =
        if (ids.isEmpty()) emptyMap() else dao.lastLogs(ids).associateBy { it.foodId ?: 0 }

    /** The last amount used for this food, else its default serving, else 100 g (N2.7). */
    suspend fun defaultAmount(d: FoodDetail): TypedAmount {
        val last = dao.lastLog(d.id)?.typed()?.takeIf { FoodUnits.resolve(d.spec, it) != null }
        return last ?: FoodUnits.defaultAmount(d.spec)
    }

    suspend fun setFavourite(id: Long, on: Boolean) = dao.setFavourite(id, on)

    /** Soft delete: past entries still refer to it. */
    suspend fun delete(id: Long) = setDeleted(id, time.now())

    suspend fun restore(id: Long) = setDeleted(id, null)

    private suspend fun setDeleted(id: Long, at: Long?) {
        dao.food(id)?.let { dao.updateFood(it.copy(deletedAt = at, updatedAt = time.now())) }
    }

    suspend fun byBarcode(code: String): FoodEntity? = dao.foodByBarcode(code)

    // --- Saving foods ---

    suspend fun save(d: FoodDraft): Long = db.withTransaction {
        val now = time.now()
        val old = if (d.id == 0L) null else dao.food(d.id)
        val id = if (old == null) {
            dao.insertFood(
                blank(d.name, FoodSource.CUSTOM, now).copy(brand = d.brand.clean(), barcode = d.barcode.clean(), basis = d.basis)
                    .withNutrients(d.per100),
            )
        } else {
            dao.updateFood(
                old.copy(
                    name = d.name.trim(),
                    brand = d.brand.clean(),
                    barcode = d.barcode.clean(),
                    basis = d.basis,
                    isUserEdited = old.isUserEdited || old.source != FoodSource.CUSTOM,
                    dataQuality = null,
                    updatedAt = now,
                ).withNutrients(d.per100),
            )
            old.id
        }
        addServings(id, d.servings, MeasureSource.LABEL, now)
        recomputeRecipesUsing(id)
        id
    }

    private fun blank(name: String, source: FoodSource, now: Long) = FoodEntity(
        uuid = newUuid(),
        name = name.trim(),
        source = source,
        kcal = 0.0,
        proteinG = 0.0,
        carbsG = 0.0,
        fatG = 0.0,
        createdAt = now,
        updatedAt = now,
    )

    private fun String?.clean(): String? = this?.trim()?.ifBlank { null }

    private fun ParsedServing.toEntity(foodId: Long, source: MeasureSource, default: Boolean, now: Long) = FoodMeasureEntity(
        uuid = newUuid(),
        foodId = foodId,
        label = label,
        kind = kind,
        unit = unit,
        unitQty = unitQty,
        grams = grams,
        ml = ml,
        isDefault = default,
        source = source,
        createdAt = now,
        updatedAt = now,
    )

    /** "1 serving (100.0g)" and "1 serving (100g)" are the same one. */
    private fun String.plain() = replace(TRAILING_ZEROS, "")

    private suspend fun addServings(foodId: Long, servings: List<ParsedServing>, source: MeasureSource, now: Long) {
        val existing = dao.measures(foodId)
        var hasDefault = existing.any { it.isDefault }
        for (s in servings) {
            if (existing.any {
                    it.label.plain().equals(s.label.plain(), ignoreCase = true) && it.grams == s.grams && it.ml == s.ml
                }
            ) {
                continue
            }
            dao.insertMeasure(s.toEntity(foodId, source, !hasDefault, now))
            hasDefault = true
        }
    }

    /** Adds a measure, or fixes the amount of an existing one (kept under its id, so templates follow it). */
    suspend fun saveMeasure(foodId: Long, measureId: Long?, s: ParsedServing): Long = db.withTransaction {
        val now = time.now()
        val old = dao.measures(foodId).firstOrNull { it.id == measureId }
        val id = if (old == null) {
            dao.insertMeasure(s.toEntity(foodId, MeasureSource.USER, false, now))
        } else {
            dao.updateMeasure(old.copy(label = s.label, grams = s.grams, ml = s.ml, source = MeasureSource.USER, updatedAt = now))
            old.id
        }
        recomputeRecipesUsing(foodId)
        id
    }

    /** "1 cup weighs 158 g", asked once per food (N13.4 step 6); its density then covers every other volume unit. */
    suspend fun setVolumeWeight(foodId: Long, unit: FoodUnit, grams: Double): Long =
        saveMeasure(foodId, null, ParsedServing("1 ${unit.short}", MeasureKind.VOLUME, unit, 1.0, grams, unit.factor))

    /** What one [unit] of similar USDA foods weighs: hints for that question. */
    suspend fun similarWeights(d: FoodDetail, unit: FoodUnit): List<Pair<String, Int>> {
        val all = index.first().filter { it.source == FoodSource.GENERIC }
        val words = FoodSearch.tokens(d.food.name).filter { it.length >= MIN_WORD }
        // Foods sharing the most words with this one first.
        val ids = all.map { f -> f to words.count { w -> f.nameWords.any { it.startsWith(w) } } }.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<SearchableFood, Int>> { it.second }.thenBy { it.first.nameWords.size })
            .take(SIMILAR).map { it.first.id }
        return details(ids).mapNotNull { f ->
            FoodUnits.resolve(f.spec, TypedAmount(1.0, unit))?.grams?.let { f.food.name to it.roundToInt() }
        }.distinctBy { it.second }.take(HINTS)
    }

    /** The user said this drink is like water: 1 g = 1 ml, marked approximate. */
    suspend fun setWaterLike(foodId: Long) {
        dao.food(foodId)?.let { dao.updateFood(it.copy(densityGPerMl = 1.0, updatedAt = time.now())) }
    }

    suspend fun deleteMeasure(foodId: Long, id: Long) = db.withTransaction {
        dao.freezeTemplateItems(id)
        dao.freezeIngredients(id)
        dao.deleteMeasure(id)
        recomputeRecipesUsing(foodId)
    }

    // --- Open Food Facts ---

    /** Cache first, so a known product never touches the network (N3.4). */
    suspend fun lookup(raw: String, upcE: Boolean = false): ScanResult {
        val code = Barcodes.normalise(raw, upcE) ?: return ScanResult.Invalid
        dao.foodByBarcode(code)?.let { return ScanResult.Found(it.id, fromCache = true) }
        return when (val r = off.product(code)) {
            is OffResult.Ok -> {
                val p = r.value.copy(code = code)
                if (p.isUsable) ScanResult.Found(saveProduct(p), fromCache = false) else ScanResult.Incomplete(p)
            }
            OffResult.NotFound -> ScanResult.NotFound(code)
            OffResult.Failed -> ScanResult.Unavailable(code, "No answer from Open Food Facts", canRetry = true)
            OffResult.SlowDown -> ScanResult.Unavailable(code, "Too many lookups at once, wait a minute", canRetry = true)
            OffResult.Disabled -> ScanResult.Unavailable(code, "Online food lookups are off in Settings", canRetry = false)
        }
    }

    suspend fun searchOnline(words: String, region: FoodRegion?): OffResult<List<OffProduct>> = off.search(words, region)

    /** A product becomes a food only once picked (N2.4). An existing food with its barcode is kept as it is. */
    suspend fun saveProduct(p: OffProduct): Long = db.withTransaction {
        dao.foodByBarcode(p.code)?.let { return@withTransaction it.id }
        val now = time.now()
        val id = dao.insertFood(
            blank(p.name, FoodSource.OFF, now).copy(
                brand = p.brand,
                barcode = p.code.ifBlank { null },
                sourceId = p.code,
                basis = p.basis,
                fetchedAt = now,
                dataQuality = p.quality,
            ).withNutrients(p.per100),
        )
        addServings(id, listOfNotNull(p.serving), MeasureSource.OFF, now)
        id
    }

    /** "Refresh from Open Food Facts": never overwrites values the user corrected. Returns what happened, for a snackbar. */
    suspend fun refresh(id: Long): String {
        val f = dao.food(id)
        val code = f?.barcode ?: return "No barcode"
        if (f.isUserEdited) return "You edited this food, so it was left as it is"
        return when (val r = off.product(code)) {
            is OffResult.Ok -> if (r.value.isUsable) {
                applyRefresh(f, r.value)
                "Updated from Open Food Facts"
            } else {
                "Open Food Facts has no calories or protein for it"
            }
            OffResult.NotFound -> "Not in Open Food Facts"
            OffResult.SlowDown -> "Too many lookups at once, wait a minute"
            OffResult.Disabled -> "Online food lookups are off in Settings"
            OffResult.Failed -> "No answer from Open Food Facts"
        }
    }

    private suspend fun applyRefresh(f: FoodEntity, p: OffProduct) = db.withTransaction {
        val now = time.now()
        dao.updateFood(
            f.copy(name = p.name, brand = p.brand, basis = p.basis, dataQuality = p.quality, fetchedAt = now, updatedAt = now)
                .withNutrients(p.per100),
        )
        addServings(f.id, listOfNotNull(p.serving), MeasureSource.OFF, now)
        recomputeRecipesUsing(f.id)
        fillMicros()
    }

    // --- Recipes (N5.2) ---

    suspend fun recipe(foodId: Long): RecipeDraft? {
        val food = dao.food(foodId) ?: return null
        val r = dao.recipeOfFood(foodId) ?: return null
        val picks = r.ingredients.sortedBy { it.sortOrder }
            .map { FoodPick(it.foodId, TypedAmount(it.enteredQty, it.enteredUnit, it.measureId)) }
        return RecipeDraft(
            foodId,
            food.name,
            r.recipe.portions,
            r.recipe.cookedWeightQty,
            r.recipe.cookedWeightUnit,
            r.recipe.notes,
            picks,
        )
    }

    /** Null if an ingredient would make the recipe contain itself. */
    suspend fun saveRecipe(d: RecipeDraft): Long? = db.withTransaction {
        val uses = dao.recipes().associate { r -> r.recipe.foodId to r.ingredients.map { it.foodId } }
        if (d.foodId != 0L && d.ingredients.any { RecipeMath.wouldCycle(d.foodId, it.foodId, uses) }) return@withTransaction null
        val now = time.now()
        val foodId = if (d.foodId == 0L) {
            dao.insertFood(blank(d.name, FoodSource.RECIPE, now))
        } else {
            dao.food(d.foodId)?.let { dao.updateFood(it.copy(name = d.name.trim(), updatedAt = now)) }
            d.foodId
        }
        val old = dao.recipeOfFood(foodId)?.recipe
        val row = RecipeEntity(
            id = old?.id ?: 0,
            uuid = old?.uuid ?: newUuid(),
            foodId = foodId,
            portions = d.portions,
            cookedWeightG = d.cookedQty?.let { it * (d.cookedUnit ?: FoodUnit.G).factor },
            cookedWeightQty = d.cookedQty,
            cookedWeightUnit = d.cookedUnit,
            notes = d.notes.clean(),
            isArchived = old?.isArchived ?: false,
            createdAt = old?.createdAt ?: now,
            updatedAt = now,
        )
        val id = if (old == null) dao.insertRecipe(row) else row.id.also { dao.updateRecipe(row) }
        dao.deleteIngredients(id)
        val foods = details(d.ingredients.map { it.foodId }.distinct()).associateBy { it.id }
        dao.insertIngredients(
            d.ingredients.mapIndexed { i, p ->
                val amount = foods[p.foodId]?.let { FoodUnits.resolve(it.spec, p.amount) }
                RecipeIngredientEntity(
                    uuid = newUuid(),
                    recipeId = id,
                    foodId = p.foodId,
                    enteredQty = p.amount.qty,
                    enteredUnit = p.amount.unit,
                    measureId = p.amount.measureId,
                    amountG = amount?.grams,
                    amountMl = amount?.ml,
                    sortOrder = i,
                )
            },
        )
        recompute(foodId)
        recomputeRecipesUsing(foodId)
        foodId
    }

    /** Writes a recipe's per-100 g values and its "1 portion" measure from its ingredients as they are now. */
    private suspend fun recompute(foodId: Long) {
        val food = dao.food(foodId) ?: return
        val r = dao.recipeOfFood(foodId) ?: return
        val foods = details(r.ingredients.map { it.foodId }.distinct()).associateBy { it.id }
        val amounts = r.ingredients.mapNotNull { i ->
            foods[i.foodId]?.let { f ->
                val current = FoodUnits.resolve(f.spec, TypedAmount(i.enteredQty, i.enteredUnit, i.measureId))
                IngredientAmount(f.spec, current ?: ResolvedAmount(i.amountG, i.amountMl))
            }
        }
        val t = RecipeMath.totals(amounts, r.recipe.portions, r.recipe.cookedWeightG)
        val now = time.now()
        dao.updateFood(food.withNutrients(t.per100).copy(updatedAt = now))
        val portion = dao.measures(foodId).firstOrNull { it.source == MeasureSource.RECIPE_PORTION }
        if (portion == null) {
            val serving = ParsedServing("1 portion", MeasureKind.COUNT, grams = t.portionG)
            dao.insertMeasure(serving.toEntity(foodId, MeasureSource.RECIPE_PORTION, true, now))
        } else {
            dao.updateMeasure(portion.copy(grams = t.portionG, updatedAt = now))
        }
    }

    /** Recipes follow their ingredients, recipes inside recipes included. Saving refuses cycles; [seen] is a safety net. */
    private suspend fun recomputeRecipesUsing(foodId: Long, seen: MutableSet<Long> = mutableSetOf()) {
        if (!seen.add(foodId)) return
        for (r in dao.recipes().filter { r -> r.ingredients.any { it.foodId == foodId } }) {
            recompute(r.recipe.foodId)
            recomputeRecipesUsing(r.recipe.foodId, seen)
        }
    }

    /** An archived recipe stays in the diary, in templates and in other recipes; it only leaves the lists (N5.5). */
    suspend fun setArchived(foodId: Long, on: Boolean) = dao.setArchived(foodId, on, time.now())

    /** Values of recipes that just came in from a file, from their ingredients as this phone has them. */
    suspend fun refreshRecipes(foodIds: List<Long>) = db.withTransaction {
        for (id in foodIds) {
            recompute(id)
            recomputeRecipesUsing(id)
        }
    }

    // --- "Also update entries from the last 7 days" (N5.4) ---

    private fun weekAgo(): String = Instant.ofEpochMilli(time.now()).atZone(time.zone()).toLocalDate().minusDays(RECENT_DAYS).toString()

    /** How many entries of the last 7 days no longer match the food. */
    suspend fun outdatedLogs(foodId: Long): Int = outdated(foodId).size

    suspend fun updateRecentLogs(foodId: Long) = db.withTransaction { dao.updateLogs(outdated(foodId)) }

    private suspend fun outdated(foodId: Long): List<FoodLogEntity> {
        val d = detail(foodId) ?: return emptyList()
        return dao.logsOfFoodSince(foodId, weekAgo()).mapNotNull { l ->
            val amount = FoodUnits.resolve(d.spec, l.typed()) ?: ResolvedAmount(l.amountG, l.amountMl, l.conversionNote)
            val n = FoodUnits.nutrients(d.spec, amount)
            if (same(n, l.nutrients())) return@mapNotNull null
            l.withNutrients(n).copy(
                name = d.food.name,
                amountG = amount.grams,
                amountMl = amount.ml,
                conversionNote = amount.note,
                updatedAt = time.now(),
            )
        }
    }

    private fun same(a: Nutrients, b: Nutrients) = Nutrient.entries.all { n ->
        val x = a[n]
        val y = b[n]
        if (x == null || y == null) x == y else abs(x - y) < SAME
    }

    /**
     * Vitamins and minerals for recipes and entries made before their foods had them. Only fills gaps: values an entry
     * already has are never touched. Cheap when there is nothing to do, so it runs at every launch.
     */
    suspend fun fillMicros(): Unit = db.withTransaction {
        for (id in dao.recipesWithoutMicros()) {
            recompute(id)
            recomputeRecipesUsing(id)
        }
        val logs = dao.logsWithoutMicros()
        if (logs.isEmpty()) return@withTransaction
        val foods = logs.mapNotNull { it.foodId }.distinct().chunked(SQL_VARS).flatMap { details(it) }.associateBy { it.id }
        dao.updateLogs(
            logs.mapNotNull { l ->
                val spec = foods[l.foodId]?.spec ?: return@mapNotNull null
                val n = FoodUnits.nutrients(spec, ResolvedAmount(l.amountG, l.amountMl))
                l.copy(micros = Micros.encode(n.micros)).takeIf {
                    (
                        if (spec.basis ==
                            FoodBasis.PER_100G
                        ) {
                            l.amountG
                        } else {
                            l.amountMl
                        }
                        ) != null
                }
            },
        )
    }

    private fun newUuid() = UUID.randomUUID().toString()

    private companion object {
        const val NINETY_DAYS_MS = 90L * 24 * 60 * 60 * 1000
        const val INDEX_KEEP_MS = 60_000L
        const val RECENT_DAYS = 6L
        const val SAME = 1e-6
        val TRAILING_ZEROS = Regex("""\.0+(?!\d)""")
        const val SQL_VARS = 500
        const val MIN_WORD = 3
        const val SIMILAR = 40
        const val HINTS = 3
    }
}

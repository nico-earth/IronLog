package app.ironlog.data.backup

import app.ironlog.data.db.FoodEntity
import app.ironlog.data.db.FoodLogEntity
import app.ironlog.data.db.FoodMeasureEntity
import app.ironlog.data.db.MealSlotEntity
import app.ironlog.data.db.MealTemplateEntity
import app.ironlog.data.db.MealTemplateItemEntity
import app.ironlog.data.db.NutritionBackupDao
import app.ironlog.data.db.NutritionDayEntity
import app.ironlog.data.db.NutritionTargetEntity
import app.ironlog.data.db.RecipeEntity
import app.ironlog.data.db.RecipeIngredientEntity
import app.ironlog.data.seed.FoodSeedRepository
import app.ironlog.domain.model.FoodSettings
import app.ironlog.domain.model.FoodSource
import app.ironlog.domain.model.MeasureSource
import app.ironlog.domain.model.NutritionProfile
import java.time.DayOfWeek
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The meal logger part of backups (MEAL-LOGGER-SPEC N9): called by [BackupRepository] inside its transaction, so the
 * manual export, the scheduled auto-backup and restore all carry food data the same way as workouts.
 * Bundled USDA foods are not exported (N9.3); everything pointing at them uses their `sourceId`.
 */
@Singleton
class NutritionBackup @Inject constructor(
    private val dao: NutritionBackupDao,
    private val seed: FoodSeedRepository,
) {
    suspend fun export(): BNutrition {
        val foods = dao.foods()
        val ref = foods.associate { f -> f.id to f.ref() }
        // A seed food the user edited travels whole (the user's corrections), untouched ones only as their favourite state.
        val exported = foods.filter { it.source != FoodSource.GENERIC || it.isUserEdited }
        val exportedIds = exported.map { it.id }.toSet()
        val measures = dao.measures()
        val measureUuid = measures.associate { it.id to it.uuid }
        val slotUuid = dao.slots().associate { it.id to it.uuid }
        val templateUuid = dao.templates().associate { it.id to it.uuid }
        val ingredients = dao.ingredients().groupBy { it.recipeId }
        val items = dao.templateItems().groupBy { it.templateId }
        return BNutrition(
            foods = exported.map { it.toBackup() },
            measures = measures.filter { it.foodId in exportedIds || it.source != MeasureSource.SEED }.mapNotNull { m ->
                ref[m.foodId]?.let { m.toBackup(it) }
            },
            seedFoodState = foods.filter {
                it.source == FoodSource.GENERIC && !it.isUserEdited && (it.isFavorite || it.isHidden || it.lastUnit != null)
            }.mapNotNull { f -> f.sourceId?.let { BSeedFoodState(it, f.isFavorite, f.isHidden, f.lastUnit) } },
            recipes = dao.recipes().mapNotNull { r ->
                val food = foods.firstOrNull { it.id == r.foodId } ?: return@mapNotNull null
                BRecipe(
                    r.uuid, food.uuid, r.portions, r.cookedWeightG, r.cookedWeightQty, r.cookedWeightUnit, r.notes, r.isArchived,
                    ingredients[r.id].orEmpty().mapNotNull { i ->
                        ref[i.foodId]?.let {
                            BAmountItem(
                                i.uuid,
                                it,
                                i.enteredQty,
                                i.enteredUnit,
                                i.measureId?.let(measureUuid::get),
                                i.amountG,
                                i.amountMl,
                                i.sortOrder
                            )
                        }
                    },
                    r.createdAt,
                    r.updatedAt,
                )
            },
            mealSlots = dao.slots().map { BMealSlot(it.uuid, it.name, it.sortOrder, it.isActive, it.createdAt, it.updatedAt) },
            logs = dao.logs().mapNotNull { l ->
                val slot = slotUuid[l.mealSlotId] ?: return@mapNotNull null
                BFoodLog(
                    l.uuid, l.date, l.zoneId, slot, l.foodId?.let(ref::get), l.name, l.brand, l.enteredQty, l.enteredUnit,
                    l.measureId?.let(measureUuid::get), l.measureLabel, l.amountG, l.amountMl, l.conversionNote, l.kcal, l.proteinG,
                    l.carbsG, l.fatG, l.fibreG, l.sugarG, l.satFatG, l.saltG, l.micros, l.method, l.templateId?.let(templateUuid::get),
                    l.sortOrder, l.note, l.createdAt, l.updatedAt,
                )
            },
            templates = dao.templates().map { t ->
                BMealTemplate(
                    t.uuid, t.name, t.defaultMealSlotId?.let(slotUuid::get), t.isFavorite, t.useCount, t.lastUsedAt, t.sortOrder,
                    items[t.id].orEmpty().mapNotNull { i ->
                        ref[i.foodId]?.let {
                            BAmountItem(
                                i.uuid,
                                it,
                                i.enteredQty,
                                i.enteredUnit,
                                i.measureId?.let(measureUuid::get),
                                i.amountG,
                                i.amountMl,
                                i.sortOrder
                            )
                        }
                    },
                    t.createdAt,
                    t.updatedAt,
                )
            },
            targets = dao.targets().map {
                BNutritionTarget(
                    it.uuid, it.effectiveFrom, it.kcal, it.proteinG, it.carbsG, it.fatG, it.fibreG, it.origin, it.inputsJson, it.createdAt,
                )
            },
            days = dao.days().map { BNutritionDay(it.date, it.trainingDayOverride, it.waterMl, it.note, it.updatedAt) },
        )
    }

    /** Replace-all: empties the diary and the user's foods, keeps the bundled seed (it ships in the APK). */
    suspend fun clear() {
        dao.clearLogs()
        dao.clearTemplates()
        dao.clearRecipes()
        dao.clearSlots()
        dao.clearTargets()
        dao.clearDays()
        dao.clearUserMeasures()
        dao.clearUserFoods()
        dao.resetSeedFoodState()
    }

    /**
     * Imports [n] (null = a backup from before the meal logger). Merge skips rows whose uuid exists, and maps a food
     * onto a local one with the same barcode and a meal slot onto a local one with the same name. Returns the number
     * of diary entries added.
     */
    suspend fun import(n: BNutrition?, merge: Boolean): Int {
        seed.ensureSeeded(withSlots = false) // the seed foods, to re-link logs that point at them
        val added = if (n == null) 0 else Restore(n, merge).run()
        seed.ensureSeeded() // a backup without meal slots (or from before the meal logger) still leaves the four defaults
        return added
    }

    /** One restore, step by step; each step maps backup uuids to the new local ids for the next ones. */
    private inner class Restore(private val n: BNutrition, private val merge: Boolean) {
        private val foodByUuid = HashMap<String, Long>()
        private val seedBySourceId = HashMap<String, Long>()
        private val measureByUuid = HashMap<String, Long>()
        private val slotByUuid = HashMap<String, Long>()
        private val templateByUuid = HashMap<String, Long>()

        suspend fun run(): Int {
            foods()
            seedFoodState()
            measures()
            recipes()
            slots()
            templates()
            val added = logs()
            targetsAndDays()
            return added
        }

        private fun food(r: BFoodRef?): Long? = r?.uuid?.let(foodByUuid::get) ?: r?.sourceId?.let(seedBySourceId::get)

        private suspend fun foods() {
            val foods = dao.foods()
            foods.forEach { foodByUuid[it.uuid] = it.id }
            foods.filter { it.source == FoodSource.GENERIC }.forEach { f -> f.sourceId?.let { seedBySourceId[it] = f.id } }
            val uuidById = foods.associate { it.id to it.uuid }
            val byBarcode = foods.filter { it.barcode != null && it.deletedAt == null }.associate { it.barcode to it.id }
            for (f in n.foods) {
                if (f.uuid in foodByUuid) continue
                val seedRow = f.sourceId?.takeIf { f.source == FoodSource.GENERIC }?.let(seedBySourceId::get)
                val sameBarcode = f.barcode?.let(byBarcode::get)
                foodByUuid[f.uuid] = when {
                    seedRow != null -> seedRow.also { id -> dao.updateFood(f.toEntity(id, uuidById.getValue(id))) }
                    merge && sameBarcode != null -> sameBarcode
                    else -> dao.insertFood(f.toEntity())
                }
            }
        }

        private suspend fun seedFoodState() {
            if (n.seedFoodState.isEmpty()) return
            val byId = dao.foods().associateBy { it.id }
            for (s in n.seedFoodState) {
                val f = seedBySourceId[s.sourceId]?.let(byId::get) ?: continue
                dao.updateFood(f.copy(isFavorite = s.isFavorite, isHidden = s.isHidden, lastUnit = s.lastUnit))
            }
        }

        private suspend fun measures() {
            dao.measures().forEach { measureByUuid[it.uuid] = it.id }
            for (m in n.measures) {
                if (m.uuid in measureByUuid) continue
                val foodId = food(m.food) ?: continue
                measureByUuid[m.uuid] = dao.insertMeasure(
                    FoodMeasureEntity(
                        uuid = m.uuid, foodId = foodId, label = m.label, kind = m.kind, unit = m.unit, unitQty = m.unitQty,
                        grams = m.grams, ml = m.ml, isDefault = m.isDefault, source = m.source, createdAt = m.createdAt,
                        updatedAt = m.updatedAt,
                    ),
                )
            }
        }

        private suspend fun recipes() {
            val local = dao.recipes().map { it.uuid }.toSet()
            for (r in n.recipes) {
                if (r.uuid in local) continue
                val foodId = foodByUuid[r.foodUuid] ?: continue
                val id = dao.insertRecipe(
                    RecipeEntity(
                        uuid = r.uuid, foodId = foodId, portions = r.portions, cookedWeightG = r.cookedWeightG,
                        cookedWeightQty = r.cookedWeightQty, cookedWeightUnit = r.cookedWeightUnit, notes = r.notes,
                        isArchived = r.isArchived, createdAt = r.createdAt, updatedAt = r.updatedAt,
                    ),
                )
                dao.insertIngredients(
                    r.ingredients.mapNotNull { i ->
                        food(i.food)?.let {
                            RecipeIngredientEntity(
                                uuid = i.uuid, recipeId = id, foodId = it, enteredQty = i.enteredQty, enteredUnit = i.enteredUnit,
                                measureId = i.measureUuid?.let(measureByUuid::get), amountG = i.amountG, amountMl = i.amountMl,
                                sortOrder = i.sortOrder,
                            )
                        }
                    },
                )
            }
        }

        private suspend fun slots() {
            val local = dao.slots()
            local.forEach { slotByUuid[it.uuid] = it.id }
            val byName = local.associate { it.name.lowercase() to it.id }
            for (s in n.mealSlots) {
                if (s.uuid in slotByUuid) continue
                val sameName = if (merge) byName[s.name.lowercase()] else null
                slotByUuid[s.uuid] = sameName ?: dao.insertSlot(
                    MealSlotEntity(
                        uuid = s.uuid,
                        name = s.name,
                        sortOrder = s.sortOrder,
                        isActive = s.isActive,
                        createdAt = s.createdAt,
                        updatedAt = s.updatedAt,
                    ),
                )
            }
        }

        private suspend fun templates() {
            dao.templates().forEach { templateByUuid[it.uuid] = it.id }
            for (t in n.templates) {
                if (t.uuid in templateByUuid) continue
                val id = dao.insertTemplate(
                    MealTemplateEntity(
                        uuid = t.uuid, name = t.name, defaultMealSlotId = t.defaultSlotUuid?.let(slotByUuid::get),
                        isFavorite = t.isFavorite, useCount = t.useCount, lastUsedAt = t.lastUsedAt, sortOrder = t.sortOrder,
                        createdAt = t.createdAt, updatedAt = t.updatedAt,
                    ),
                )
                templateByUuid[t.uuid] = id
                dao.insertTemplateItems(
                    t.items.mapNotNull { i ->
                        food(i.food)?.let {
                            MealTemplateItemEntity(
                                uuid = i.uuid, templateId = id, foodId = it, enteredQty = i.enteredQty, enteredUnit = i.enteredUnit,
                                measureId = i.measureUuid?.let(measureByUuid::get), amountG = i.amountG, amountMl = i.amountMl,
                                sortOrder = i.sortOrder,
                            )
                        }
                    },
                )
            }
        }

        private suspend fun logs(): Int {
            val local = dao.logs().map { it.uuid }.toSet()
            val logs = n.logs.filter { it.uuid !in local }.mapNotNull { l ->
                slotByUuid[l.slotUuid]?.let { slot -> l.toEntity(slot) }
            }
            dao.insertLogs(logs)
            return logs.size
        }

        private fun BFoodLog.toEntity(slot: Long) = FoodLogEntity(
            uuid = uuid, date = date, zoneId = zoneId, mealSlotId = slot, foodId = food(food), name = name, brand = brand,
            enteredQty = enteredQty, enteredUnit = enteredUnit, measureId = measureUuid?.let(measureByUuid::get),
            measureLabel = measureLabel, amountG = amountG, amountMl = amountMl, conversionNote = conversionNote, kcal = kcal,
            proteinG = proteinG, carbsG = carbsG, fatG = fatG, fibreG = fibreG, sugarG = sugarG, satFatG = satFatG, saltG = saltG,
            micros = micros, method = method, templateId = templateUuid?.let(templateByUuid::get), sortOrder = sortOrder, note = note,
            createdAt = createdAt, updatedAt = updatedAt,
        )

        private suspend fun targetsAndDays() {
            val localTargets = dao.targets().map { it.uuid }.toSet()
            dao.insertTargets(
                n.targets.filter { it.uuid !in localTargets }.map {
                    NutritionTargetEntity(
                        uuid = it.uuid, effectiveFrom = it.effectiveFrom, kcal = it.kcal, proteinG = it.proteinG, carbsG = it.carbsG,
                        fatG = it.fatG, fibreG = it.fibreG, origin = it.origin, inputsJson = it.inputsJson, createdAt = it.createdAt,
                    )
                },
            )
            val localDays = if (merge) dao.days().map { it.date }.toSet() else emptySet()
            dao.upsertDays(
                n.days.filter { it.date !in localDays }.map {
                    NutritionDayEntity(it.date, it.trainingDayOverride, it.waterMl, it.note, it.updatedAt)
                },
            )
        }
    }

    private fun FoodEntity.ref() = if (source == FoodSource.GENERIC &&
        sourceId != null
    ) {
        BFoodRef(sourceId = sourceId)
    } else {
        BFoodRef(uuid = uuid)
    }

    private fun FoodEntity.toBackup() = BFood(
        uuid, name, brand, aliases, barcode, source, sourceId, basis, densityGPerMl, lastUnit, kcal, proteinG, carbsG, fatG, fibreG,
        sugarG, satFatG, saltG, micros, isFavorite, isHidden, isUserEdited, fetchedAt, dataQuality, deletedAt, createdAt, updatedAt,
    )

    private fun FoodMeasureEntity.toBackup(food: BFoodRef) =
        BMeasure(uuid, food, label, kind, unit, unitQty, grams, ml, isDefault, source, createdAt, updatedAt)

    private fun BFood.toEntity(id: Long = 0, keepUuid: String = uuid) = FoodEntity(
        id = id, uuid = keepUuid, name = name, brand = brand, aliases = aliases, barcode = barcode, source = source, sourceId = sourceId,
        basis = basis, densityGPerMl = densityGPerMl, lastUnit = lastUnit, kcal = kcal, proteinG = proteinG, carbsG = carbsG, fatG = fatG,
        fibreG = fibreG, sugarG = sugarG, satFatG = satFatG, saltG = saltG, micros = micros, isFavorite = isFavorite, isHidden = isHidden,
        isUserEdited = isUserEdited, fetchedAt = fetchedAt, dataQuality = dataQuality, deletedAt = deletedAt, createdAt = createdAt,
        updatedAt = updatedAt,
    )

    companion object {
        fun settingsToBackup(f: FoodSettings) = BFoodSettings(
            f.tabEnabled, f.energyUnit, f.measureSystem, f.onlineLookups, f.loadImages, f.showExtraNutrients, f.checkInDay?.name,
            f.profile.sex, f.profile.birthYear, f.profile.heightCm, f.profile.activity, f.profile.goal, f.profile.ratePctPerWeek,
            f.profile.proteinGPerKg, f.profile.fatPctKcal, f.profile.trainingDayBoostPct, f.profile.trainingDayMode, f.region,
            f.macroPies, f.checkInOn, f.profile.trainingDaySince?.toString(),
        )

        fun settingsFromBackup(b: BFoodSettings) = FoodSettings(
            tabEnabled = b.tabEnabled,
            energyUnit = b.energyUnit,
            measureSystem = b.measureSystem,
            onlineLookups = b.onlineLookups,
            region = b.region,
            loadImages = b.loadImages,
            showExtraNutrients = b.showExtraNutrients,
            macroPies = b.macroPies,
            checkInDay = b.checkInDay?.let { n -> DayOfWeek.entries.firstOrNull { it.name == n } },
            checkInOn = b.checkInOn,
            profile = NutritionProfile(
                b.sex, b.birthYear, b.heightCm, b.activity, b.goal, b.ratePctPerWeek, b.proteinGPerKg, b.fatPctKcal,
                b.trainingDayBoostPct, b.trainingDayMode,
                b.trainingDaySince?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            ),
        )
    }
}

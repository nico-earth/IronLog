package app.ironlog.data.food

import androidx.room.withTransaction
import app.ironlog.data.db.FoodLogEntity
import app.ironlog.data.db.IronLogDatabase
import app.ironlog.data.db.MealSlotEntity
import app.ironlog.data.db.MealTemplateEntity
import app.ironlog.data.db.MealTemplateItemEntity
import app.ironlog.data.db.NutritionDao
import app.ironlog.data.db.NutritionTargetEntity
import app.ironlog.data.db.TemplateWithItems
import app.ironlog.data.repo.TimeSource
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.calc.MealEntry
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.calc.ResolvedAmount
import app.ironlog.domain.calc.TypedAmount
import app.ironlog.domain.calc.Usual
import app.ironlog.domain.calc.UsualMeal
import app.ironlog.domain.model.FoodUnit
import app.ironlog.domain.model.LogMethod
import app.ironlog.domain.model.TargetOrigin
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest

data class TemplateDraft(
    val id: Long = 0,
    val name: String,
    val defaultSlotId: Long? = null,
    val items: List<FoodPick>,
)

/** The usual of a meal and what it holds. */
data class UsualLog(val what: Usual, val values: Nutrients)

/** The food diary (N1), meal templates (N6), meal slots and targets (N7). Multi-row writes are one transaction. */
@Singleton
class DiaryRepository @Inject constructor(
    private val db: IronLogDatabase,
    private val dao: NutritionDao,
    private val foods: FoodRepository,
    private val targetsInForce: TargetRepository,
    private val time: TimeSource,
) {
    fun today(): LocalDate = Instant.ofEpochMilli(time.now()).atZone(time.zone()).toLocalDate()

    /** The day's kcal (without entry [without]) and its target, for "→ 1,840 / 3,100 kcal" in the amount sheet. */
    suspend fun dayEffect(date: LocalDate, without: Long?): Pair<Double, Double?> =
        dao.day(date.toString()).filter { it.id != without }.sumOf { it.kcal } to targetsInForce.on(date).first()?.target?.kcal

    // --- Logging ---

    /** Logs foods into a slot; returns the new ids (for Undo). Items whose weight is unknown are skipped. */
    suspend fun log(date: LocalDate, slotId: Long, picks: List<FoodPick>, method: LogMethod): List<Long> = db.withTransaction {
        val byId = foods.details(picks.map { it.foodId }.distinct()).associateBy { it.id }
        val rows = picks.mapNotNull { p ->
            val d = byId[p.foodId] ?: return@mapNotNull null
            FoodUnits.resolve(d.spec, p.amount)?.let { entry(date, slotId, d, p.amount, it, method) }
        }
        append(date, slotId, rows)
    }

    private fun blank(date: LocalDate, slotId: Long, name: String, a: TypedAmount, method: LogMethod): FoodLogEntity {
        val now = time.now()
        return FoodLogEntity(
            uuid = newUuid(),
            date = date.toString(),
            zoneId = time.zone().id,
            mealSlotId = slotId,
            name = name,
            enteredQty = a.qty,
            enteredUnit = a.unit,
            measureId = a.measureId,
            kcal = 0.0,
            proteinG = 0.0,
            carbsG = 0.0,
            fatG = 0.0,
            method = method,
            createdAt = now,
            updatedAt = now,
        )
    }

    private fun entry(date: LocalDate, slotId: Long, d: FoodDetail, a: TypedAmount, r: ResolvedAmount, method: LogMethod) =
        blank(date, slotId, d.food.name, a, method).copy(
            foodId = d.id,
            brand = d.food.brand,
            measureLabel = d.measureLabel(a.measureId),
            amountG = r.grams,
            amountMl = r.ml,
            conversionNote = r.note,
        ).withNutrients(FoodUnits.nutrients(d.spec, r))

    private suspend fun append(date: LocalDate, slotId: Long, rows: List<FoodLogEntity>): List<Long> {
        val first = dao.nextOrder(date.toString(), slotId)
        return dao.insertLogs(rows.mapIndexed { i, r -> r.copy(sortOrder = first + i) })
    }

    /** "Burger + fries, 1,200 kcal" for when nothing else fits (N1.6). [replace] = the entry being edited. */
    suspend fun quickAdd(date: LocalDate, slotId: Long, name: String, n: Nutrients, replace: FoodLogEntity? = null): Unit =
        db.withTransaction {
            val title = name.trim().ifEmpty { "Quick add" }
            if (replace != null) {
                dao.updateLogs(listOf(replace.withNutrients(n).copy(name = title, updatedAt = time.now())))
            } else {
                val row = blank(date, slotId, title, TypedAmount(1.0, FoodUnit.MEASURE), LogMethod.QUICK_ADD)
                append(date, slotId, listOf(row.copy(measureLabel = "serving").withNutrients(n)))
            }
        }

    /** New amount, meal or day for an entry; nutrients scale from the entry's own snapshot. */
    suspend fun updateEntry(log: FoodLogEntity, a: TypedAmount, slotId: Long, date: LocalDate): Boolean = db.withTransaction {
        val d = log.foodId?.let { foods.detail(it) }?.asLogged(log) ?: return@withTransaction false
        val r = FoodUnits.resolve(d.spec, a) ?: return@withTransaction false
        val moved = slotId != log.mealSlotId || date.toString() != log.date
        val row = log.withNutrients(FoodUnits.nutrients(d.spec, r)).copy(
            enteredQty = a.qty,
            enteredUnit = a.unit,
            measureId = a.measureId,
            measureLabel = d.measureLabel(a.measureId),
            amountG = r.grams,
            amountMl = r.ml,
            conversionNote = r.note,
            mealSlotId = slotId,
            date = date.toString(),
            sortOrder = if (moved) dao.nextOrder(date.toString(), slotId) else log.sortOrder,
            updatedAt = time.now(),
        )
        dao.updateLogs(listOf(row))
        true
    }

    suspend fun delete(ids: List<Long>): List<FoodLogEntity> = db.withTransaction { dao.logs(ids).also { dao.deleteLogs(ids) } }

    /** Undo of [delete] and [move]: puts the rows back exactly as they were. */
    suspend fun restore(rows: List<FoodLogEntity>): Unit = db.withTransaction {
        dao.deleteLogs(rows.map { it.id })
        dao.insertLogs(rows)
    }

    suspend fun move(ids: List<Long>, slotId: Long): List<FoodLogEntity> = db.withTransaction {
        val rows = dao.logs(ids)
        for ((date, l) in rows.groupBy { it.date }) {
            val first = dao.nextOrder(date, slotId)
            dao.updateLogs(l.mapIndexed { i, r -> r.copy(mealSlotId = slotId, sortOrder = first + i, updatedAt = time.now()) })
        }
        rows
    }

    /** Copies entries as they are (same amounts, same snapshot). [slotId] null keeps each entry's own meal. */
    suspend fun copy(ids: List<Long>, date: LocalDate, slotId: Long? = null): List<Long> =
        db.withTransaction { copyRows(dao.logs(ids), date, slotId) }

    private suspend fun copyRows(rows: List<FoodLogEntity>, date: LocalDate, slotId: Long?): List<Long> {
        val now = time.now()
        return rows.groupBy { slotId ?: it.mealSlotId }.flatMap { (slot, l) ->
            val copies = l.map {
                it.copy(
                    id = 0,
                    uuid = newUuid(),
                    zoneId = time.zone().id,
                    date = date.toString(),
                    mealSlotId = slot,
                    method = LogMethod.COPY,
                    templateId = null,
                    createdAt = now,
                    updatedAt = now,
                )
            }
            append(date, slot, copies)
        }
    }

    /** One meal of [from] into [to] ("Copy yesterday"). */
    suspend fun copySlot(from: LocalDate, to: LocalDate, slotId: Long): List<Long> =
        db.withTransaction { copyRows(dao.day(from.toString()).filter { it.mealSlotId == slotId }, to, null) }

    suspend fun copyDay(from: LocalDate, to: LocalDate): List<Long> = db.withTransaction { copyRows(dao.day(from.toString()), to, null) }

    suspend fun clearDay(date: LocalDate): List<FoodLogEntity> = db.withTransaction { delete(dao.day(date.toString()).map { it.id }) }

    // --- "Your usual?" (N1.7) ---

    /** For each empty meal of [date], what was logged in it on most of the last days, with its values now. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun usual(date: LocalDate): Flow<Map<Long, UsualLog>> =
        combine(dao.observeRange(date.minusDays(UsualMeal.DAYS).toString(), date.toString()), dao.observeTemplates(), ::Pair)
            .mapLatest { (logs, templates) ->
                val entries = logs.map { l -> MealEntry(LocalDate.parse(l.date), l.mealSlotId, l.foodId, l.templateId, l.nutrients()) }
                val taken = entries.filter { it.date == date }.map { it.slotId }.toSet()
                entries.filter { it.slotId !in taken }.groupBy { it.slotId }.mapNotNull { (slot, l) ->
                    val log = when (val u = UsualMeal.find(l, date)) {
                        is Usual.SameFoods -> UsualLog(u, l.filter { it.date == u.from }.fold(Nutrients()) { acc, e -> acc + e.nutrients })
                        is Usual.Template -> templates.firstOrNull { it.template.id == u.templateId }?.let { UsualLog(u, values(it)) }
                        null -> null
                    }
                    log?.let { slot to it }
                }.toMap()
            }.distinctUntilChanged()

    private suspend fun values(t: TemplateWithItems): Nutrients {
        val byId = foods.details(t.items.map { it.foodId }.distinct()).associateBy { it.id }
        return t.items.fold(Nutrients()) { acc, i ->
            val spec = byId[i.foodId]?.spec ?: return@fold acc
            val a = FoodUnits.resolve(spec, TypedAmount(i.enteredQty, i.enteredUnit, i.measureId)) ?: ResolvedAmount(i.amountG, i.amountMl)
            acc + FoodUnits.nutrients(spec, a)
        }
    }

    suspend fun logUsual(u: UsualLog, date: LocalDate, slotId: Long): List<Long> = when (val w = u.what) {
        is Usual.Template -> applyTemplate(w.templateId, date, slotId)
        is Usual.SameFoods -> copySlot(w.from, date, slotId)
    }

    // --- Templates ---

    val templates: Flow<List<TemplateWithItems>> = dao.observeTemplates()

    suspend fun template(id: Long): TemplateDraft? = dao.template(id)?.let { t ->
        val items = t.items.sortedBy { it.sortOrder }
            .map { FoodPick(it.foodId, TypedAmount(it.enteredQty, it.enteredUnit, it.measureId)) }
        TemplateDraft(t.template.id, t.template.name, t.template.defaultMealSlotId, items)
    }

    suspend fun saveTemplate(d: TemplateDraft): Long = db.withTransaction {
        val now = time.now()
        val old = if (d.id == 0L) null else dao.template(d.id)?.template
        val id = if (old == null) {
            dao.insertTemplate(
                MealTemplateEntity(
                    uuid = newUuid(),
                    name = d.name.trim(),
                    defaultMealSlotId = d.defaultSlotId,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        } else {
            dao.updateTemplate(old.copy(name = d.name.trim(), defaultMealSlotId = d.defaultSlotId, updatedAt = now))
            old.id
        }
        dao.deleteTemplateItems(id)
        val byId = foods.details(d.items.map { it.foodId }.distinct()).associateBy { it.id }
        dao.insertTemplateItems(
            d.items.mapIndexed { i, p ->
                val r = byId[p.foodId]?.let { FoodUnits.resolve(it.spec, p.amount) }
                MealTemplateItemEntity(
                    uuid = newUuid(),
                    templateId = id,
                    foodId = p.foodId,
                    enteredQty = p.amount.qty,
                    enteredUnit = p.amount.unit,
                    measureId = p.amount.measureId,
                    amountG = r?.grams,
                    amountMl = r?.ml,
                    sortOrder = i,
                )
            },
        )
        id
    }

    /** "Save as template". Quick adds have no food behind them and are left out; returns null if nothing is left. */
    suspend fun templateFrom(ids: List<Long>, name: String, slotId: Long?): Long? {
        val items = dao.logs(ids).mapNotNull { l -> l.foodId?.let { FoodPick(it, l.typed()) } }
        return if (items.isEmpty()) null else saveTemplate(TemplateDraft(name = name, defaultSlotId = slotId, items = items))
    }

    /**
     * Applies a template in its own units; weights come from the foods' measures as they are today (N13.7). [amounts] = the
     * amounts chosen with "Adjust" (N6.3), in the template's order.
     */
    suspend fun applyTemplate(
        id: Long,
        date: LocalDate,
        slotId: Long,
        amounts: List<TypedAmount>? = null
    ): List<Long> = db.withTransaction {
        val t = dao.template(id) ?: return@withTransaction emptyList()
        val byId = foods.details(t.items.map { it.foodId }.distinct()).associateBy { it.id }
        val rows = t.items.sortedBy { it.sortOrder }.mapIndexedNotNull { n, i ->
            val d = byId[i.foodId] ?: return@mapIndexedNotNull null
            val a = amounts?.getOrNull(n) ?: TypedAmount(i.enteredQty, i.enteredUnit, i.measureId)
            val r = FoodUnits.resolve(d.spec, a) ?: ResolvedAmount(i.amountG, i.amountMl)
            entry(date, slotId, d, a, r, LogMethod.TEMPLATE).copy(templateId = id)
        }
        val now = time.now()
        dao.updateTemplate(t.template.copy(useCount = t.template.useCount + 1, lastUsedAt = now, updatedAt = now))
        append(date, slotId, rows)
    }

    suspend fun deleteTemplate(id: Long): TemplateWithItems? = db.withTransaction { dao.template(id).also { dao.deleteTemplate(id) } }

    suspend fun restoreTemplate(t: TemplateWithItems): Unit = db.withTransaction {
        dao.insertTemplate(t.template)
        dao.insertTemplateItems(t.items)
    }

    // --- Meal slots ---

    val slots: Flow<List<MealSlotEntity>> = dao.observeSlots()

    val activeSlots: Flow<List<MealSlotEntity>> = dao.observeActiveSlots()

    suspend fun addSlot(name: String, order: Int) {
        val now = time.now()
        dao.insertSlot(MealSlotEntity(uuid = newUuid(), name = name.trim(), sortOrder = order, createdAt = now, updatedAt = now))
    }

    suspend fun updateSlots(slots: List<MealSlotEntity>) = dao.updateSlots(slots.map { it.copy(updatedAt = time.now()) })

    // --- Targets ---

    val targets: Flow<List<NutritionTargetEntity>> = db.targetDao().observeTargets()

    /** In force from today on; earlier days keep the target they had (N7.3). */
    suspend fun setTarget(n: Nutrients, origin: TargetOrigin, why: String?): Unit = db.withTransaction {
        val day = today().toString()
        db.targetDao().deleteTargetsOn(day)
        db.targetDao().insertTarget(
            NutritionTargetEntity(
                uuid = newUuid(),
                effectiveFrom = day,
                kcal = n.kcal,
                proteinG = n.proteinG,
                carbsG = n.carbsG,
                fatG = n.fatG,
                fibreG = n.fibreG,
                origin = origin,
                inputsJson = why,
                createdAt = time.now(),
            ),
        )
    }

    /** Undo of [setTarget]: [before] was in force until then, maybe since earlier the same day. */
    suspend fun undoTarget(before: NutritionTargetEntity): Unit = db.withTransaction {
        val day = today().toString()
        db.targetDao().deleteTargetsOn(day)
        if (before.effectiveFrom == day) db.targetDao().insertTarget(before)
    }

    /**
     * Days with a workout or run, per week over the last 4 weeks. Days, not sessions as the spec words it: jogging to the
     * gym, lifting and jogging back is one training day, not three sessions. Walks don't count.
     */
    suspend fun trainingDaysPerWeek(): Double = dao.trainingStartsSince(time.now() - FOUR_WEEKS_MS).map {
        val zone = runCatching { ZoneId.of(it.zoneId) }.getOrDefault(ZoneOffset.UTC)
        Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate()
    }.distinct().size / WEEKS

    /** Per slot, the latest day in the last 14 with something to copy. */
    fun copySources(date: LocalDate): Flow<Map<Long, LocalDate>> =
        dao.observeCopySources(date.toString(), date.minusDays(COPY_DAYS).toString())
            .map { l -> l.associate { it.slotId to LocalDate.parse(it.date) } }

    private fun newUuid() = UUID.randomUUID().toString()

    companion object {
        const val MAX_SLOTS = 8
        private const val COPY_DAYS = 14L
        private const val WEEKS = 4.0
        private const val FOUR_WEEKS_MS = 28L * 24 * 60 * 60 * 1000
    }
}

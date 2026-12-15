package app.ironlog.ui.food

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.ai.PhotoAi
import app.ironlog.data.db.FoodLogEntity
import app.ironlog.data.db.MealSlotEntity
import app.ironlog.data.db.NutritionDao
import app.ironlog.data.db.NutritionTargetEntity
import app.ironlog.data.db.TemplateWithItems
import app.ironlog.data.food.DayTarget
import app.ironlog.data.food.DiaryRepository
import app.ironlog.data.food.FoodRepository
import app.ironlog.data.food.PendingBarcodes
import app.ironlog.data.food.TargetRepository
import app.ironlog.data.food.UsualLog
import app.ironlog.data.food.asLogged
import app.ironlog.data.food.nutrients
import app.ironlog.data.food.typed
import app.ironlog.data.repo.Burn
import app.ironlog.data.repo.EnergyRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.StepsRepository
import app.ironlog.domain.calc.DayType
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.calc.TypedAmount
import app.ironlog.domain.model.FoodSettings
import app.ironlog.domain.model.FoodUnit
import app.ironlog.ui.format.Fmt
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One meal slot card of the diary: its entries, totals, and the day "Copy" would take. */
data class SlotUi(
    val slot: MealSlotEntity,
    val entries: List<FoodLogEntity>,
    val copyFrom: LocalDate? = null,
    val usual: UsualLog? = null
) {
    val total: Nutrients = entries.fold(Nutrients()) { acc, e -> acc + e.nutrients() }
}

data class FoodUiState(
    val date: LocalDate,
    val today: LocalDate,
    val slots: List<SlotUi> = emptyList(),
    val dayTarget: DayTarget? = null,
    val settings: FoodSettings = FoodSettings(),
    val loaded: Boolean = false,
    /** Workouts, runs and cardio of the day, with their calories. */
    val exercise: List<Burn> = emptyList(),
    /** Steps the phone counted that day; null = not counted. */
    val steps: Int? = null,
) {
    val target: NutritionTargetEntity? get() = dayTarget?.target

    /** kcal of training per day that the target already counts; null = typed by hand, so unknown. */
    val trainingInTarget: Double? = EnergyRepository.trainingInTarget(dayTarget?.base)
    val total: Nutrients = slots.fold(Nutrients()) { acc, s -> acc + s.total }
    val isEmpty: Boolean get() = slots.all { it.entries.isEmpty() }
}

/** The sheet or dialog open over the diary. */
sealed interface FoodDialog {
    data class EditEntry(val request: AmountRequest, val log: FoodLogEntity) : FoodDialog
    data class QuickAdd(val slotId: Long, val entry: FoodLogEntity? = null) : FoodDialog
    data class Templates(val slot: MealSlotEntity) : FoodDialog

    /** "Adjust" (N6.3): asks the amount of one food after the other; nothing is logged before the last one. */
    data class Adjust(
        val template: TemplateWithItems,
        val slotId: Long,
        val items: List<PickItem>,
        val done: List<TypedAmount> = emptyList(),
    ) : FoodDialog

    /** Pie and all nutrients of a meal or the day. */
    data class Nutrition(val title: String, val entries: List<FoodLogEntity>) : FoodDialog

    /** "Save as template" for these entries. */
    data class SaveTemplate(val ids: List<Long>, val slot: MealSlotEntity?) : FoodDialog
    data class MoveOrCopy(val ids: List<Long>, val copy: Boolean) : FoodDialog
}

sealed interface FoodEvent {
    data class ShowDate(val date: LocalDate) : FoodEvent
    data object PreviousDay : FoodEvent
    data object NextDay : FoodEvent

    data class CopySlot(val slot: SlotUi) : FoodEvent
    data class CopyDay(val from: LocalDate) : FoodEvent
    data object ClearDay : FoodEvent
    data class LogUsual(val slot: SlotUi) : FoodEvent
    data class SetDayType(val type: DayType?) : FoodEvent
    data class ApplyTemplate(val template: TemplateWithItems, val slotId: Long, val amounts: List<TypedAmount>? = null) : FoodEvent
    data class AdjustTemplate(val template: TemplateWithItems, val slotId: Long) : FoodEvent
    data class SaveTemplate(val ids: List<Long>, val name: String, val slotId: Long?) : FoodEvent
    data class QuickAdd(val slotId: Long, val name: String, val values: Nutrients, val entry: FoodLogEntity?) : FoodEvent

    data class ToggleSelect(val id: Long) : FoodEvent
    data object ClearSelection : FoodEvent
    data class Show(val dialog: FoodDialog?) : FoodEvent
    data class MacroPies(val show: Boolean) : FoodEvent
}

/** Actions on diary entries. */
sealed interface EntryEvent : FoodEvent {
    data class TapEntry(val log: FoodLogEntity) : EntryEvent
    data class SaveEntry(val log: FoodLogEntity, val result: AmountResult) : EntryEvent
    data class Delete(val ids: List<Long>) : EntryEvent
    data class Move(val ids: List<Long>, val slotId: Long) : EntryEvent
    data class Copy(val ids: List<Long>, val slotId: Long, val date: LocalDate) : EntryEvent
}

/** Food tab / diary (MEAL-LOGGER-SPEC N1, F-S1). Every action is written at once and can be undone. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class FoodViewModel @Inject constructor(
    private val dao: NutritionDao,
    private val diary: DiaryRepository,
    private val foods: FoodRepository,
    private val pending: PendingBarcodes,
    private val settings: SettingsRepository,
    private val targets: TargetRepository,
    energy: EnergyRepository,
    private val steps: StepsRepository,
    photoAi: PhotoAi,
    val messages: FoodMessages,
) : ViewModel() {
    /** "Estimate from photo" in the meal menus (N12): hidden until there is a key and the switch is on. */
    val photoEstimates: StateFlow<Boolean> = photoAi.enabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    private var lastToday = diary.today()
    private val date = MutableStateFlow(lastToday)

    private val _selected = MutableStateFlow<Set<Long>>(emptySet())

    /** Entries ticked in multi-select mode. */
    val selected: StateFlow<Set<Long>> = _selected.asStateFlow()

    private val _dialog = MutableStateFlow<FoodDialog?>(null)
    val dialog: StateFlow<FoodDialog?> = _dialog.asStateFlow()

    val templates: StateFlow<List<TemplateWithItems>> =
        diary.templates.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val food = settings.settings.map { it.food }

    val state: StateFlow<FoodUiState> = date.flatMapLatest { d ->
        val iso = d.toString()
        combine(diary.slots, dao.observeDay(iso), targets.on(d), diary.copySources(d), food) { slots, logs, target, copy, s ->
            val bySlot = logs.groupBy { it.mealSlotId }
            // A hidden meal still shows on days that used it.
            val shown = slots.filter { it.isActive || it.id in bySlot }.sortedBy { it.sortOrder }
            FoodUiState(d, diary.today(), shown.map { SlotUi(it, bySlot[it.id].orEmpty(), copy[it.id]) }, target, s, loaded = true)
        }.combine(energy.day(d)) { s, done -> s.copy(exercise = done) }
            .combine(steps.day(d)) { s, n -> s.copy(steps = n) }
            .combine(diary.usual(d)) { s, usual -> s.copy(slots = s.slots.map { it.copy(usual = usual[it.slot.id]) }) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FoodUiState(date.value, lastToday))

    /** Opens on today (N1.1): after midnight the tab moves on to the new day. Also retries barcodes scanned offline. */
    fun resumed() {
        val t = diary.today()
        if (t != lastToday) date.value = t
        lastToday = t
        viewModelScope.launch { foods.fillMicros() }
        viewModelScope.launch { pending.retry().forEach { messages.show(it) } }
    }

    suspend fun syncSteps() = steps.sync()

    fun onEvent(e: FoodEvent) {
        when (e) {
            is FoodEvent.ShowDate -> show(e.date)
            FoodEvent.PreviousDay -> show(date.value.minusDays(1))
            FoodEvent.NextDay -> show(date.value.plusDays(1))
            is FoodEvent.CopySlot -> copySlot(e.slot)
            is FoodEvent.CopyDay -> copyDay(e.from)
            FoodEvent.ClearDay -> run {
                val rows = diary.clearDay(date.value)
                messages.show("Day cleared", "Undo") { diary.restore(rows) }
            }
            is FoodEvent.LogUsual -> logUsual(e.slot)
            is FoodEvent.SetDayType -> run { targets.setDayType(date.value, e.type) }
            is FoodEvent.ApplyTemplate -> applyTemplate(e)
            is FoodEvent.AdjustTemplate -> adjust(e)
            is FoodEvent.SaveTemplate -> saveTemplate(e)
            is FoodEvent.QuickAdd -> {
                _dialog.value = null
                run { diary.quickAdd(date.value, e.slotId, e.name, e.values, e.entry) }
            }
            is EntryEvent -> onEntry(e)
            is FoodEvent.ToggleSelect -> toggle(e.id)
            FoodEvent.ClearSelection -> _selected.value = emptySet()
            is FoodEvent.Show -> _dialog.value = e.dialog
            is FoodEvent.MacroPies -> run { settings.updateFood { it.copy(macroPies = e.show) } }
        }
    }

    private fun onEntry(e: EntryEvent) {
        when (e) {
            is EntryEvent.TapEntry -> if (_selected.value.isEmpty()) edit(e.log) else toggle(e.log.id)
            is EntryEvent.SaveEntry -> {
                _dialog.value = null
                val r = e.result
                run { diary.updateEntry(e.log, r.amount, r.slotId ?: e.log.mealSlotId, r.date ?: date.value) }
            }
            is EntryEvent.Delete -> run {
                clearUi()
                val rows = diary.delete(e.ids)
                if (rows.isNotEmpty()) {
                    val what = rows.singleOrNull()?.let { "${it.name} deleted" } ?: "${rows.size} entries deleted"
                    messages.show(what, "Undo") { diary.restore(rows) }
                }
            }
            is EntryEvent.Move -> run {
                clearUi()
                val before = diary.move(e.ids, e.slotId)
                messages.show("Moved", "Undo") { diary.restore(before) }
            }
            is EntryEvent.Copy -> run {
                clearUi()
                logged("Copied to ${FoodFmt.day(e.date, diary.today())}", diary.copy(e.ids, e.date, e.slotId))
            }
        }
    }

    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    private fun show(d: LocalDate) {
        clearUi()
        date.value = d
    }

    private fun clearUi() {
        _selected.value = emptySet()
        _dialog.value = null
    }

    private fun toggle(id: Long) = _selected.update { if (id in it) it - id else it + id }

    private fun logged(message: String, ids: List<Long>) = messages.show(message, "Undo") { diary.delete(ids) }

    private fun copySlot(s: SlotUi) {
        val from = s.copyFrom ?: return
        val to = date.value
        run {
            val ids = diary.copySlot(from, to, s.slot.id)
            logged("${s.slot.name}: ${Fmt.count(ids.size, "entry", "entries")} copied", ids)
        }
    }

    private fun copyDay(from: LocalDate) {
        val to = date.value
        run {
            val ids = diary.copyDay(from, to)
            val label = FoodFmt.day(from, diary.today())
            if (ids.isEmpty()) messages.show("Nothing logged on $label") else logged("Copied $label", ids)
        }
    }

    private fun logUsual(s: SlotUi) {
        val usual = s.usual ?: return
        val to = date.value
        run { logged("Usual ${s.slot.name.lowercase()} logged", diary.logUsual(usual, to, s.slot.id)) }
    }

    private fun adjust(e: FoodEvent.AdjustTemplate) = run {
        val items = diary.template(e.template.template.id)?.let { foods.items(it.items) }.orEmpty()
        _dialog.value = if (items.isEmpty()) null else FoodDialog.Adjust(e.template, e.slotId, items)
    }

    private fun applyTemplate(e: FoodEvent.ApplyTemplate) {
        _dialog.value = null
        val to = date.value
        run { logged("${e.template.template.name} logged", diary.applyTemplate(e.template.template.id, to, e.slotId, e.amounts)) }
    }

    private fun saveTemplate(e: FoodEvent.SaveTemplate) {
        clearUi()
        run {
            val id = diary.templateFrom(e.ids, e.name, e.slotId)
            messages.show(if (id == null) "Quick adds can't be a template: they have no food behind them" else "Template “${e.name}” saved")
        }
    }

    /** Amount sheet for a food entry; quick adds (and foods that are gone) edit their numbers instead. */
    private fun edit(log: FoodLogEntity) = run {
        val d = log.foodId?.let { foods.detail(it) }
        if (d == null) {
            _dialog.value = FoodDialog.QuickAdd(log.mealSlotId, log)
            return@run
        }
        val known = FoodUnits.resolve(d.asLogged(log).spec, log.typed()) != null
        val amount = when {
            known -> log.typed()
            log.amountG != null -> TypedAmount(log.amountG, FoodUnit.G)
            else -> TypedAmount(log.amountMl ?: 0.0, FoodUnit.ML)
        }
        val request = AmountRequest(d, amount, log.mealSlotId, LocalDate.parse(log.date), entry = log, confirm = "Save")
        _dialog.value = FoodDialog.EditEntry(request, log)
    }
}

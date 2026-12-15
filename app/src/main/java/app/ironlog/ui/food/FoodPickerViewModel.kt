package app.ironlog.ui.food

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.FoodLogEntity
import app.ironlog.data.db.TemplateWithItems
import app.ironlog.data.food.DiaryRepository
import app.ironlog.data.food.FoodDetail
import app.ironlog.data.food.FoodPick
import app.ironlog.data.food.FoodRepository
import app.ironlog.data.food.PendingBarcodes
import app.ironlog.data.food.ScanResult
import app.ironlog.data.food.label
import app.ironlog.data.food.typed
import app.ironlog.data.off.OffProduct
import app.ironlog.data.off.OffResult
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.FoodRanking
import app.ironlog.domain.calc.FoodTab
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.calc.TypedAmount
import app.ironlog.domain.model.FoodBasis
import app.ironlog.domain.model.FoodRegion
import app.ironlog.domain.model.FoodSettings
import app.ironlog.domain.model.FoodSource
import app.ironlog.domain.model.LogMethod
import app.ironlog.ui.format.Fmt
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the picker is for. */
sealed interface PickerTarget {
    /** Logs straight into a meal of the diary. */
    data class Diary(val slotId: Long, val date: LocalDate, val recipes: Boolean = false, val scan: Boolean = false) : PickerTarget

    /** Hands the foods back (recipe ingredients, template items). */
    data class Collect(val title: String) : PickerTarget
}

internal fun FoodRegion.other() = if (this == FoodRegion.US) FoodRegion.FRANCE else FoodRegion.US

data class PickerFood(val detail: FoodDetail, val subtitle: String, val amount: TypedAmount) {
    val id: Long get() = detail.id
}

/** Online search results below the local ones (N2.4). */
sealed interface OnlineState {
    data object Idle : OnlineState
    data object Loading : OnlineState
    data class Results(val query: String, val products: List<OffProduct>, val worldwide: Boolean) : OnlineState
    data class Message(val text: String) : OnlineState
}

sealed interface PickerOverlay {
    data object Scan : PickerOverlay
    data class Form(val init: FoodFormInit) : PickerOverlay
    data class Detail(val foodId: Long) : PickerOverlay
}

/** What the scanner shows under the camera. */
data class ScanUi(val busy: Boolean = false, val message: String? = null, val barcode: String? = null, val canRetry: Boolean = false)

data class PickerInput(
    val target: PickerTarget? = null,
    val tab: FoodTab = FoodTab.RECENT,
    val query: String = "",
    /** Ticked foods with the amount they'll get, in tick order. */
    val selected: Map<Long, TypedAmount> = emptyMap(),
    val online: OnlineState = OnlineState.Idle,
    val overlay: PickerOverlay? = null,
    val scan: ScanUi = ScanUi(),
    val amount: AmountRequest? = null,
    val quickAdd: Boolean = false,
    /** Recipes tab: list the archived ones instead (N5.5). */
    val archived: Boolean = false,
) {
    val slotId: Long? get() = (target as? PickerTarget.Diary)?.slotId
    val date: LocalDate? get() = (target as? PickerTarget.Diary)?.date
}

/** Food picker (F-S2, N2). Always opens on Recent; the whole database is reached by search, locally and at once. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class FoodPickerViewModel @Inject constructor(
    private val foods: FoodRepository,
    private val diary: DiaryRepository,
    private val pending: PendingBarcodes,
    private val settingsRepository: SettingsRepository,
    val messages: FoodMessages,
) : ViewModel() {
    private val _input = MutableStateFlow(PickerInput())
    val input: StateFlow<PickerInput> = _input.asStateFlow()

    val settings: StateFlow<FoodSettings> =
        settingsRepository.settings.map { it.food }.stateIn(viewModelScope, SharingStarted.Eagerly, FoodSettings())

    val templates: StateFlow<List<TemplateWithItems>> =
        diary.templates.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Set by the screen: receives picked foods in [PickerTarget.Collect] mode, and closes the picker. */
    private var onPicks: (List<FoodPick>) -> Unit = {}
    private var onClose: () -> Unit = {}
    private var searchJob: Job? = null

    private data class Query(val tab: FoodTab, val query: String, val slotId: Long?, val archived: Boolean)

    val archivedCount: StateFlow<Int> =
        foods.index.map { l -> l.count { it.archived } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val rows: StateFlow<List<PickerFood>> =
        combine(
            foods.index,
            foods.uses(),
            _input.map { Query(it.tab, it.query.trim(), it.slotId, it.archived) }.distinctUntilChanged(),
            settings.map { it.measureSystem to it.energyUnit }.distinctUntilChanged(),
        ) { all, uses, q, _ ->
            val archived = q.archived && q.tab == FoodTab.RECIPES && q.query.isEmpty()
            val index = all.filter { it.archived == archived }
            val known = index.associateBy { it.id }
            if (q.query.isNotEmpty()) {
                val last = uses.groupBy { it.foodId }.mapValues { (_, u) -> u.maxOf { it.lastAt } }
                FoodRanking.search(index, q.query, last).map { it.id }
            } else {
                when (q.tab) {
                    FoodTab.RECENT -> FoodRanking.recent(uses, q.slotId)
                    FoodTab.FREQUENT -> FoodRanking.frequent(uses, q.slotId)
                    FoodTab.FAVOURITES -> index.filter { it.favourite }.sortedBy { it.name.lowercase() }.map { it.id }
                    FoodTab.RECIPES -> index.filter { it.source == FoodSource.RECIPE }.sortedBy { it.name.lowercase() }.map { it.id }
                    FoodTab.MINE -> index.filter { it.source == FoodSource.CUSTOM }.sortedBy { it.name.lowercase() }.map { it.id }
                    FoodTab.TEMPLATES -> emptyList()
                }.filter { it in known }
            }
        }.mapLatest { ids -> rowsFor(ids) }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private suspend fun rowsFor(ids: List<Long>): List<PickerFood> {
        val last = foods.lastLogs(ids)
        return foods.details(ids).map { d -> row(d, last[d.id]) }
    }

    private fun row(d: FoodDetail, last: FoodLogEntity?): PickerFood {
        val s = settings.value
        if (d.food.source == FoodSource.RECIPE) return recipeRow(d, last)
        val used = last?.typed()?.takeIf { FoodUnits.resolve(d.spec, it) != null }
        val info = if (last != null) {
            val day = Instant.ofEpochMilli(last.createdAt).atZone(ZoneId.systemDefault()).toLocalDate()
            "last: ${FoodUnits.amountText(last.typed(), last.measureLabel, s.measureSystem)} · " +
                FoodFmt.day(day, diary.today()).replaceFirstChar(Char::lowercase)
        } else {
            val per = if (d.food.basis == FoodBasis.PER_100G) "100 g" else "100 ml"
            "${FoodFmt.short(d.spec.per100, s.energyUnit)} per $per · ${d.food.source.label}"
        }
        return PickerFood(d, listOfNotNull(d.food.brand, info).joinToString(" · "), used ?: FoodUnits.defaultAmount(d.spec))
    }

    /** "540 kcal · 42 g P per portion": per 100 g says little about a dish. */
    private fun recipeRow(d: FoodDetail, last: FoodLogEntity?): PickerFood {
        val portion = FoodUnits.defaultAmount(d.spec)
        val values = FoodUnits.nutrients(d.spec, portion)?.let { "${FoodFmt.short(it, settings.value.energyUnit)} per portion" }
        val used = last?.typed()?.takeIf { FoodUnits.resolve(d.spec, it) != null }
        return PickerFood(d, values ?: d.food.source.label, used ?: portion)
    }

    /** Every opening starts clean, on Recent (N2.1), or on Recipes when asked for. */
    fun open(target: PickerTarget, onPicks: (List<FoodPick>) -> Unit, onClose: () -> Unit) {
        this.onPicks = onPicks
        this.onClose = onClose
        if (_input.value.target != target) {
            messages.savedRecipe.value = null
            val recipes = (target as? PickerTarget.Diary)?.recipes == true
            val scan = (target as? PickerTarget.Diary)?.scan == true
            _input.value = PickerInput(
                target,
                if (recipes) FoodTab.RECIPES else FoodTab.RECENT,
                overlay = if (scan) PickerOverlay.Scan else null,
            )
        }
    }

    /** A recipe was just created from this picker: straight on to "how many portions?". */
    fun recipeSaved(foodId: Long) {
        messages.savedRecipe.value = null
        _input.update { it.copy(tab = FoodTab.RECIPES, query = "", online = OnlineState.Idle) }
        openAmount(foodId)
    }

    /** After closing, so the next opening starts on Recent again. */
    fun closed() {
        searchJob?.cancel()
        _input.value = PickerInput()
    }

    fun tab(t: FoodTab) = _input.update { it.copy(tab = t, archived = false) }

    fun archived(show: Boolean) = _input.update { it.copy(archived = show) }

    fun query(q: String) {
        searchJob?.cancel()
        _input.update { it.copy(query = q, online = OnlineState.Idle) }
    }

    fun overlay(o: PickerOverlay?) = _input.update { it.copy(overlay = o, scan = ScanUi()) }

    fun quickAdd(show: Boolean) = _input.update { it.copy(quickAdd = show) }

    // --- Online search: only on tap or the keyboard's Search key (N2.4) ---

    fun searchOnline(worldwide: Boolean = false) {
        val words = _input.value.query.trim()
        if (words.isEmpty()) return
        searchJob?.cancel()
        _input.update { it.copy(online = OnlineState.Loading) }
        searchJob = viewModelScope.launch {
            val region = settingsRepository.current().food.region.takeIf { !worldwide }
            val state = when (val r = foods.searchOnline(words, region)) {
                is OffResult.Ok -> OnlineState.Results(words, r.value, worldwide)
                OffResult.NotFound -> OnlineState.Results(words, emptyList(), worldwide)
                OffResult.SlowDown -> OnlineState.Message(
                    "Slow down a little: Open Food Facts allows a few searches a minute. Try again shortly."
                )
                OffResult.Disabled -> OnlineState.Message("Online food lookups are off in Settings → Food.")
                OffResult.Failed -> OnlineState.Message("No answer from Open Food Facts. Check your connection and try again.")
            }
            _input.update { it.copy(online = state) }
        }
    }

    /** US ↔ France without leaving the search (N14.3); also the region used from then on. */
    fun switchRegion() {
        val again = _input.value.online != OnlineState.Idle
        viewModelScope.launch {
            settingsRepository.updateFood { it.copy(region = it.region.other()) }
            if (again) searchOnline()
        }
    }

    fun pickOnline(p: OffProduct) {
        if (!p.isUsable) {
            overlay(PickerOverlay.Form(FoodFormInit(product = p)))
        } else {
            viewModelScope.launch { openAmount(foods.saveProduct(p)) }
        }
    }

    // --- Picking ---

    fun tap(f: PickerFood) = request(f.detail, _input.value.selected[f.id] ?: f.amount)

    fun toggle(f: PickerFood) = _input.update {
        it.copy(selected = if (f.id in it.selected) it.selected - f.id else it.selected + (f.id to f.amount))
    }

    fun openAmount(foodId: Long) {
        viewModelScope.launch { foods.detail(foodId)?.let { request(it, foods.defaultAmount(it)) } }
    }

    private var scanned = false

    private fun request(d: FoodDetail, a: TypedAmount) = _input.update {
        val many = it.selected.isNotEmpty()
        val confirm = if (d.id in it.selected) "Use this amount" else "Add"
        // With several foods ticked they all go to the same meal, so the sheet only asks for the amount.
        it.copy(overlay = null, amount = AmountRequest(d, a, it.slotId, it.date.takeIf { !many }, confirm = confirm))
    }

    fun cancelAmount() {
        scanned = false
        _input.update { it.copy(amount = null) }
    }

    fun confirmAmount(r: AmountResult) {
        val s = _input.value
        val food = s.amount?.food ?: return
        if (s.selected.isNotEmpty()) {
            _input.update { it.copy(amount = null, selected = it.selected + (food.id to r.amount)) }
            return
        }
        val method = if (scanned) {
            LogMethod.BARCODE
        } else if (s.tab == FoodTab.RECENT &&
            s.query.isBlank()
        ) {
            LogMethod.RECENT
        } else {
            LogMethod.MANUAL
        }
        finish(listOf(FoodPick(food.id, r.amount)), method, r.slotId, r.date)
    }

    fun addSelected() = finish(_input.value.selected.map { (id, a) -> FoodPick(id, a) }, LogMethod.MANUAL)

    private fun finish(picks: List<FoodPick>, method: LogMethod, slotId: Long? = null, date: LocalDate? = null) {
        scanned = false
        when (val t = _input.value.target) {
            is PickerTarget.Diary -> log { diary.log(date ?: t.date, slotId ?: t.slotId, picks, method) }
            else -> {
                onPicks(picks)
                onClose()
            }
        }
    }

    /** Logs and closes; "Undo" then shows on the diary. */
    private fun log(block: suspend CoroutineScope.() -> List<Long>) {
        viewModelScope.launch {
            val ids = block()
            messages.show("${Fmt.count(ids.size, "food")} logged", "Undo") { diary.delete(ids) }
            onClose()
        }
    }

    fun applyTemplate(t: TemplateWithItems) {
        when (val target = _input.value.target) {
            is PickerTarget.Diary -> log { diary.applyTemplate(t.template.id, target.date, target.slotId) }
            else -> viewModelScope.launch {
                diary.template(t.template.id)?.let { onPicks(it.items) }
                onClose()
            }
        }
    }

    fun saveQuickAdd(name: String, n: Nutrients) {
        val t = _input.value.target as? PickerTarget.Diary ?: return
        viewModelScope.launch {
            diary.quickAdd(t.date, t.slotId, name, n)
            onClose()
        }
    }

    // --- Barcodes (N3.4) ---

    fun scanned(code: String, upcE: Boolean) {
        if (_input.value.scan.busy) return
        _input.update { it.copy(scan = ScanUi(busy = true)) }
        viewModelScope.launch {
            when (val r = foods.lookup(code, upcE)) {
                is ScanResult.Found -> {
                    scanned = true
                    openAmount(r.foodId)
                }
                is ScanResult.Incomplete -> overlay(PickerOverlay.Form(FoodFormInit(product = r.product)))
                is ScanResult.NotFound -> problem(
                    "$code isn't in Open Food Facts. Type its label once and it's yours, offline too.",
                    r.barcode,
                    false
                )
                is ScanResult.Unavailable -> problem(r.reason, r.barcode, r.canRetry)
                ScanResult.Invalid -> problem("$code isn't a valid product barcode. Check the digits.", null, false)
            }
        }
    }

    private fun problem(text: String, barcode: String?, canRetry: Boolean) =
        _input.update { it.copy(scan = ScanUi(message = text, barcode = barcode, canRetry = canRetry)) }

    fun scanAgain() = _input.update { it.copy(scan = ScanUi()) }

    fun lookUpLater(barcode: String) {
        pending.add(barcode)
        messages.show("Saved. IronLog looks it up next time the Food tab opens online.")
        overlay(null)
    }
}

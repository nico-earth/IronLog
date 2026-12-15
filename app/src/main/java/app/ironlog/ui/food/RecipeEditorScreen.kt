package app.ironlog.ui.food

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.food.FoodDetail
import app.ironlog.data.food.FoodPick
import app.ironlog.data.food.FoodRepository
import app.ironlog.data.food.RecipeDraft
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.calc.IngredientAmount
import app.ironlog.domain.calc.RecipeMath
import app.ironlog.domain.calc.RecipeTotals
import app.ironlog.domain.calc.TypedAmount
import app.ironlog.domain.model.FoodSettings
import app.ironlog.domain.model.FoodUnit
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.ChoiceField
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.nav.RecipeEditorRoute
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A picked food with its amount, shared by the recipe and template editors. */
data class PickItem(val food: FoodDetail, val amount: TypedAmount)

suspend fun FoodRepository.items(picks: List<FoodPick>): List<PickItem> {
    val byId = details(picks.map { it.foodId }.distinct()).associateBy { it.id }
    return picks.mapNotNull { p -> byId[p.foodId]?.let { PickItem(it, p.amount) } }
}

enum class RecipeField { PORTIONS, COOKED }

data class RecipeEditorState(
    val foodId: Long = 0,
    val name: String = "",
    val notes: String = "",
    val items: List<PickItem> = emptyList(),
    val portions: String = "4",
    val cooked: String = "",
    val cookedUnit: FoodUnit = FoodUnit.G,
    val settings: FoodSettings = FoodSettings(),
    val error: String? = null,
    /** Edited since it opened. */
    val dirty: Boolean = false,
    val outdated: Int = 0,
    val loaded: Boolean = false,
) {
    val portionCount: Double get() = FoodUnits.parseQty(portions) ?: 0.0
    val cookedQty: Double? get() = FoodUnits.parseQty(cooked)?.takeIf { it > 0 }

    val totals: RecipeTotals
        get() = RecipeMath.totals(
            items.mapNotNull { i -> FoodUnits.resolve(i.food.spec, i.amount)?.let { IngredientAmount(i.food.spec, it) } },
            portionCount,
            cookedQty?.times(cookedUnit.factor),
        )
}

/** Recipe builder (F-S6, N5.2). */
@HiltViewModel
class RecipeEditorViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val foods: FoodRepository,
    private val settings: SettingsRepository,
    private val messages: FoodMessages,
) : ViewModel() {
    private val route = handle.toRoute<RecipeEditorRoute>()
    private val _state = MutableStateFlow(RecipeEditorState())
    val state: StateFlow<RecipeEditorState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val s = settings.current().food
            val r = if (route.foodId == 0L) null else foods.recipe(route.foodId)
            _state.value = if (r == null) {
                RecipeEditorState(settings = s, loaded = true)
            } else {
                RecipeEditorState(
                    foodId = if (route.copy) 0 else r.foodId,
                    name = if (route.copy) "${r.name} v2" else r.name,
                    notes = r.notes.orEmpty(),
                    items = foods.items(r.ingredients),
                    portions = FoodUnits.qtyText(r.portions),
                    cooked = r.cookedQty?.let { FoodUnits.qtyText(it) }.orEmpty(),
                    cookedUnit = r.cookedUnit ?: FoodUnit.G,
                    settings = s,
                    loaded = true,
                )
            }
        }
    }

    fun edit(transform: (RecipeEditorState) -> RecipeEditorState) = _state.update { transform(it).copy(error = null, dirty = true) }

    fun add(picks: List<FoodPick>) {
        viewModelScope.launch {
            val new = foods.items(picks)
            edit { it.copy(items = it.items + new) }
        }
    }

    fun setAmount(index: Int, a: TypedAmount) {
        viewModelScope.launch {
            // Read again: the sheet may have saved a new measure for this food.
            val food = _state.value.items.getOrNull(index)?.let { foods.detail(it.food.id) } ?: return@launch
            edit { s -> s.copy(items = s.items.mapIndexed { i, x -> if (i == index) PickItem(food, a) else x }) }
        }
    }

    fun remove(index: Int) = edit { s -> s.copy(items = s.items.filterIndexed { i, _ -> i != index }) }

    fun save(onDone: () -> Unit) {
        val s = _state.value
        val error = when {
            s.name.isBlank() -> "Give it a name"
            s.items.isEmpty() -> "Add at least one ingredient"
            s.portionCount <= 0 -> "How many portions does it make?"
            else -> null
        }
        if (error != null) return _state.update { it.copy(error = error) }
        viewModelScope.launch {
            val draft = RecipeDraft(
                s.foodId,
                s.name,
                s.portionCount,
                s.cookedQty,
                s.cookedUnit.takeIf { s.cookedQty != null },
                s.notes,
                s.items.map { FoodPick(it.food.id, it.amount) },
            )
            val id = foods.saveRecipe(draft)
            if (id == null) {
                _state.update { it.copy(error = "A recipe can't contain itself, even through another recipe") }
                return@launch
            }
            val outdated = if (s.foodId == 0L) 0 else foods.outdatedLogs(id)
            if (outdated > 0) {
                _state.update { it.copy(outdated = outdated) }
            } else {
                if (s.foodId == 0L) messages.savedRecipe.value = id else messages.show("${s.name.trim()} saved")
                onDone()
            }
        }
    }

    fun finish(updateRecent: Boolean, onDone: () -> Unit) {
        viewModelScope.launch {
            if (updateRecent) foods.updateRecentLogs(_state.value.foodId)
            onDone()
        }
    }
}

@Composable
fun RecipeEditorScreen(onBack: () -> Unit, vm: RecipeEditorViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val pad = rememberPad<RecipeField>()
    var picking by remember { mutableStateOf(false) }
    if (picking) {
        FoodPicker(remember { PickerTarget.Collect("Add ingredients") }, onClose = { picking = false }, onPicks = vm::add)
        return
    }
    val leave = guardedBack(s.dirty, onBack)
    Scaffold(
        topBar = { BackTopBar(if (s.foodId == 0L) "New recipe" else "Edit recipe", leave) },
        bottomBar = {
            DockedPad(pad, RecipeField.entries, { if (it == RecipeField.PORTIONS) s.portions else s.cooked }, { f, v ->
                vm.edit { if (f == RecipeField.PORTIONS) it.copy(portions = v) else it.copy(cooked = v) }
            })
        },
    ) { padding ->
        if (!s.loaded) return@Scaffold
        Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            val words = Modifier.fillMaxWidth().padding(horizontal = 16.dp).onFocusChanged { if (it.isFocused) pad.close() }
            WordField("Name", s.name, words) { v -> vm.edit { it.copy(name = v) } }
            SectionHeader("Ingredients")
            PickItems(s.items, s.settings, vm::setAmount, vm::remove)
            ActionRow(Icons.Default.Add, "Add ingredients") { picking = true }
            SectionHeader("Makes")
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("Portions", RecipeField.PORTIONS, s.portions, pad, Modifier.weight(1f))
                NumberField("Cooked weight (optional)", RecipeField.COOKED, s.cooked, pad, Modifier.weight(1.4f))
                ChoiceField("Unit", s.cookedUnit, COOKED_UNITS, {
                    it.short
                }, { u -> vm.edit { it.copy(cookedUnit = u) } }, Modifier.weight(1f))
            }
            Text(
                "Weigh the pot's contents once cooked: grams of leftovers are then exact. Without it, the raw ingredients' weight is used.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp, 4.dp),
            )
            Totals(s)
            WordField("Notes (optional)", s.notes, words) { v -> vm.edit { it.copy(notes = v) } }
            s.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp, 8.dp)) }
            BigButton("Save recipe", { vm.save(onBack) }, Modifier.fillMaxWidth().padding(16.dp))
        }
    }
    if (s.outdated > 0) {
        AlertDialog(
            onDismissRequest = { vm.finish(false, onBack) },
            title = { Text("Recipe saved") },
            text = {
                Text(
                    "Past entries keep the values they had. Also update ${Fmt.count(s.outdated, "entry", "entries")} from the last 7 days?"
                )
            },
            confirmButton = { TextButton(onClick = { vm.finish(true, onBack) }) { Text("Update them") } },
            dismissButton = { TextButton(onClick = { vm.finish(false, onBack) }) { Text("Leave them") } },
        )
    }
}

private val COOKED_UNITS = listOf(FoodUnit.G, FoodUnit.KG, FoodUnit.OZ, FoodUnit.LB)

@Composable
private fun Totals(s: RecipeEditorState) {
    if (s.items.isEmpty()) return
    val t = s.totals
    Column(Modifier.padding(16.dp, 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Per portion (${FoodUnits.number(t.portionG)} g)", style = MaterialTheme.typography.labelLarge)
        Text(
            "${FoodFmt.energy(t.perPortion.kcal, s.settings.energyUnit)} · ${FoodFmt.macros(t.perPortion)}",
            style = MaterialTheme.typography.titleMedium
        )
        Text("Per 100 g", style = MaterialTheme.typography.labelLarge)
        Text(
            "${FoodFmt.energy(t.per100.kcal, s.settings.energyUnit)} · ${FoodFmt.macros(t.per100)}",
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

/** Foods with amounts; tap changes the amount. */
@Composable
fun PickItems(items: List<PickItem>, s: FoodSettings, onAmount: (Int, TypedAmount) -> Unit, onRemove: (Int) -> Unit) {
    var open by remember { mutableStateOf<Int?>(null) }
    items.forEachIndexed { i, item ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { open = i }.padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(item.food.food.name, maxLines = 1)
                Text(
                    FoodUnits.amountText(item.amount, item.food.measureLabel(item.amount.measureId), s.measureSystem),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(FoodFmt.energy(item.food.kcalOf(item.amount), s.energyUnit))
            IconButton(onClick = { onRemove(i) }) { Icon(Icons.Default.Close, contentDescription = "Remove ${item.food.food.name}") }
        }
        HorizontalDivider()
    }
    open?.let { i ->
        val item = items.getOrNull(i) ?: return@let
        AmountSheet(remember(i, item) { AmountRequest(item.food, item.amount, confirm = "Save") }, onConfirm = {
            open = null
            onAmount(i, it.amount)
        }, onDismiss = { open = null })
    }
}

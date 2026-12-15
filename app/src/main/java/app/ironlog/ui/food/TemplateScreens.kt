package app.ironlog.ui.food

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.MealSlotEntity
import app.ironlog.data.db.TemplateWithItems
import app.ironlog.data.food.DiaryRepository
import app.ironlog.data.food.FoodPick
import app.ironlog.data.food.FoodRepository
import app.ironlog.data.food.TemplateDraft
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.calc.TypedAmount
import app.ironlog.domain.model.FoodSettings
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.ChoiceField
import app.ironlog.ui.components.EmptyState
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.nav.TemplateEditorRoute
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Templates and meal slots: both are short lists of the diary repository. */
@HiltViewModel
class FoodListsViewModel @Inject constructor(
    private val diary: DiaryRepository,
    private val sharer: FoodSharer,
    val messages: FoodMessages,
) : ViewModel() {
    val templates: StateFlow<List<TemplateWithItems>> =
        diary.templates.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val slots: StateFlow<List<MealSlotEntity>> = diary.slots.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    fun share(context: android.content.Context, id: Long) = run { sharer.template(context, id) }

    fun deleteTemplate(id: Long) = run {
        diary.deleteTemplate(id)?.let { t -> messages.show("${t.template.name} deleted", "Undo") { diary.restoreTemplate(t) } }
    }

    fun addSlot(name: String) = run { diary.addSlot(name, (slots.value.maxOfOrNull { it.sortOrder } ?: -1) + 1) }

    fun rename(s: MealSlotEntity, name: String) = run { diary.updateSlots(listOf(s.copy(name = name))) }

    /** At least one meal stays visible. */
    fun show(s: MealSlotEntity, on: Boolean) = run {
        if (on || slots.value.count { it.isActive } > 1) diary.updateSlots(listOf(s.copy(isActive = on)))
    }

    fun move(s: MealSlotEntity, by: Int) = run {
        val list = slots.value.sortedBy { it.sortOrder }.toMutableList()
        val i = list.indexOfFirst { it.id == s.id }
        if (i < 0 || i + by !in list.indices) return@run
        list.add(i + by, list.removeAt(i))
        diary.updateSlots(list.mapIndexed { n, x -> x.copy(sortOrder = n) })
    }
}

/** Templates list (F-S7). */
@Composable
fun TemplatesScreen(
    onBack: () -> Unit,
    onEdit: (Long) -> Unit,
    onImport: (uri: String) -> Unit,
    vm: FoodListsViewModel = hiltViewModel(),
) {
    val pickFile = rememberShareFilePicker(onImport)
    val context = LocalContext.current
    val templates by vm.templates.collectAsStateWithLifecycle()
    val slots by vm.slots.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    FoodSnacks(vm.messages, snackbar)
    Scaffold(topBar = { BackTopBar("Templates", onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item { ActionRow(Icons.Default.Add, "New template") { onEdit(0) } }
            item { ActionRow(Icons.Default.FileOpen, "Open a shared recipe or template", pickFile) }
            if (templates.isEmpty()) {
                item { EmptyState("No templates yet", "Build one here, or log a meal and use ⋮ → Save as template on its card.") }
            }
            items(templates, key = { it.template.id }) { t ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { onEdit(t.template.id) }.padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(t.template.name, style = MaterialTheme.typography.titleMedium)
                        val slot = slots.firstOrNull { it.id == t.template.defaultMealSlotId }?.name
                        Text(
                            listOfNotNull(slot, Fmt.count(t.items.size, "food"), "used ${t.template.useCount}×").joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { vm.share(context, t.template.id) }) {
                        Icon(Icons.Default.Share, contentDescription = "Share ${t.template.name}")
                    }
                    IconButton(onClick = { vm.deleteTemplate(t.template.id) }) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete ${t.template.name}")
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

/** Meals of the day (F-S10): rename, reorder, hide, add. Hidden meals keep their entries. */
@Composable
fun MealSlotsScreen(onBack: () -> Unit, vm: FoodListsViewModel = hiltViewModel()) {
    val unsorted by vm.slots.collectAsStateWithLifecycle()
    val slots = unsorted.sortedBy { it.sortOrder }
    var naming by remember { mutableStateOf<MealSlotEntity?>(null) }
    var adding by remember { mutableStateOf(false) }
    Scaffold(topBar = { BackTopBar("Meals", onBack) }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            items(slots, key = { it.id }) { s ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { vm.move(s, -1) }, enabled = s != slots.first()) {
                        Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move ${s.name} up")
                    }
                    IconButton(onClick = { vm.move(s, 1) }, enabled = s != slots.last()) {
                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move ${s.name} down")
                    }
                    Text(
                        s.name,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f).clickable { naming = s }.padding(vertical = 16.dp, horizontal = 8.dp),
                    )
                    Switch(s.isActive, { vm.show(s, it) })
                }
            }
            if (slots.size < DiaryRepository.MAX_SLOTS) item { ActionRow(Icons.Default.Add, "Add a meal") { adding = true } }
            item {
                Text(
                    "Tap a name to change it. A hidden meal keeps its entries and still shows on days that used it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
    naming?.let { s ->
        NameDialog("Rename ${s.name}", s.name, { naming = null }) {
            vm.rename(s, it)
            naming = null
        }
    }
    if (adding) {
        NameDialog("New meal", "", { adding = false }, confirm = "Add") {
            vm.addSlot(it)
            adding = false
        }
    }
}

data class TemplateEditorState(
    val id: Long = 0,
    val name: String = "",
    val slotId: Long? = null,
    val items: List<PickItem> = emptyList(),
    val settings: FoodSettings = FoodSettings(),
    val error: String? = null,
    /** Edited since it opened. */
    val dirty: Boolean = false,
    val loaded: Boolean = false,
)

@HiltViewModel
class TemplateEditorViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val diary: DiaryRepository,
    private val foods: FoodRepository,
    private val settings: SettingsRepository,
    private val messages: FoodMessages,
) : ViewModel() {
    private val route = handle.toRoute<TemplateEditorRoute>()
    private val _state = MutableStateFlow(TemplateEditorState())
    val state: StateFlow<TemplateEditorState> = _state.asStateFlow()
    val slots: StateFlow<List<MealSlotEntity>> =
        diary.activeSlots.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            val s = settings.current().food
            val t = if (route.templateId == 0L) null else diary.template(route.templateId)
            _state.value = TemplateEditorState(
                t?.id ?: 0,
                t?.name.orEmpty(),
                t?.defaultSlotId,
                t?.let { foods.items(it.items) }.orEmpty(),
                s,
                loaded = true,
            )
        }
    }

    fun edit(transform: (TemplateEditorState) -> TemplateEditorState) = _state.update { transform(it).copy(error = null, dirty = true) }

    fun add(picks: List<FoodPick>) {
        viewModelScope.launch {
            val new = foods.items(picks)
            edit { it.copy(items = it.items + new) }
        }
    }

    fun setAmount(index: Int, a: TypedAmount) {
        viewModelScope.launch {
            val food = _state.value.items.getOrNull(index)?.let { foods.detail(it.food.id) } ?: return@launch
            edit { s -> s.copy(items = s.items.mapIndexed { i, x -> if (i == index) PickItem(food, a) else x }) }
        }
    }

    fun remove(index: Int) = edit { s -> s.copy(items = s.items.filterIndexed { i, _ -> i != index }) }

    fun save(onDone: () -> Unit) {
        val s = _state.value
        val error = when {
            s.name.isBlank() -> "Give it a name"
            s.items.isEmpty() -> "Add at least one food"
            else -> null
        }
        if (error != null) return _state.update { it.copy(error = error) }
        viewModelScope.launch {
            diary.saveTemplate(TemplateDraft(s.id, s.name, s.slotId, s.items.map { FoodPick(it.food.id, it.amount) }))
            messages.show("Template “${s.name.trim()}” saved")
            onDone()
        }
    }
}

/** Template editor (F-S7, N6.1). */
@Composable
fun TemplateEditorScreen(onBack: () -> Unit, vm: TemplateEditorViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val slots by vm.slots.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf(false) }
    if (picking) {
        FoodPicker(remember { PickerTarget.Collect("Add foods") }, onClose = { picking = false }, onPicks = vm::add)
        return
    }
    val leave = guardedBack(s.dirty, onBack)
    Scaffold(topBar = { BackTopBar(if (s.id == 0L) "New template" else "Edit template", leave) }) { padding ->
        if (!s.loaded) return@Scaffold
        Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            WordField("Name", s.name, Modifier.fillMaxWidth().padding(horizontal = 16.dp)) { v -> vm.edit { it.copy(name = v) } }
            ChoiceField("Shown first for", s.slotId, listOf<Long?>(null) + slots.map { it.id }, { id ->
                slots.firstOrNull { it.id == id }?.name ?: "Any meal"
            }, { v -> vm.edit { it.copy(slotId = v) } })
            SectionHeader("Foods")
            PickItems(s.items, s.settings, vm::setAmount, vm::remove)
            ActionRow(Icons.Default.Add, "Add foods") { picking = true }
            if (s.items.isNotEmpty()) {
                val total = s.items.fold(Nutrients()) { acc, i ->
                    acc + (app.ironlog.domain.calc.FoodUnits.nutrients(i.food.spec, i.amount) ?: Nutrients())
                }
                Text(
                    "${FoodFmt.energy(total.kcal, s.settings.energyUnit)} · ${FoodFmt.macros(total)}",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(16.dp),
                )
            }
            s.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp)) }
            BigButton("Save template", { vm.save(onBack) }, Modifier.fillMaxWidth().padding(16.dp))
        }
    }
}

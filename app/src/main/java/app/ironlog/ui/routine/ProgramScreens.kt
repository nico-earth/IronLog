package app.ironlog.ui.routine

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.ProgramWithDays
import app.ironlog.data.db.RoutineEntity
import app.ironlog.data.repo.ProgramRepository
import app.ironlog.data.repo.RoutineRepository
import app.ironlog.domain.calc.WeekdaySchedule
import app.ironlog.domain.model.ProgramDayDraft
import app.ironlog.domain.model.ProgramDayType
import app.ironlog.domain.model.ProgramDraft
import app.ironlog.domain.model.ScheduleMode
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.ChoiceField
import app.ironlog.ui.components.ConfirmDialog
import app.ironlog.ui.components.EmptyState
import app.ironlog.ui.components.ReorderableColumn
import app.ironlog.ui.components.SwitchRow
import app.ironlog.ui.components.moved
import app.ironlog.ui.nav.ProgramEditorRoute
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// --- Program list ---

@HiltViewModel
class ProgramsViewModel @Inject constructor(private val programs: ProgramRepository) : ViewModel() {
    val programList: StateFlow<List<ProgramWithDays>?> = programs.programs.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        null
    )

    fun setActive(id: Long) {
        viewModelScope.launch { programs.setActive(id) }
    }

    fun deactivate() {
        viewModelScope.launch { programs.deactivate() }
    }

    fun duplicate(id: Long) {
        viewModelScope.launch { programs.duplicate(id) }
    }

    fun delete(id: Long) {
        viewModelScope.launch { programs.delete(id) }
    }
}

@Composable
fun ProgramsScreen(onBack: () -> Unit, onEdit: (Long) -> Unit, vm: ProgramsViewModel = hiltViewModel()) {
    val list by vm.programList.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf<ProgramWithDays?>(null) }
    Scaffold(
        topBar = { BackTopBar("Programs", onBack) },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = {
                onEdit(0)
            }, icon = { Icon(Icons.Default.Add, contentDescription = null) }, text = { Text("New program") })
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            if (list?.isEmpty() ==
                true
            ) {
                item { EmptyState("No programs", "A program is a rotation of workout, cardio, run and rest days.") }
            }
            items(list.orEmpty(), key = { it.program.id }) { p ->
                var menu by remember { mutableStateOf(false) }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable {
                        onEdit(p.program.id)
                    }.padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(p.program.name, style = MaterialTheme.typography.titleMedium)
                        val days = p.days.sortedBy { it.dayIndex }
                        Text(
                            days.joinToString(" · ") {
                                it.label
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (p.program.isActive) {
                            Text(
                                "Active · next: ${days.getOrNull(p.program.currentDayIndex)?.label.orEmpty()}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    if (p.program.isActive) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = "Active",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Program menu") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            if (p.program.isActive) {
                                DropdownMenuItem(text = { Text("Deactivate") }, onClick = {
                                    menu = false
                                    vm.deactivate()
                                })
                            } else {
                                DropdownMenuItem(text = { Text("Set active") }, onClick = {
                                    menu = false
                                    vm.setActive(p.program.id)
                                })
                            }
                            DropdownMenuItem(text = { Text("Duplicate") }, onClick = {
                                menu = false
                                vm.duplicate(p.program.id)
                            })
                            DropdownMenuItem(text = { Text("Delete") }, onClick = {
                                menu = false
                                confirmDelete = p
                            })
                        }
                    }
                }
                HorizontalDivider()
            }
        }
    }
    confirmDelete?.let { p ->
        ConfirmDialog(
            title = "Delete “${p.program.name}”?",
            text = "Routines and workout history are kept.",
            confirmLabel = "Delete",
            onConfirm = {
                confirmDelete = null
                vm.delete(p.program.id)
            },
            onDismiss = { confirmDelete = null },
        )
    }
}

// --- Program editor ---

data class ProgramEditorState(val draft: ProgramDraft = ProgramDraft(), val dirty: Boolean = false, val loaded: Boolean = false)

/** Program editor (SPEC F3.4, S3b). Rotation mode only in M1 (weekday mode is F3.4b SHOULD). */
@HiltViewModel
class ProgramEditorViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val programs: ProgramRepository,
    routines: RoutineRepository,
) : ViewModel() {
    private val programId = savedStateHandle.toRoute<ProgramEditorRoute>().programId
    private val _state = MutableStateFlow(ProgramEditorState())
    val state: StateFlow<ProgramEditorState> = _state.asStateFlow()
    val routineList: StateFlow<List<RoutineEntity>> = routines.routines.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        emptyList()
    )
    private var nextKey = -1L

    init {
        viewModelScope.launch {
            val d = if (programId != 0L) programs.draft(programId) ?: ProgramDraft() else ProgramDraft(makeActive = true)
            _state.value = ProgramEditorState(d, loaded = true)
        }
    }

    private fun edit(t: (ProgramDraft) -> ProgramDraft) = _state.update { it.copy(draft = t(it.draft), dirty = true) }

    private fun editDay(key: Long, t: (ProgramDayDraft) -> ProgramDayDraft) = edit { d ->
        d.copy(
            days = d.days.map {
                if (it.key ==
                    key
                ) {
                    t(it)
                } else {
                    it
                }
            }
        )
    }

    fun setName(v: String) = edit { it.copy(name = v) }

    fun setActive(v: Boolean) = edit { it.copy(makeActive = v) }

    fun addDay() = edit { d ->
        val weekday = WeekdaySchedule.defaultWeekdays(d.days.size + 1).last()
        d.copy(days = d.days + ProgramDayDraft(label = "", type = ProgramDayType.ROUTINE, weekday = weekday, key = nextKey--))
    }

    fun removeDay(key: Long) = edit { d -> d.copy(days = d.days.filterNot { it.key == key }) }

    fun move(from: Int, to: Int) = edit { d -> d.copy(days = d.days.moved(from, to)) }

    fun setLabel(key: Long, v: String) = editDay(key) { it.copy(label = v) }

    fun setType(key: Long, t: ProgramDayType) = editDay(key) {
        it.copy(
            type = t,
            routineId = if (t ==
                ProgramDayType.ROUTINE
            ) {
                it.routineId
            } else {
                null
            }
        )
    }

    fun setRoutine(key: Long, r: RoutineEntity?) = editDay(key) { day ->
        day.copy(routineId = r?.id, label = if (day.label.isBlank() && r != null) r.name else day.label)
    }

    fun setCardioPlan(key: Long, v: String) = editDay(key) { it.copy(cardioPlan = v) }

    /** F3.4b: switching to weekdays pins each day to Mon, Tue, … unless it already has a weekday. */
    fun setMode(m: ScheduleMode) = edit { d ->
        val defaults = WeekdaySchedule.defaultWeekdays(d.days.size)
        d.copy(scheduleMode = m, days = d.days.mapIndexed { i, day -> if (day.weekday == null) day.copy(weekday = defaults[i]) else day })
    }

    fun setWeekday(key: Long, weekday: Int) = editDay(key) { it.copy(weekday = weekday) }

    fun save(onSaved: () -> Unit) {
        viewModelScope.launch {
            programs.save(_state.value.draft)
            onSaved()
        }
    }
}

@Composable
fun ProgramEditorScreen(onBack: () -> Unit, onNewRoutine: () -> Unit, vm: ProgramEditorViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val routines by vm.routineList.collectAsStateWithLifecycle()
    var confirmLeave by remember { mutableStateOf(false) }
    val d = state.draft
    BackHandler(enabled = state.dirty) { confirmLeave = true }
    Scaffold(
        topBar = {
            BackTopBar(if (d.id == 0L) "New program" else "Edit program", onBack = { if (state.dirty) confirmLeave = true else onBack() }) {
                TextButton(onClick = { vm.save(onBack) }, enabled = state.loaded) { Text("Save") }
            }
        },
    ) { padding ->
        if (!state.loaded) return@Scaffold
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            OutlinedTextField(
                value = d.name,
                onValueChange = vm::setName,
                label = { Text("Program name") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            )
            SwitchRow("Active program", d.makeActive, vm::setActive, subtitle = "Home shows its next day")
            ChoiceField("Schedule", d.scheduleMode, ScheduleMode.entries, { it.scheduleLabel() }, vm::setMode)
            Text(
                if (d.scheduleMode == ScheduleMode.WEEKDAYS) {
                    "Each day is pinned to a weekday; Home shows today's day, or the next one. Weekdays with no day are rest days."
                } else {
                    "Days rotate in order; after the last day it starts again. Drag ≡ to reorder."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp, 8.dp),
            )
            ReorderableColumn(items = d.days, keyOf = { it.key }, onMove = vm::move) { index, day, handle, _ ->
                DayCard(index, day, d.scheduleMode, routines, handle, vm, onNewRoutine)
            }
            TextButton(onClick = vm::addDay, modifier = Modifier.padding(8.dp).heightIn(min = 48.dp)) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text("Add day")
            }
        }
    }
    if (confirmLeave) {
        ConfirmDialog(
            title = "Discard changes?",
            text = "Your edits to this program are not saved.",
            confirmLabel = "Discard",
            onConfirm = {
                confirmLeave = false
                onBack()
            },
            onDismiss = { confirmLeave = false },
        )
    }
}

@Composable
private fun DayCard(
    index: Int,
    day: ProgramDayDraft,
    mode: ScheduleMode,
    routines: List<RoutineEntity>,
    handle: Modifier,
    vm: ProgramEditorViewModel,
    onNewRoutine: () -> Unit
) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.DragHandle, contentDescription = "Drag to reorder", modifier = handle.padding(12.dp).size(24.dp))
                Text(
                    "Day ${index + 1}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { vm.removeDay(day.key) }) { Icon(Icons.Default.Close, contentDescription = "Remove day") }
            }
            if (mode == ScheduleMode.WEEKDAYS) {
                ChoiceField("Weekday", day.weekday ?: 1, (1..7).toList(), { weekdayName(it) }, { vm.setWeekday(day.key, it) })
            }
            ChoiceField("Type", day.type, ProgramDayType.entries, { it.label }, { vm.setType(day.key, it) })
            OutlinedTextField(
                value = day.label,
                onValueChange = { vm.setLabel(day.key, it) },
                label = { Text("Label (e.g. Chest)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            when (day.type) {
                ProgramDayType.ROUTINE -> {
                    ChoiceField(
                        "Routine",
                        routines.firstOrNull { it.id == day.routineId },
                        listOf<RoutineEntity?>(null) + routines,
                        { it?.name ?: "Choose a routine" },
                        { vm.setRoutine(day.key, it) },
                    )
                    TextButton(onClick = onNewRoutine, modifier = Modifier.padding(start = 8.dp)) { Text("Create a new routine") }
                }
                ProgramDayType.CARDIO, ProgramDayType.RUN -> OutlinedTextField(
                    value = day.cardioPlan,
                    onValueChange = { vm.setCardioPlan(day.key, it) },
                    label = { Text("Plan (e.g. 30 min easy run)") },
                    modifier = Modifier.fillMaxWidth().padding(16.dp, 4.dp, 16.dp, 12.dp),
                )
                ProgramDayType.REST -> Box(Modifier.size(8.dp))
            }
        }
    }
}

private fun ScheduleMode.scheduleLabel(): String = when (this) {
    ScheduleMode.ROTATION -> "Rotation (next day after each workout)"
    ScheduleMode.WEEKDAYS -> "Fixed weekdays"
}

private fun weekdayName(n: Int): String =
    java.time.DayOfWeek.of(n).getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault())

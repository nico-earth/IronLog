package app.ironlog.ui.routine

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ironlog.domain.calc.Progression
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.domain.model.ProgressionRule
import app.ironlog.domain.model.RoutineExerciseDraft
import app.ironlog.domain.model.SetType
import app.ironlog.domain.model.WeightUnit
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.ConfirmDialog
import app.ironlog.ui.components.KeypadSheet
import app.ironlog.ui.components.ReorderableColumn
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.picker.ExercisePickerSheet

@Composable
fun RoutineEditorScreen(
    onBack: () -> Unit,
    onCreateExercise: (String) -> Unit,
    createdExerciseId: Long?,
    consumeCreated: () -> Unit,
    vm: RoutineEditorViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val infos by vm.infos.collectAsStateWithLifecycle()
    val keypad by vm.keypad.collectAsState()
    var picker by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    LaunchedEffect(createdExerciseId) {
        createdExerciseId?.let {
            vm.addExercises(listOf(it))
            consumeCreated()
        }
    }
    val tryBack = { if (state.dirty) confirmLeave = true else onBack() }
    BackHandler(enabled = state.dirty) { confirmLeave = true }
    Scaffold(
        topBar = {
            BackTopBar(if (state.id == 0L) "New routine" else "Edit routine", onBack = tryBack) {
                TextButton(onClick = { vm.save(onBack) }, enabled = state.loaded) { Text("Save") }
            }
        },
        bottomBar = {
            if (state.selected.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().background(
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    ).navigationBarsPadding().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${state.selected.size} selected", modifier = Modifier.weight(1f))
                    FilledTonalButton(onClick = vm::groupSelected, enabled = state.canGroup, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Group as superset")
                    }
                }
            }
        },
    ) { padding ->
        if (!state.loaded) return@Scaffold
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            OutlinedTextField(
                value = state.name,
                onValueChange = vm::setName,
                label = { Text("Routine name") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            OutlinedTextField(
                value = state.notes,
                onValueChange = { vm.setNotes(it) },
                label = { Text("Notes") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            RoutineProgressionRow(state, vm::setRoutineProgression, vm::followRoutine)
            if (state.items.size >= 2) {
                Text(
                    "Drag ≡ to reorder. Tick 2+ consecutive exercises to group a superset.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp, 8.dp),
                )
            }
            ReorderableColumn(items = state.items, keyOf = { it.key }, onMove = vm::move) { _, item, handle, dragging ->
                RoutineExerciseCard(item, infos[item.ex.exerciseId], state, handle, dragging, vm)
            }
            BigButton(
                "Add exercises",
                onClick = { picker = true },
                icon = Icons.Default.Add,
                colors = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(),
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            )
        }
    }
    keypad?.let { KeypadSheet(it.request, onChange = vm::onKeypadChange, onDone = vm::closeKeypad, onNext = vm::keypadNext) }
    if (picker) {
        ExercisePickerSheet(
            title = "Add exercises",
            multiSelect = true,
            onPicked = {
                picker = false
                vm.addExercises(it)
            },
            onCreate = {
                picker = false
                onCreateExercise(it)
            },
            onDismiss = { picker = false },
        )
    }
    if (confirmLeave) {
        ConfirmDialog(
            title = "Discard changes?",
            text = "Your edits to this routine are not saved.",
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
private fun RoutineExerciseCard(
    item: EditorItem,
    info: ExerciseInfo?,
    state: RoutineEditorState,
    handle: Modifier,
    dragging: Boolean,
    vm: RoutineEditorViewModel,
) {
    var menu by remember { mutableStateOf(false) }
    var notesOpen by remember { mutableStateOf(item.ex.notes.isNotEmpty()) }
    val ex = item.ex
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(
            containerColor = with(MaterialTheme.colorScheme) { if (dragging) surfaceContainerHighest else surfaceContainer },
        ),
    ) {
        Row {
            if (ex.supersetGroup != null) Box(Modifier.width(6.dp).height(48.dp).background(MaterialTheme.colorScheme.primary))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.DragHandle, contentDescription = "Drag to reorder", modifier = handle.padding(12.dp).size(24.dp))
                    Column(Modifier.weight(1f)) {
                        if (ex.supersetGroup !=
                            null
                        ) {
                            Text("Superset", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                        Text(
                            info?.name.orEmpty(),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Checkbox(checked = item.key in state.selected, onCheckedChange = { vm.toggleSelected(item.key) })
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Exercise menu") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            if (ex.supersetGroup != null) {
                                DropdownMenuItem(text = { Text("Remove from superset") }, onClick = {
                                    menu = false
                                    vm.ungroup(item.key)
                                })
                            }
                            DropdownMenuItem(text = { Text("Notes") }, onClick = {
                                menu = false
                                notesOpen = true
                            })
                            DropdownMenuItem(text = { Text("Apply set 1 targets to all sets") }, onClick = {
                                menu = false
                                vm.applyToAll(item.key, 0)
                            })
                            DropdownMenuItem(text = { Text("Remove") }, onClick = {
                                menu = false
                                vm.remove(item.key)
                            })
                        }
                    }
                }
                Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Set", Modifier.width(44.dp), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                    Text("Reps", Modifier.weight(2f), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                    Text(state.unit.label, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                    Text("RPE", Modifier.weight(0.8f), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                    Box(Modifier.width(40.dp))
                }
                var working = 0
                ex.sets.forEachIndexed { i, set ->
                    val badge = if (set.setType == SetType.WORKING) (++working).toString() else set.setType.badge
                    TargetRow(item.key, i, badge, set, state.unit, vm)
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
                    TextButton(onClick = { vm.addSet(item.key) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Text("Add set")
                    }
                    Box(Modifier.weight(1f))
                    Text("Rest " + (ex.restSec?.let { Fmt.duration(it.toLong()) } ?: "default"), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { vm.stepRest(item.key, -15) }) { Text("−15") }
                    TextButton(onClick = { vm.stepRest(item.key, 15) }) { Text("+15") }
                }
                if (info?.trackingType?.usesReps != false) {
                    ProgressionRow(ex, info, state.unit, state.routineRule) { vm.setProgression(item.key, it) }
                }
                if (notesOpen) {
                    OutlinedTextField(
                        value = ex.notes,
                        onValueChange = { vm.setNotes(item.key, it) },
                        label = { Text("Exercise notes") },
                        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    )
                }
            }
        }
    }
}

/**
 * The routine's rule for all its exercises that follow it (SPEC F12): Settings' default, or its own.
 * Exercises with their own rule keep it; one tap makes them follow.
 */
@Composable
private fun RoutineProgressionRow(state: RoutineEditorState, onRule: (ProgressionRule?) -> Unit, onFollow: () -> Unit) {
    val own = state.progression
    val shown = own?.label ?: "${state.defaultRule.label} (Settings default)"
    Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) {
        RuleMenu("Progression for all exercises: $shown", "Settings default (${state.defaultRule.label})", onRule)
        if (state.ownRules > 0) {
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (state.ownRules == 1) "1 exercise keeps its own" else "${state.ownRules} exercises keep their own",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onFollow, modifier = Modifier.heightIn(min = 48.dp)) { Text("Make all follow") }
            }
        }
    }
}

/** "Progression: Double (routine) · step 5 lb" with a menu (SPEC F12). The step itself is set per exercise (exercise editor). */
@Composable
private fun ProgressionRow(
    ex: RoutineExerciseDraft,
    info: ExerciseInfo?,
    globalUnit: WeightUnit,
    routineRule: ProgressionRule,
    onRule: (ProgressionRule?) -> Unit,
) {
    val unit = info?.unit(globalUnit) ?: globalUnit
    val step = Progression.step(info?.weightIncrementKg, info?.movementPattern, info?.mechanic, unit)
    val rule = ex.progression ?: routineRule
    val detail = when {
        rule == ProgressionRule.OFF -> "prefill = last time"
        info?.trackingType?.usesWeight == false -> "adds reps"
        else -> "step ${Units.formatNumber(step)} ${unit.label}"
    }
    val whose = if (ex.progression == null) " (routine)" else ""
    Box(Modifier.padding(horizontal = 4.dp)) {
        RuleMenu("Progression: ${rule.label}$whose · $detail", "Same as routine (${routineRule.label})", onRule)
    }
}

/** A rule picker; [follow] is the first choice and sends null. */
@Composable
private fun RuleMenu(text: String, follow: String, onRule: (ProgressionRule?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(text, style = MaterialTheme.typography.bodySmall)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            (listOf(null) + ProgressionRule.entries).forEach { r ->
                DropdownMenuItem(
                    text = { Text(r?.label ?: follow) },
                    onClick = {
                        open = false
                        onRule(r)
                    },
                )
            }
        }
    }
}

@Composable
private fun TargetRow(
    key: Long,
    index: Int,
    badge: String,
    set: app.ironlog.domain.model.RoutineSetDraft,
    unit: WeightUnit,
    vm: RoutineEditorViewModel
) {
    var typeMenu by remember { mutableStateOf(false) }
    Row(Modifier.padding(horizontal = 12.dp, vertical = 2.dp).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(44.dp)) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant).clickable {
                    typeMenu =
                        true
                },
                contentAlignment = Alignment.Center,
            ) { Text(badge, style = MaterialTheme.typography.titleSmall) }
            DropdownMenu(expanded = typeMenu, onDismissRequest = { typeMenu = false }) {
                SetType.entries.forEach { t ->
                    DropdownMenuItem(text = { Text(t.label) }, onClick = {
                        typeMenu = false
                        vm.setType(key, index, t)
                    })
                }
            }
        }
        Cell(set.repsMin?.toString() ?: "–", 1f) { vm.openKeypad(key, index, TargetField.REPS_MIN) }
        Text("–", Modifier.padding(horizontal = 2.dp))
        Cell(set.repsMax?.toString() ?: "–", 1f) { vm.openKeypad(key, index, TargetField.REPS_MAX) }
        Cell(set.weightKg?.let { Units.formatWeight(it, unit) } ?: "–", 1f) { vm.openKeypad(key, index, TargetField.WEIGHT) }
        Cell(set.rpe?.let { Units.formatNumber(it) } ?: "–", 0.8f) { vm.openKeypad(key, index, TargetField.RPE) }
        IconButton(onClick = {
            vm.removeSet(key, index)
        }, modifier = Modifier.size(40.dp)) { Icon(Icons.Default.Close, contentDescription = "Remove set") }
    }
}

@Composable
private fun RowScope.Cell(text: String, weight: Float, onClick: () -> Unit) {
    Box(
        Modifier.weight(weight).height(48.dp).padding(horizontal = 2.dp).clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.titleMedium) }
}

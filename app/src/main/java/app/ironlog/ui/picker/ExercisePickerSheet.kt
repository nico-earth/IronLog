package app.ironlog.ui.picker

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ironlog.domain.calc.PickerTab
import app.ironlog.domain.model.Equipment
import app.ironlog.domain.model.MuscleGroup
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.FitText
import app.ironlog.ui.components.equipmentIcon

private val MuscleChips =
    listOf(MuscleGroup.CHEST, MuscleGroup.BACK, MuscleGroup.SHOULDERS, MuscleGroup.ARMS, MuscleGroup.LEGS, MuscleGroup.CORE)
private val EquipmentChips =
    listOf(
        Equipment.BARBELL,
        Equipment.DUMBBELL,
        Equipment.MACHINE,
        Equipment.CABLE,
        Equipment.BODYWEIGHT,
        Equipment.SMITH,
        Equipment.KETTLEBELL
    )

/**
 * Exercise picker sheet (SPEC F2 / S6). Opens on Recent every time. [multiSelect] = "tap several, then Add N";
 * otherwise a single tap picks (swap "Pick any…", alternatives).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExercisePickerSheet(
    title: String,
    multiSelect: Boolean,
    onPicked: (List<Long>) -> Unit,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
    excludeIds: Set<Long> = emptySet(),
    vm: PickerViewModel = hiltViewModel(key = "picker"),
) {
    LaunchedEffect(Unit) { vm.reset() }
    val state by vm.state.collectAsStateWithLifecycle()
    val input = state.input
    val query = vm.query
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxSize()) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 16.dp))
            OutlinedTextField(
                value = query,
                onValueChange = vm::setQuery,
                placeholder = { Text("Search all exercises", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = {
                            vm.setQuery("")
                        }) { Icon(Icons.Default.Clear, contentDescription = "Clear search") }
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MuscleChips.forEach { g ->
                    FilterChip(selected = g in input.filters.muscleGroups, onClick = { vm.toggleMuscle(g) }, label = { Text(g.label) })
                }
                EquipmentChips.forEach { e ->
                    FilterChip(selected = e in input.filters.equipment, onClick = { vm.toggleEquipment(e) }, label = { Text(e.label) })
                }
            }
            if (input.query.isBlank()) {
                PrimaryTabRow(selectedTabIndex = input.tab.ordinal) {
                    PickerTab.entries.forEach { t ->
                        Tab(selected = t == input.tab, onClick = { vm.setTab(t) }, text = { FitText(t.label) })
                    }
                }
            }
            val rows = state.rows.filter { it.exercise.id !in excludeIds }
            LazyColumn(Modifier.weight(1f)) {
                if (!state.loading && rows.isEmpty() && state.createName == null) {
                    item { EmptyTab(input.tab, input.query.isNotBlank()) }
                }
                items(rows, key = { it.exercise.id }) { row ->
                    PickerRowItem(row, multiSelect, selected = row.exercise.id in input.selected, onClick = {
                        if (multiSelect) vm.toggleSelected(row.exercise.id) else onPicked(listOf(row.exercise.id))
                    })
                    HorizontalDivider()
                }
                state.createName?.let { name ->
                    item {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { onCreate(name) }.padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.size(12.dp))
                            Text("Create “$name”", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
            if (multiSelect && input.selected.isNotEmpty()) {
                BigButton(
                    text = "Add ${input.selected.size}",
                    onClick = { onPicked(input.selected) },
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                )
            }
        }
    }
}

@Composable
private fun EmptyTab(tab: PickerTab, searching: Boolean) {
    val text = when {
        searching -> "No exercise matches."
        tab == PickerTab.RECENT -> "Nothing logged yet. Search or open All."
        tab == PickerTab.FREQUENT -> "No sets in the last 90 days yet."
        tab == PickerTab.FAVORITES -> "No favorites yet. Star exercises in the Library."
        else -> "No exercises."
    }
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
}

@Composable
private fun PickerRowItem(row: PickerRow, multiSelect: Boolean, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        app.ironlog.ui.components.ExerciseThumb(row.exercise)
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                row.exercise.name + if (row.exercise.isHidden) " (hidden)" else "",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                row.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (multiSelect) Checkbox(checked = selected, onCheckedChange = { onClick() })
    }
}

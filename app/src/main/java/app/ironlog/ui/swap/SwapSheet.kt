package app.ironlog.ui.swap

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
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import app.ironlog.domain.calc.SwapFilter
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.components.equipmentIcon

/** Swap sheet (SPEC F5.1/F5.2): chips, Your alternatives, Suggested (top 10), Pick any… */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SwapSheet(
    originalId: Long,
    inSessionIds: Set<Long>,
    onChoose: (Long) -> Unit,
    onPickAny: () -> Unit,
    onDismiss: () -> Unit,
    vm: SwapViewModel = hiltViewModel(key = "swap-$originalId"),
) {
    LaunchedEffect(originalId) { vm.load(originalId, inSessionIds) }
    val state by vm.state.collectAsStateWithLifecycle()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxSize()) {
            Text(
                "Swap ${state.original?.name.orEmpty()}",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 16.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SwapFilter.entries.forEach { f ->
                    FilterChip(selected = f in state.filters, onClick = { vm.toggleFilter(f) }, label = { Text(f.label) })
                }
            }
            LazyColumn(Modifier.weight(1f)) {
                if (state.yours.isNotEmpty()) {
                    item { SectionHeader("Your alternatives") }
                    items(state.yours, key = { "y${it.exercise.id}" }) { row ->
                        SwapRowItem(row, onClick = { onChoose(row.exercise.id) }, onPin = { vm.togglePin(row.exercise.id, row.pinned) })
                        HorizontalDivider()
                    }
                }
                item { SectionHeader("Suggested") }
                if (state.suggested.isEmpty()) {
                    item {
                        Text(
                            "Nothing matches these filters.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
                items(state.suggested, key = { "s${it.exercise.id}" }) { row ->
                    SwapRowItem(row, onClick = { onChoose(row.exercise.id) }, onPin = { vm.togglePin(row.exercise.id, row.pinned) })
                    HorizontalDivider()
                }
                item {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onPickAny).padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.Search, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.size(12.dp))
                        Text("Pick any exercise…", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun SwapRowItem(row: SwapRow, onClick: () -> Unit, onPin: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        app.ironlog.ui.components.ExerciseThumb(row.exercise)
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
            Text(row.exercise.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(row.muscles.ifEmpty { null }, row.last?.let { "last: $it" }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onPin) {
            Icon(
                if (row.pinned) Icons.Default.Star else Icons.Default.StarBorder,
                contentDescription = if (row.pinned) "Unpin alternative" else "Pin as alternative",
                tint = if (row.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

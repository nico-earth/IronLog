package app.ironlog.ui.workout

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.ironlog.ui.components.ReorderableColumn
import app.ironlog.ui.components.moved

/**
 * Drag-to-reorder for a live workout. The cards collapse to one line each here, because dragging a tall
 * card with its set rows through a scrolling list is clumsy. Every move is saved at once.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReorderExercisesSheet(cards: List<CardUi>, highlightId: Long?, onReorder: (List<Long>) -> Unit, onDismiss: () -> Unit) {
    var order by remember { mutableStateOf(cards.map { it.se.id }) }
    val byId = remember(cards) { cards.associateBy { it.se.id } }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Reorder exercises", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Done") }
            }
            Text(
                "Drag ≡ to move an exercise. Logged sets stay with their exercise.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ReorderableColumn(
                items = order.mapNotNull { byId[it] },
                keyOf = { it.se.id },
                onMove = { from, to ->
                    order = order.moved(from, to)
                    onReorder(order)
                },
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
            ) { _, card, handle, dragging ->
                val done = card.sets.count { it.set.isCompleted }
                val bg = when {
                    dragging -> MaterialTheme.colorScheme.secondaryContainer
                    card.se.id == highlightId -> MaterialTheme.colorScheme.surfaceContainerHighest
                    else -> MaterialTheme.colorScheme.surfaceContainer
                }
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp)).background(bg).heightIn(min = 64.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Default.DragHandle, contentDescription = "Drag ${card.name}", modifier = handle.padding(16.dp).size(24.dp))
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        card.supersetLabel?.let {
                            Text("Superset $it", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                        Text(
                            card.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        "$done/${card.sets.size}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 16.dp),
                    )
                }
            }
        }
    }
}

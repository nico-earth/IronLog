package app.ironlog.ui.progress

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.ironlog.data.db.AiReviewEntity
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val ReviewWeekFmt = DateTimeFormatter.ofPattern("d MMM yyyy")

private fun weekLabel(r: AiReviewEntity) = "Week of " + LocalDate.ofEpochDay(r.weekStart).format(ReviewWeekFmt)

/**
 * AI weekly review on the Progress tab (M5 block 5). Latest review open; older ones collapsed under "Older reviews".
 * Hidden entirely when the feature was never used.
 */
@Composable
fun AiReviewCard(reviews: List<AiReviewEntity>, onDelete: (AiReviewEntity) -> Unit) {
    val latest = reviews.firstOrNull() ?: return
    var expanded by rememberSaveable { mutableStateOf<Long?>(null) }
    var showOlder by rememberSaveable { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ReviewHeader("Coach's review · ${weekLabel(latest).removePrefix("Week of ")}") { onDelete(latest) }
            Text(latest.text, style = MaterialTheme.typography.bodyMedium)
            Text(
                "Written by Claude from your weekly totals. It can be wrong; trust your body and your log.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val older = reviews.drop(1)
            if (older.isNotEmpty()) {
                TextButton(onClick = { showOlder = !showOlder }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(if (showOlder) "Hide older reviews" else "Older reviews (${older.size})")
                }
                if (showOlder) {
                    older.forEach { r ->
                        TextButton(
                            onClick = { expanded = if (expanded == r.id) null else r.id },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(weekLabel(r)) }
                        if (expanded == r.id) {
                            Text(r.text, style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = { onDelete(r) }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReviewHeader(title: String, onDelete: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = onDelete, modifier = Modifier.heightIn(min = 48.dp)) { Text("Delete") }
    }
}

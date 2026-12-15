package app.ironlog.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.ironlog.data.db.SessionFull
import app.ironlog.data.db.SetLogEntity
import app.ironlog.data.repo.toPastSet
import app.ironlog.domain.calc.LogOrder
import app.ironlog.domain.calc.SetFormat
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.AppSettings
import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.domain.model.SetType
import app.ironlog.ui.format.Fmt
import java.time.ZoneId

/** One completed set, with what the "As logged" list needs to show it. */
private data class LoggedSet(val set: SetLogEntity, val exerciseOrder: Int, val name: String, val badge: String, val value: String)

/** A run of consecutive sets of the same exercise in logged order. */
private data class LoggedBlock(val name: String, val sets: List<LoggedSet>, val timed: Boolean)

/**
 * The workout's completed sets in the order they were logged (SetLogEntity.completedAt), so supersets and
 * alternating exercises read as done. Consecutive sets of one exercise share a block.
 */
internal fun LazyListScope.loggedOrderItems(full: SessionFull, infos: Map<Long, ExerciseInfo>, settings: AppSettings) {
    val zone = runCatching { ZoneId.of(full.session.zoneId) }.getOrDefault(ZoneId.systemDefault())
    val all = full.exercises.sortedBy { it.sessionExercise.sortOrder }.flatMapIndexed { order, ex ->
        val info = infos[ex.sessionExercise.exerciseId]
        val unit = info?.unit(settings.unitWeight) ?: settings.unitWeight
        var working = 0
        ex.sets.sortedBy { it.setIndex }.mapNotNull { set ->
            val badge = if (set.setType == SetType.WORKING) "Set ${++working}" else set.setType.label
            if (!set.isCompleted) return@mapNotNull null
            val value = listOfNotNull(
                set.distanceM?.let { Units.formatDistance(it, settings.unitDistance, withUnit = true) },
                SetFormat.compact(set.toPastSet(), unit).ifEmpty { null },
                set.rpe?.let { "@${Fmt.rpe(it)}" },
            ).joinToString(" · ").ifEmpty { "–" }
            LoggedSet(set, order, info?.name ?: "Exercise", badge, value)
        }
    }
    val ordered = LogOrder.sorted(all, { it.set.completedAt }, { it.exerciseOrder }, { it.set.setIndex })
    val blocks = mutableListOf<LoggedBlock>()
    for (s in ordered) {
        val timed = s.set.completedAt != null
        val last = blocks.lastOrNull()
        if (last != null && last.timed == timed && last.sets.last().set.sessionExerciseId == s.set.sessionExerciseId) {
            blocks[blocks.lastIndex] = last.copy(sets = last.sets + s)
        } else {
            blocks += LoggedBlock(s.name, listOf(s), timed)
        }
    }
    if (blocks.isEmpty()) {
        item { Text("No sets logged.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        return
    }
    itemsIndexed(blocks) { i, block ->
        if (!block.timed && (i == 0 || blocks[i - 1].timed)) {
            Text(
                "No log time recorded (imported sets), in plan order:",
                Modifier.padding(16.dp, 12.dp, 16.dp, 0.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Card(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    block.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                block.sets.forEach { s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            s.set.completedAt?.let { Fmt.time(it, zone) }.orEmpty(),
                            Modifier.width(72.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            s.badge,
                            Modifier.width(80.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(s.value, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}

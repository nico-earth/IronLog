package app.ironlog.ui.workout

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ironlog.data.db.ExerciseHistoryRow
import app.ironlog.domain.calc.E1rm
import app.ironlog.domain.calc.SetFormat
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.DistanceUnit
import app.ironlog.domain.model.E1rmFormula
import app.ironlog.domain.model.PastSet
import app.ironlog.domain.model.SetType
import app.ironlog.domain.model.WeightUnit
import app.ironlog.ui.format.Fmt

private const val PAGE = 10

/**
 * "View history" during a workout: every finished session of this exercise, newest first, ten at a time,
 * each set on its own line (type, weight × reps or L/R, RPE, notes) with the session's best e1RM.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistorySheet(
    name: String,
    vm: WorkoutViewModel,
    exerciseId: Long,
    unit: WeightUnit,
    distance: DistanceUnit,
    formula: E1rmFormula,
    onDismiss: () -> Unit,
) {
    val rows by remember(exerciseId) { vm.history(exerciseId) }.collectAsStateWithLifecycle(initialValue = null)
    var shown by remember { mutableIntStateOf(PAGE) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        val sessions = remember(rows) { rows.orEmpty().groupBy { it.sessionId }.values.toList() }
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val best = sessions.flatten().mapNotNull { e1rm(it, unit, formula)?.let { v -> v to it } }.maxByOrNull { it.first }
                    val summary = listOfNotNull(
                        Fmt.count(sessions.size, "workout"),
                        best?.let { (v, r) ->
                            "best e1RM ${Units.formatWeight(
                                Units.toKg(v, unit),
                                unit,
                                withUnit = true
                            )} (${Fmt.date(r.startedAt, r.zoneId)})"
                        },
                    ).joinToString(" · ")
                    Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (rows != null && sessions.isEmpty()) {
                item {
                    Text(
                        "No finished workouts with this exercise yet.",
                        Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            items(sessions.take(shown), key = { it.first().sessionId }) { sets ->
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                SessionSets(sets, unit, distance, formula)
            }
            if (sessions.size > shown) {
                item {
                    TextButton(onClick = { shown += PAGE }, modifier = Modifier.padding(horizontal = 8.dp).heightIn(min = 48.dp)) {
                        Text("Show ${minOf(PAGE, sessions.size - shown)} more")
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionSets(sets: List<ExerciseHistoryRow>, unit: WeightUnit, distance: DistanceUnit, formula: E1rmFormula) {
    val first = sets.first()
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row {
            Column(Modifier.weight(1f)) {
                Text(Fmt.date(first.startedAt, first.zoneId), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(
                    "${first.sessionName} · ${Fmt.ago(first.startedAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            sets.mapNotNull { e1rm(it, unit, formula) }.maxOrNull()?.let {
                Text(
                    "e1RM ${Units.formatWeight(Units.toKg(it, unit), unit)}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        var working = 0
        sets.sortedBy { it.setIndex }.forEach { s ->
            val badge = if (s.setType == SetType.WORKING) (++working).toString() else s.setType.badge
            Row(Modifier.padding(top = 2.dp)) {
                Text(
                    badge,
                    Modifier.width(36.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(historyValue(s, unit, distance), style = MaterialTheme.typography.bodyLarge)
            }
            s.notes?.let {
                Text(
                    it,
                    Modifier.padding(start = 36.dp),
                    style = MaterialTheme.typography.bodySmall,
                    fontStyle = FontStyle.Italic,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** "100 × 8 @8", "BW × 12", "10/9 reps", "1.5 km · 8:00". */
fun historyValue(s: ExerciseHistoryRow, unit: WeightUnit, distance: DistanceUnit? = null): String {
    val past = PastSet(
        s.setIndex, s.setType, s.weightKg, s.reps, s.durationSec, s.distanceM, s.rpe, s.repsLeft, s.repsRight,
        s.weightLeftKg, s.weightRightKg, s.durationLeftSec, s.durationRightSec,
    )
    return listOfNotNull(
        distance?.let { d -> s.distanceM?.let { Units.formatDistance(it, d, withUnit = true) } },
        SetFormat.compact(past, unit).ifEmpty { null },
    ).joinToString(" · ").ifEmpty { "–" } + (s.rpe?.let { " @${Fmt.rpe(it)}" } ?: "")
}

private fun e1rm(s: ExerciseHistoryRow, unit: WeightUnit, formula: E1rmFormula): Double? {
    if (!s.setType.isWorking || s.weightKg == null || s.reps == null || s.reps <= 0) return null
    return E1rm.estimate(Units.fromKg(s.weightKg, unit), s.reps, formula)
}

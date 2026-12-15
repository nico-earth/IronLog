package app.ironlog.ui.importer

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ironlog.data.importer.JefitPreview
import app.ironlog.domain.calc.ExerciseSearch
import app.ironlog.domain.calc.jefit.JefitEras
import app.ironlog.domain.calc.jefit.JefitHistory
import app.ironlog.domain.calc.jefit.JefitProposal
import app.ironlog.domain.calc.jefit.JefitUnits
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.ChoiceField
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.picker.ExercisePickerSheet
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

internal object JefitText {
    private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy")

    fun date(d: LocalDate): String = d.format(DATE)

    fun units(u: JefitUnits): String = if (u == JefitUnits.METRIC) "kg, km, cm" else "lb, mi, in"

    fun weightUnit(u: JefitUnits): String = if (u == JefitUnits.METRIC) "kg" else "lb"
}

@Composable
fun JefitImportScreen(onBack: () -> Unit, vm: JefitImportViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val goBack = { if (!vm.back()) onBack() }
    BackHandler(enabled = state.step != JefitStep.PICK && state.step != JefitStep.DONE) { goBack() }
    Scaffold(topBar = { BackTopBar(title(state.step), onBack = goBack) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
            when (state.step) {
                JefitStep.PICK -> PickStep(state.busy, vm)
                JefitStep.HISTORY -> HistoryStep(state, vm)
                JefitStep.EXERCISES -> ExercisesStep(state, vm)
                JefitStep.CONFIRM -> ConfirmStep(state.preview!!, state.busy, vm)
                JefitStep.IMPORTING -> ImportingStep(state.progress)
                JefitStep.DONE -> DoneStep(state, vm, onBack)
            }
        }
    }
}

private fun title(step: JefitStep): String = when (step) {
    JefitStep.PICK -> "Import from Jefit"
    JefitStep.HISTORY -> "1 of 3 · Your history"
    JefitStep.EXERCISES -> "2 of 3 · Exercises"
    JefitStep.CONFIRM -> "3 of 3 · Check and import"
    JefitStep.IMPORTING -> "Importing…"
    JefitStep.DONE -> "Import finished"
}

@Composable
private fun PickStep(busy: Boolean, vm: JefitImportViewModel) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::pick) }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Bring your Jefit history into IronLog: workouts, sets, cardio, body measurements and exercise notes.",
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            "In Jefit, export your data as CSV (Jefit e-mails you the file), save the .csv on this phone, then choose it here. " +
                "Nothing is written until you confirm on the last step, and importing the same file again only adds what is new.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        BigButton("Choose Jefit CSV…", onClick = {
            launcher.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "application/octet-stream", "*/*"))
        }, enabled = !busy, modifier = Modifier.fillMaxWidth())
        if (busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Reading the file and matching exercises…")
        }
    }
}

@Composable
private fun HistoryStep(state: JefitImportUiState, vm: JefitImportViewModel) {
    val eras = state.eras ?: return
    var pick by remember { mutableStateOf<DatePick?>(null) }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            state.summary?.let { Text(it, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge) }
            Text(
                "Jefit stores each number in the unit and time zone your phone had on that day. " +
                    "IronLog found the changes below in your file; correct them if they look wrong.",
                Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SectionHeader("Units")
            UnitRow("Lifts and cardio", eras, eras.units.switchDay) { pick = DatePick.Units(eras.units.switchDay) }
            UnitRow("Body weight", eras, eras.units.bodySwitchDay, JefitText::weightUnit) { pick = DatePick.Body(eras.units.bodySwitchDay) }
            Text(
                "Body measurements are read as cm or inches per value (Jefit kept old cm values after a switch).",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SectionHeader("Time zones") { TextButton(onClick = vm::addZone) { Text("Add") } }
            eras.zones.forEachIndexed { i, span ->
                val from = if (i == 0) "From the start" else "From ${JefitText.date(span.from)}"
                ChoiceField(
                    label = from,
                    value = span.zone,
                    options = (JefitHistory.CANDIDATE_ZONES + span.zone).distinct(),
                    display = { it.id.replace('_', ' ') },
                    onSelect = { vm.setZone(i, it) },
                )
                if (i > 0) {
                    Row(Modifier.padding(horizontal = 8.dp)) {
                        TextButton(onClick = { pick = DatePick.Zone(i, span.from) }) { Text("Change date") }
                        TextButton(onClick = { vm.removeZone(i) }) { Text("Remove") }
                    }
                }
                HorizontalDivider()
            }
        }
        BigButton("Next: exercises", onClick = vm::next, modifier = Modifier.fillMaxWidth().padding(16.dp))
    }
    pick?.let { p ->
        DateDialog(
            initial = p.initial ?: LocalDate.now(),
            allowNone = p !is DatePick.Zone,
            onPicked = { day ->
                when (p) {
                    is DatePick.Units -> vm.setUnitSwitch(day)
                    is DatePick.Body -> vm.setBodySwitch(day)
                    is DatePick.Zone -> day?.let { vm.setZoneFrom(p.index, it) }
                }
                pick = null
            },
            onDismiss = { pick = null },
        )
    }
}

private sealed interface DatePick {
    val initial: LocalDate?

    data class Units(override val initial: LocalDate?) : DatePick

    data class Body(override val initial: LocalDate?) : DatePick

    data class Zone(val index: Int, override val initial: LocalDate?) : DatePick
}

@Composable
private fun UnitRow(
    label: String,
    eras: JefitEras,
    switchDay: LocalDate?,
    show: (JefitUnits) -> String = JefitText::units,
    onClick: () -> Unit,
) {
    val u = eras.units
    val text = if (switchDay == null || u.before == u.after) {
        "${show(u.after)} throughout"
    } else {
        "${show(u.before)} until ${JefitText.date(switchDay.minusDays(1))}, then ${show(u.after)}"
    }
    Column(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
    HorizontalDivider()
}

@Composable
private fun DateDialog(initial: LocalDate, allowNone: Boolean, onPicked: (LocalDate?) -> Unit, onDismiss: () -> Unit) {
    val picker = rememberDatePickerState(initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                onPicked(picker.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() } ?: initial)
            }) { Text("OK") }
        },
        dismissButton = {
            Row {
                if (allowNone) TextButton(onClick = { onPicked(null) }) { Text("No switch") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    ) { DatePicker(picker) }
}

private enum class RowFilter(val label: String) { CREATE("New"), MATCHED("Matched"), ALL("All") }

@Composable
private fun ExercisesStep(state: JefitImportUiState, vm: JefitImportViewModel) {
    var filter by remember { mutableStateOf(RowFilter.ALL) }
    var editing by remember { mutableStateOf<JefitRowUi?>(null) }
    var picking by remember { mutableStateOf<JefitRowUi?>(null) }
    val rows = state.rows
    val creates = rows.count { it.creates }
    // Several Jefit spellings can become one new exercise: count what gets created.
    val newExercises = rows.mapNotNull { (it.choice as? JefitProposal.Create)?.name?.let(ExerciseSearch::normalize) }.distinct().size
    val entries = rows.sumOf { it.row.logs }
    val matchedEntries = rows.filter { !it.creates }.sumOf { it.row.logs }
    Column(Modifier.fillMaxSize()) {
        Text(
            "${rows.size - creates} of ${rows.size} Jefit exercises go to library exercises " +
                "(${matchedEntries * PERCENT / entries.coerceAtLeast(1)}% of your entries). " +
                if (creates == 0) {
                    "Tap one to change it."
                } else {
                    "The other $creates become ${Fmt.count(newExercises, "new exercise")} of your own " +
                        "(some are spellings of the same one), set up like the closest library exercise. Tap one to change it."
                },
            Modifier.padding(16.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RowFilter.entries.forEach { f ->
                val n = when (f) {
                    RowFilter.CREATE -> creates
                    RowFilter.MATCHED -> rows.size - creates
                    RowFilter.ALL -> rows.size
                }
                FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text("${f.label} ($n)") })
            }
        }
        val shown = when (filter) {
            RowFilter.CREATE -> rows.filter { it.creates }
            RowFilter.MATCHED -> rows.filter { !it.creates }
            RowFilter.ALL -> rows
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 8.dp)) {
            items(shown, key = { it.row.key }) { r -> MappingRow(r) { editing = r } }
        }
        BigButton("Next: check", onClick = vm::next, enabled = !state.busy, modifier = Modifier.fillMaxWidth().padding(16.dp))
    }
    editing?.let { r ->
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(r.row.jefitName) },
            text = { Text("Imported as: ${r.label}") },
            confirmButton = {
                TextButton(onClick = {
                    picking = r
                    editing = null
                }) { Text("Pick exercise") }
            },
            dismissButton = {
                Row {
                    if (r.changed) {
                        TextButton(onClick = {
                            vm.resetChoice(r.row.key)
                            editing = null
                        }) { Text("Undo change") }
                    }
                    if (!r.creates) {
                        TextButton(onClick = {
                            vm.createNew(r.row.key, r.row.jefitName)
                            editing = null
                        }) { Text("Make new") }
                    }
                }
            },
        )
    }
    picking?.let { r ->
        ExercisePickerSheet(
            title = "Import \"${r.row.jefitName}\" as",
            multiSelect = false,
            onPicked = { ids ->
                ids.firstOrNull()?.let { vm.choose(r.row.key, it) }
                picking = null
            },
            onCreate = { typed ->
                vm.createNew(r.row.key, typed.ifBlank { r.row.jefitName })
                picking = null
            },
            onDismiss = { picking = null },
        )
    }
}

private const val PERCENT = 100

@Composable
private fun MappingRow(r: JefitRowUi, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(r.row.jefitName, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                Fmt.count(r.row.logs, "entry", "entries") + if (r.row.custom) " · Jefit custom" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "becomes", Modifier.padding(horizontal = 8.dp).size(18.dp))
        Text(
            r.label,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = if (r.creates) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
    HorizontalDivider()
}

@Composable
private fun ConfirmStep(p: JefitPreview, busy: Boolean, vm: JefitImportViewModel) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            p.firstDate?.let {
                Text("History from ${JefitText.date(LocalDate.parse(it))} to ${JefitText.date(LocalDate.parse(p.lastDate))}")
            }
            val fresh = p.sessions - p.alreadyImported
            Line(
                Fmt.count(fresh, "new workout"),
                if (fresh > 0 &&
                    p.cardioSessions > 0
                ) {
                    "${Fmt.count(p.cardioSessions, "workout")} in the file are cardio only"
                } else {
                    null
                }
            )
            if (p.alreadyImported > 0) Line(Fmt.count(p.alreadyImported, "workout"), "already imported, skipped")
            Line(Fmt.count(p.sets, "set"), "in the file")
            Line(Fmt.count(p.body, "body entry", "body entries"), "in the file; ones already there are skipped")
            Line(Fmt.count(p.exercisesToCreate, "new exercise"), "of your own")
            if (p.skipped > 0) Line(Fmt.count(p.skipped, "entry", "entries"), "can't be read; listed in the import log")
            Spacer(Modifier.size(8.dp))
            Text(
                "Before importing, a copy of your current data is saved in app storage. Personal records are recalculated afterwards.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        BigButton("Import", onClick = vm::import, enabled = !busy, modifier = Modifier.fillMaxWidth().padding(16.dp))
    }
}

@Composable
private fun Line(value: String, detail: String?) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(value, style = MaterialTheme.typography.titleMedium)
        detail?.let { Text("  $it", color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun ImportingStep(progress: Float) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        Text("Writing workouts… ${(progress * PERCENT).toInt()}%")
        Text("Keep IronLog open until this finishes.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DoneStep(state: JefitImportUiState, vm: JefitImportViewModel, onDone: () -> Unit) {
    val r = state.report ?: return
    val saveLog = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri -> uri?.let(vm::saveLog) }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Line(Fmt.count(r.sessionsAdded, "workout"), "added")
            if (r.sessionsAlreadyImported > 0) Line(Fmt.count(r.sessionsAlreadyImported, "workout"), "were already there")
            Line(Fmt.count(r.setsAdded, "set"), null)
            Line(Fmt.count(r.bodyAdded, "body entry", "body entries"), null)
            Line(Fmt.count(r.exercisesCreated, "exercise"), "created, ${r.exercisesMapped} matched")
            // Notes and corrections belong to the workouts written now; on a re-import nothing was written.
            val wrote = r.sessionsAdded > 0
            if (wrote && r.notesAttached > 0) Line(Fmt.count(r.notesAttached, "note"), "attached")
            if (wrote && r.minutesFixed > 0) Line(Fmt.count(r.minutesFixed, "cardio time"), "typed in minutes, corrected")
            if (wrote && r.distancesFixed.isNotEmpty()) {
                Line(
                    Fmt.count(r.distancesFixed.size, "cardio distance"),
                    "with a misplaced decimal point, corrected"
                )
            }
            if (r.skipped.isNotEmpty()) Line(Fmt.count(r.skipped.size, "entry", "entries"), "left out (see the log)")
            state.safetyBackup?.let {
                Text("Your data from before the import is saved as $it.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(onClick = { saveLog.launch("jefit-import-log.txt") }, modifier = Modifier.fillMaxWidth()) {
                Text(if (state.logSaved) "Import log saved" else "Save import log…")
            }
        }
        BigButton("Done", onClick = onDone, modifier = Modifier.fillMaxWidth().padding(16.dp))
    }
}

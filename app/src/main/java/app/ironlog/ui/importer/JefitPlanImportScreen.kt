package app.ironlog.ui.importer

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.importer.JefitPlanImporter
import app.ironlog.data.importer.PlanDayReview
import app.ironlog.data.importer.PlanImportResult
import app.ironlog.data.importer.PlanItem
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.components.SwitchRow
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PlanImportUi(
    val busy: Boolean = false,
    val error: String? = null,
    val days: List<PlanDayReview> = emptyList(),
    val ticked: Set<String> = emptySet(),
    val makeActive: Boolean = false,
    val result: PlanImportResult? = null,
)

/** Settings → Backup & import → Import Jefit routines (from Jefit's workout plan CSV). */
@HiltViewModel
class JefitPlanImportViewModel @Inject constructor(private val importer: JefitPlanImporter) : ViewModel() {
    private val _ui = MutableStateFlow(PlanImportUi())
    val ui: StateFlow<PlanImportUi> = _ui.asStateFlow()

    fun pick(uri: Uri) {
        _ui.value = PlanImportUi(busy = true)
        viewModelScope.launch {
            val days = runCatching { importer.read(uri) }.getOrNull()
            if (days == null) {
                _ui.value =
                    PlanImportUi(
                        error = "That isn't a Jefit workout plan CSV (expected columns Day Number, Day Name, Exercise Name, Sets)."
                    )
                return@launch
            }
            val review = importer.review(days)
            _ui.value =
                PlanImportUi(days = review, ticked = review.flatMap { d -> d.items.filter { it.preselected }.map { it.key } }.toSet())
        }
    }

    fun toggle(key: String) = _ui.update { it.copy(ticked = if (key in it.ticked) it.ticked - key else it.ticked + key) }

    fun toggleDay(day: PlanDayReview) = _ui.update { s ->
        val keys = day.items.map { it.key }.toSet()
        s.copy(ticked = if (keys.all { it in s.ticked }) s.ticked - keys else s.ticked + keys)
    }

    fun setActive(on: Boolean) = _ui.update { it.copy(makeActive = on) }

    fun import() {
        val s = _ui.value
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            val result = runCatching { importer.import(s.days, s.ticked, s.makeActive) }
            _ui.update {
                it.copy(
                    busy = false,
                    result = result.getOrNull(),
                    error = result.exceptionOrNull()?.let { e ->
                        "Import failed: ${e.message}"
                    }
                )
            }
        }
    }
}

private val LastFmt = DateTimeFormatter.ofPattern("d MMM yyyy")

@Composable
fun JefitPlanImportScreen(onBack: () -> Unit, vm: JefitPlanImportViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::pick) }
    Scaffold(topBar = { BackTopBar("Import Jefit routines", onBack) }) { padding ->
        val result = ui.result
        when {
            result != null -> ResultPage(result, onBack, Modifier.padding(padding))
            ui.days.isEmpty() -> Column(
                Modifier.fillMaxSize().padding(padding).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    "Pick the workout plan CSV exported from Jefit. Each Jefit day becomes a routine with the exercises you " +
                        "tick, their number of sets and Jefit's rest time. Reps and weights stay empty: they prefill from your " +
                        "history. The days also become a new program, \"Jefit plan\"; your current program stays.",
                )
                Text(
                    "Exercises you did on that day in the last 6 months are ticked for you. Import your Jefit history first so " +
                        "the names match.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                BigButton(
                    if (ui.busy) "Reading…" else "Choose CSV file…",
                    onClick = { picker.launch(arrayOf("text/*", "application/octet-stream")) },
                    enabled = !ui.busy,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            else -> ReviewPage(ui, vm, Modifier.padding(padding))
        }
    }
}

@Composable
private fun ReviewPage(ui: PlanImportUi, vm: JefitPlanImportViewModel, modifier: Modifier) {
    val days = ui.days.count { d -> d.items.any { it.key in ui.ticked } }
    Column(modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f)) {
            ui.days.forEach { day ->
                item(key = "day-${day.number}") {
                    val n = day.items.count { it.key in ui.ticked }
                    SectionHeader("${day.name}: $n of ${day.items.size}") {
                        TextButton(onClick = { vm.toggleDay(day) }) {
                            Text(if (day.items.all { it.key in ui.ticked }) "None" else "All")
                        }
                    }
                }
                items(day.items, key = { it.key }) { item -> PlanRow(item, item.key in ui.ticked) { vm.toggle(item.key) } }
            }
        }
        SwitchRow("Make \"Jefit plan\" my active program", ui.makeActive, vm::setActive, subtitle = "Off: switch later in Programs")
        ui.error?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error) }
        BigButton(
            if (ui.busy) "Importing…" else "Import $days routine${if (days == 1) "" else "s"} (${ui.ticked.size} exercises)",
            onClick = vm::import,
            enabled = !ui.busy && ui.ticked.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        )
    }
}

@Composable
private fun PlanRow(item: PlanItem, checked: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onToggle).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
        Column(Modifier.weight(1f)) {
            Text(item.exerciseName, style = MaterialTheme.typography.bodyLarge)
            val details = buildList {
                if (item.exerciseId == null) add("new exercise")
                if (item.exerciseName != item.jefitName && item.exerciseId != null) add("Jefit: ${item.jefitName}")
                add("${item.sets} set${if (item.sets == 1) "" else "s"}")
                add(item.lastOnDay?.let { "last on this day ${it.format(LastFmt)}" } ?: "never on this day")
            }
            Text(
                details.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ResultPage(r: PlanImportResult, onDone: () -> Unit, modifier: Modifier) {
    Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Imported", style = MaterialTheme.typography.headlineSmall)
        Text("${r.routines.size} routines: ${r.routines.joinToString(", ")}")
        Text("${r.exercises} exercises${if (r.created > 0) ", ${r.created} of them new" else ""}")
        r.programName?.let {
            Text(if (r.active) "Program \"$it\" is now your active program." else "Program \"$it\" created. Make it active in Programs.")
        }
        BigButton("Done", onClick = onDone, modifier = Modifier.fillMaxWidth())
    }
}

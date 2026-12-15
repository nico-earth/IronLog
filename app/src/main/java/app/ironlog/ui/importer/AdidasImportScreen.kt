package app.ironlog.ui.importer

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.backup.BackupArchive
import app.ironlog.data.importer.AdidasImporter
import app.ironlog.data.importer.AdidasPreview
import app.ironlog.data.importer.AdidasReport
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.Units
import app.ironlog.domain.calc.adidas.AdidasSport
import app.ironlog.domain.model.DistanceUnit
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.components.SwitchRow
import app.ironlog.ui.format.Fmt
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AdidasImportUi(
    val busy: Boolean = false,
    val progress: Float? = null,
    val error: String? = null,
    val preview: AdidasPreview? = null,
    val include: Set<AdidasSport> = setOf(AdidasSport.RUN, AdidasSport.WALK, AdidasSport.TRAINING),
    val unit: DistanceUnit = DistanceUnit.KM,
    val report: AdidasReport? = null,
    val safetyName: String? = null,
)

/** Settings → Backup & import → Import Adidas Running (the Sport-sessions ZIP of the Adidas data export). */
@HiltViewModel
class AdidasImportViewModel @Inject constructor(
    private val importer: AdidasImporter,
    private val archive: BackupArchive,
    private val settings: SettingsRepository,
) : ViewModel() {
    private val _ui = MutableStateFlow(AdidasImportUi())
    val ui: StateFlow<AdidasImportUi> = _ui.asStateFlow()

    fun pick(uri: Uri) {
        _ui.value = AdidasImportUi(busy = true)
        viewModelScope.launch {
            val unit = settings.current().unitDistance
            val preview = runCatching { importer.read(uri) }
            _ui.value = when {
                preview.isFailure -> AdidasImportUi(error = "Can't read that file: ${preview.exceptionOrNull()?.message}")
                preview.getOrNull() == null -> AdidasImportUi(
                    error = "No Adidas sessions in that ZIP. Pick Sport-sessions.zip (or the whole export), not User.zip.",
                )
                else -> AdidasImportUi(preview = preview.getOrNull(), unit = unit)
            }
        }
    }

    fun toggle(sport: AdidasSport) = _ui.update { it.copy(include = if (sport in it.include) it.include - sport else it.include + sport) }

    fun import() {
        val s = _ui.value
        val preview = s.preview ?: return
        _ui.update { it.copy(busy = true, progress = 0f, error = null) }
        viewModelScope.launch {
            val result = runCatching {
                val safety = archive.writeSafetyCopy("pre-adidas-import")
                _ui.update { it.copy(safetyName = safety.name) }
                importer.import(preview, s.include) { done, total ->
                    _ui.update { it.copy(progress = if (total == 0) 1f else done.toFloat() / total) }
                }
            }
            _ui.update {
                it.copy(
                    busy = false,
                    progress = null,
                    report = result.getOrNull(),
                    error = result.exceptionOrNull()?.let { e ->
                        "Import failed: ${e.message}. Nothing was lost: your data is in the safety copy."
                    },
                )
            }
        }
    }

    override fun onCleared() {
        if (_ui.value.report == null) importer.discard()
    }
}

@Composable
fun AdidasImportScreen(onBack: () -> Unit, vm: AdidasImportViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::pick) }
    Scaffold(topBar = { BackTopBar("Import Adidas Running", onBack) }) { padding ->
        val modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp)
        val preview = ui.preview
        val report = ui.report
        when {
            report != null -> Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ReportPage(report, ui.safetyName, onBack)
            }
            preview != null -> Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) { PreviewPage(ui, preview, vm) }
            else -> Column(modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    "Pick Sport-sessions.zip from your Adidas Running data export. Runs and walks come in with their map, " +
                        "splits and running PRs; runs without GPS become treadmill entries; Adidas Training workouts become " +
                        "gym sessions of bodyweight exercises.",
                )
                Text(
                    "Nothing is sent anywhere. A safety copy of your data is saved first, and importing the same file again adds nothing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (ui.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                BigButton(
                    if (ui.busy) "Reading…" else "Choose ZIP file…",
                    onClick = { picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
                    enabled = !ui.busy,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun PreviewPage(ui: AdidasImportUi, p: AdidasPreview, vm: AdidasImportViewModel) {
    fun dist(m: Double) = Units.formatDistance(m, ui.unit, withUnit = true)
    Text("${Fmt.count(p.sessions.size, "session")} from ${p.firstDate} to ${p.lastDate}", style = MaterialTheme.typography.titleMedium)
    SectionHeader("What to import")
    SwitchRow(
        "Runs",
        AdidasSport.RUN in ui.include,
        { vm.toggle(AdidasSport.RUN) },
        subtitle = "${Fmt.count(p.runs, "run")} with GPS, ${dist(p.runM)}" +
            if (p.withoutGps > 0) ", ${Fmt.count(p.withoutGps, "run")} without GPS (treadmill)" else "",
    )
    SwitchRow("Walks", AdidasSport.WALK in ui.include, {
        vm.toggle(AdidasSport.WALK)
    }, subtitle = "${Fmt.count(p.walks, "walk")}, ${dist(p.walkM)}")
    SwitchRow(
        "Adidas Training workouts",
        AdidasSport.TRAINING in ui.include,
        { vm.toggle(AdidasSport.TRAINING) },
        subtitle = "${Fmt.count(p.trainings, "workout")}: ${p.exercisesMatched} exercises from your library, " +
            "${p.exercisesNew} new bodyweight exercises",
    )
    SectionHeader("Good to know")
    val notes = buildList {
        if (p.alreadyImported > 0) add("${Fmt.count(p.alreadyImported, "session")} already imported: skipped.")
        if (p.overlapping > 0) add("${Fmt.count(p.overlapping, "run")} overlap one recorded in IronLog: IronLog's copy is kept.")
        add("Training sets keep the time you spent; reps are Adidas's targets (the export has no reps done).")
        add("Left and right sides are separate sets, marked Left / Right.")
        if (p.unnamedSets > 0) add("${Fmt.count(p.unnamedSets, "set")} from video workouts have no exercise name in the export: left out.")
        if (p.other > 0) add("${Fmt.count(p.other, "session")} of other sports: left out.")
        add("Heart-rate curves and weather aren't imported.")
    }
    notes.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
    ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    ui.progress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) }
    BigButton(
        if (ui.busy) "Importing…" else "Import",
        onClick = vm::import,
        enabled = !ui.busy && ui.include.isNotEmpty(),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
}

@Composable
private fun ReportPage(r: AdidasReport, safetyName: String?, onDone: () -> Unit) {
    Text("Imported", style = MaterialTheme.typography.headlineSmall)
    val lines = buildList {
        add("${Fmt.count(r.runs, "run")} and ${Fmt.count(r.walks, "walk")} with GPS")
        if (r.cardio > 0) add("${Fmt.count(r.cardio, "treadmill entry", "treadmill entries")}")
        add("${Fmt.count(r.trainings, "training workout")} (${Fmt.count(r.sets, "set")})")
        if (r.exercisesCreated > 0) add("${Fmt.count(r.exercisesCreated, "new exercise")} in your library")
        if (r.alreadyImported > 0) add("${Fmt.count(r.alreadyImported, "session")} already there: skipped")
        if (r.overlapping > 0) add("${Fmt.count(r.overlapping, "run")} already recorded in IronLog: skipped")
    }
    lines.forEach { Text(it) }
    if (r.failed.isNotEmpty()) {
        Text("Not imported (${r.failed.size}):", color = MaterialTheme.colorScheme.error)
        r.failed.take(MAX_FAILED_SHOWN).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
    }
    safetyName?.let {
        Text(
            "Your data before the import is saved as $it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    Text(
        "Running PRs are updated. To send these to Health Connect, use Settings → Health Connect → Send all history.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    BigButton("Done", onClick = onDone, modifier = Modifier.fillMaxWidth())
}

private const val MAX_FAILED_SHOWN = 20

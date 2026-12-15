package app.ironlog.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import app.ironlog.BuildConfig
import app.ironlog.data.backup.AutoBackupState
import app.ironlog.data.backup.AutoBackupStore
import app.ironlog.data.backup.BackupArchive
import app.ironlog.data.backup.BackupFormatException
import app.ironlog.data.backup.CsvExporter
import app.ironlog.data.backup.ImportMode
import app.ironlog.data.backup.RestoreBundle
import app.ironlog.data.repo.ImportOutcome
import app.ironlog.data.repo.ProgressRepository
import app.ironlog.data.repo.RunRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.BackupRotation
import app.ironlog.domain.calc.Gpx
import app.ironlog.domain.calc.GpxTypes
import app.ironlog.domain.model.ActivityType
import app.ironlog.domain.model.SessionStatus
import app.ironlog.service.WorkAutoBackupScheduler
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.ConfirmDialog
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.components.SwitchRow
import app.ironlog.ui.format.Fmt
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class BackupUiState(
    val busy: Boolean = false,
    val message: String? = null,
    /** Parsed file waiting for the user to pick Merge or Replace all. */
    val pending: RestoreBundle? = null,
)

/**
 * Settings → Backup & import (SPEC S20): zip backup and restore (F13.1), auto-backup to a folder (F13.2), CSV export
 * (F13.3) and the way into the Jefit import (F13.4). Files go through the Storage Access Framework: no storage
 * permission, no network.
 */
@HiltViewModel
class BackupViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val archive: BackupArchive,
    private val csv: CsvExporter,
    private val progress: ProgressRepository,
    private val autoStore: AutoBackupStore,
    private val scheduler: WorkAutoBackupScheduler,
    private val runs: RunRepository,
    private val settings: SettingsRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(BackupUiState())
    val state: StateFlow<BackupUiState> = _state.asStateFlow()

    val auto: StateFlow<AutoBackupState> = autoStore.state.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(STOP_MS),
        AutoBackupState()
    )

    /** Manual backups use minutes only, so auto-backup rotation (seconds in the name) never deletes them. */
    fun suggestedName(): String = "ironlog-backup-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm"))}.zip"

    fun suggestedCsvName(): String = "ironlog-csv-${LocalDate.now()}.zip"

    fun export(uri: Uri) = run("Export") {
        val out = withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri, "wt") } ?: error("Can't write to that file")
        val photos = archive.write(out)
        "Backup saved" + if (photos > 0) " (with ${Fmt.count(photos, "photo")})." else "."
    }

    fun exportCsv(uri: Uri) = run("CSV export") {
        val out = withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri, "wt") } ?: error("Can't write to that file")
        val rows = csv.write(out)
        "Spreadsheet export saved: sets, cardio, body and runs (${Fmt.count(rows, "set")})."
    }

    fun read(uri: Uri) = run("Read") {
        val input = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri) } ?: error("Can't read that file")
        val bundle = archive.read(input)
        _state.update { it.copy(pending = bundle) }
        null
    }

    fun cancelImport() = _state.update { it.copy(pending = null) }

    /** Replace-all first writes an automatic pre-import backup to app storage (F13.1). */
    fun import(mode: ImportMode) {
        val bundle = _state.value.pending ?: return
        _state.update { it.copy(pending = null) }
        run("Import") {
            val safety = if (mode == ImportMode.REPLACE_ALL) archive.writeSafetyCopy("pre-import") else null
            val r = archive.import(bundle, mode)
            progress.recomputeAll() // PR flags are a cache: rebuild them from the merged history
            runs.backfillEfforts() // running PRs too (not in backups: derived from the points)
            buildString {
                append("Imported ${Fmt.count(r.sessions, "workout")}, ${Fmt.count(r.routines, "routine")}, ")
                append("${Fmt.count(r.programs, "program")}, ${Fmt.count(r.exercises, "exercise")}, ${Fmt.count(r.sets, "set")}, ")
                append("${Fmt.count(r.activities, "GPS activity", "GPS activities")}.")
                if (r.skipped > 0) append(" Skipped ${r.skipped} already present.")
                safety?.let { append("\nPrevious data saved to ${it.name}.") }
            }
        }
    }

    /**
     * GPX import (M5, F7.13): each file becomes a finished activity. The type comes from the file's <type> or
     * name (run unless it says walk, hike or ride). Re-importing the same file adds nothing.
     */
    fun importGpx(uris: List<Uri>) = run("GPX import") {
        val unit = settings.current().unitDistance
        var added = 0
        var dupes = 0
        val failed = mutableListOf<String>()
        uris.forEach { uri ->
            val name = displayName(uri) ?: "file"
            val outcome = runCatching {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val bytes = input.readNBytesCompat(MAX_GPX_BYTES + 1)
                        require(bytes.size <= MAX_GPX_BYTES) { "too big" }
                        bytes.decodeToString()
                    }
                } ?: error("can't read")
                val track = withContext(Dispatchers.Default) { Gpx.parse(text) }
                val first = track.points.firstOrNull() ?: return@runCatching ImportOutcome.Empty
                val sourceId = "${first.t}-${track.points.size}"
                runs.importTrack(track, GpxTypes.of(track.type, track.name) ?: ActivityType.RUN, unit, SOURCE_GPX, sourceId)
            }.getOrElse { e ->
                failed += "$name (${e.message})"
                null
            }
            when (outcome) {
                is ImportOutcome.Added -> added++
                ImportOutcome.Duplicate -> dupes++
                ImportOutcome.NoTimes -> failed += "$name (no times: a planned route, not a recording)"
                ImportOutcome.Empty -> failed += "$name (no track points)"
                null -> Unit
            }
        }
        buildString {
            append("Imported ${Fmt.count(added, "activity", "activities")}.")
            if (dupes > 0) append(" ${Fmt.count(dupes, "file")} already imported.")
            if (failed.isNotEmpty()) append("\nNot imported: ${failed.joinToString("; ")}.")
        }
    }

    private suspend fun displayName(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
    }

    // Auto-backup (F13.2)

    /** Keeps read/write access to the picked folder across reboots, then backs up once right away. */
    fun chooseFolder(tree: Uri) = run("Auto-backup") {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val resolver = context.contentResolver
        resolver.takePersistableUriPermission(tree, flags)
        auto.value.folder?.let(Uri::parse)?.takeIf {
            it != tree
        }?.let { old -> runCatching { resolver.releasePersistableUriPermission(old, flags) } }
        autoStore.setFolder(tree.toString(), folderName(tree))
        scheduler.sync()
        scheduler.runNow()
        "Auto-backup is on. The first backup is being written now."
    }

    fun turnOffAuto() = run("Auto-backup") {
        auto.value.folder?.let { f ->
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(f), flags) }
        }
        autoStore.setFolder(null, null)
        scheduler.sync()
        "Auto-backup is off. Backups already in the folder stay there."
    }

    fun backUpNow() = run("Auto-backup") {
        scheduler.runNow()
        "Backing up to the folder…"
    }

    fun setDebugEvery15Min(on: Boolean) = viewModelScope.launch {
        autoStore.setDebugEvery15Min(on)
        scheduler.sync()
    }

    private suspend fun folderName(tree: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
    }

    private fun run(what: String, block: suspend () -> String?) {
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            val msg = try {
                block()
            } catch (e: BackupFormatException) {
                "Not an IronLog backup: ${e.message}"
            } catch (e: Exception) {
                "$what failed: ${e.message}"
            }
            _state.update { it.copy(busy = false, message = msg ?: it.message) }
        }
    }

    private companion object {
        const val STOP_MS = 5_000L
        const val SOURCE_GPX = "gpx"
        const val MAX_GPX_BYTES = 50 * 1024 * 1024
    }
}

@Composable
fun BackupScreen(
    onBack: () -> Unit,
    onJefit: () -> Unit,
    onJefitPlan: () -> Unit,
    onAdidas: () -> Unit,
    vm: BackupViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val auto by vm.auto.collectAsStateWithLifecycle()
    var confirmReplace by remember { mutableStateOf(false) }
    val exportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> uri?.let(vm::export) }
    val csvLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> uri?.let(vm::exportCsv) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::read) }
    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(vm::chooseFolder) }
    val gpxLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.importGpx(uris)
    }
    val enabled = !state.busy
    val scroll = rememberScrollState()
    // Results show at the top; the buttons that cause them (CSV, GPX import) sit further down.
    LaunchedEffect(state.message) { if (state.message != null) scroll.animateScrollTo(0) }
    Scaffold(topBar = { BackTopBar("Backup & import", onBack) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(scroll)) {
            state.message?.let {
                Text(it, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
                HorizontalDivider()
            }

            SectionHeader("Backup")
            Note(
                "One .zip file with everything: exercises and your photos, routines, programs, workouts, runs, body entries " +
                    "and settings. Keep it somewhere off the phone. Older .json backups can still be restored.",
            )
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BigButton("Back up now…", onClick = {
                    exportLauncher.launch(vm.suggestedName())
                }, enabled = enabled, modifier = Modifier.fillMaxWidth())
                OutlinedButton(
                    onClick = { importLauncher.launch(arrayOf("application/zip", "application/json", "text/plain", "*/*")) },
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Restore from a backup…") }
            }

            SectionHeader("Auto-backup")
            AutoBackupSection(auto, enabled, onChoose = { folderLauncher.launch(null) }, vm = vm)

            SectionHeader("Spreadsheet export")
            Note(
                "One .zip with four CSV files (sets, cardio, body, runs) in your units, for Google Sheets or Excel. " +
                    "For looking at, not for restoring: use a backup for that.",
            )
            OutlinedButton(
                onClick = { csvLauncher.launch(vm.suggestedCsvName()) },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            ) { Text("Export CSV…") }

            SectionHeader("Import")
            OutlinedButton(onClick = onJefit, enabled = enabled, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Text("Import from Jefit…")
            }
            OutlinedButton(onClick = onJefitPlan, enabled = enabled, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Text("Import Jefit routines…")
            }
            OutlinedButton(onClick = onAdidas, enabled = enabled, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Text("Import from Adidas Running…")
            }
            Note("GPX files from a watch, Strava, Garmin or another app. Pick one or several; files already imported are skipped.")
            OutlinedButton(
                onClick = {
                    gpxLauncher.launch(arrayOf("application/gpx+xml", "application/xml", "text/xml", "application/octet-stream", "*/*"))
                },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            ) { Text("Import runs (GPX)…") }
            if (state.busy) Text("Working…", Modifier.padding(16.dp))
        }
    }
    state.pending?.let { bundle ->
        val file = bundle.file
        val workouts = file.sessions.count { it.status == SessionStatus.FINISHED }
        AlertDialog(
            onDismissRequest = vm::cancelImport,
            title = { Text("Restore backup") },
            text = {
                Text(
                    "${Fmt.count(workouts, "workout")}, ${Fmt.count(file.routines.size, "routine")}, " +
                        "${Fmt.count(file.exercises.size, "exercise")}" +
                        (if (bundle.photoCount > 0) ", ${Fmt.count(bundle.photoCount, "photo")}" else "") + ".\n\n" +
                        "Merge adds what's missing (matched by id). Replace all wipes this phone's data first " +
                        "(a safety copy is kept in app storage).",
                )
            },
            confirmButton = { TextButton(onClick = { vm.import(ImportMode.MERGE) }) { Text("Merge") } },
            dismissButton = {
                TextButton(onClick = { confirmReplace = true }) { Text("Replace all", color = MaterialTheme.colorScheme.error) }
            },
        )
    }
    if (confirmReplace) {
        ConfirmDialog(
            title = "Replace all data?",
            text = "Everything on this phone is replaced by the backup. A safety copy of the current data is saved first.",
            confirmLabel = "Replace all",
            onConfirm = {
                confirmReplace = false
                vm.import(ImportMode.REPLACE_ALL)
            },
            onDismiss = { confirmReplace = false },
        )
    }
}

@Composable
private fun AutoBackupSection(auto: AutoBackupState, enabled: Boolean, onChoose: () -> Unit, vm: BackupViewModel) {
    if (!auto.enabled) {
        Note(
            "Pick a folder (for example one that Google Drive, Syncthing or your PC syncs) and IronLog writes a backup there " +
                "after every finished workout, cardio entry and run, and once a day if anything changed. " +
                "The newest ${BackupRotation.KEEP} are kept.",
        )
        BigButton("Choose backup folder…", onClick = onChoose, enabled = enabled, modifier = Modifier.fillMaxWidth().padding(16.dp))
        return
    }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Folder: ${auto.folderName ?: "chosen folder"}", style = MaterialTheme.typography.bodyLarge)
        Text(
            "After every finished workout, cardio entry and run, and daily if anything changed. Newest ${BackupRotation.KEEP} kept.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val last = auto.lastAt?.let { "Last backup: ${formatWhen(it)} · ${auto.lastFile.orEmpty()}" } ?: "No backup written yet."
        Text(last, style = MaterialTheme.typography.bodyMedium)
        auto.lastError?.let { err ->
            Text(
                "Last attempt failed${auto.lastErrorAt?.let { " (${formatWhen(it)})" }.orEmpty()}: $err",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
        TextButton(onClick = vm::backUpNow, enabled = enabled) { Text("Back up now") }
        TextButton(onClick = onChoose, enabled = enabled) { Text("Change folder") }
        TextButton(onClick = vm::turnOffAuto, enabled = enabled) { Text("Turn off") }
    }
    if (BuildConfig.DEBUG) {
        SwitchRow(
            label = "Debug: back up every 15 minutes",
            checked = auto.debugEvery15Min,
            onChange = vm::setDebugEvery15Min,
            subtitle = "Always writes, to check that only ${BackupRotation.KEEP} are kept",
        )
    }
}

@Composable
private fun Note(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private val WHEN = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.UK)

private fun formatWhen(millis: Long): String = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(WHEN)

/** InputStream.readNBytes is API 33+; minSdk is 29. Reads at most [max] bytes. */
private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (out.size() < max) {
        val n = read(buf, 0, minOf(buf.size, max - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

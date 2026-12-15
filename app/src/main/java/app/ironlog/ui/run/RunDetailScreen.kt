package app.ironlog.ui.run

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.GpsActivityEntity
import app.ironlog.data.repo.Burn
import app.ironlog.data.repo.EnergyRepository
import app.ironlog.data.repo.RunRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.toTrackPoint
import app.ironlog.domain.calc.BestEfforts
import app.ironlog.domain.calc.Effort
import app.ironlog.domain.calc.FlaggedEffort
import app.ironlog.domain.calc.Pace
import app.ironlog.domain.calc.RunEffort
import app.ironlog.domain.calc.RunningPrs
import app.ironlog.domain.calc.Split
import app.ironlog.domain.calc.TrackMath
import app.ironlog.domain.calc.TrackPoint
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.ActivityType
import app.ironlog.domain.model.AppSettings
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BurnButton
import app.ironlog.ui.components.ConfirmDialog
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.nav.RunDetailRoute
import app.ironlog.ui.theme.NumberStyle
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class RunDetailUi(
    val activity: GpsActivityEntity? = null,
    val route: List<TrackPoint> = emptyList(),
    /** Recomputed from the points in the current distance unit, so km ↔ mi always matches Settings. */
    val splits: List<Split> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val loading: Boolean = true,
    /** Best efforts at standard distances (F7.14, M5), flagged when they were a PR at the time. */
    val efforts: List<FlaggedEffort> = emptyList(),
)

@HiltViewModel
class RunDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repo: RunRepository,
    settings: SettingsRepository,
    private val energy: EnergyRepository,
) : ViewModel() {
    val id = savedStateHandle.toRoute<RunDetailRoute>().activityId
    val burn: StateFlow<Burn?> = energy.activity(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setOwnCalories(kcal: Int?) {
        burn.value?.let { b -> viewModelScope.launch { energy.setOwn(b.ref, kcal) } }
    }

    private val route = MutableStateFlow<List<TrackPoint>?>(null)

    init {
        viewModelScope.launch(Dispatchers.Default) {
            route.value = repo.points(id).filter { it.accepted }.map { it.toTrackPoint() }
        }
    }

    private val efforts = combine(repo.observe(id), repo.observeEfforts(id), repo.runEfforts) { a, mine, all ->
        if (a == null) return@combine emptyList()
        RunningPrs.flag(
            mine.map { Effort(it.distanceM, it.durationSec) },
            a.startedAt,
            a.type == ActivityType.RUN,
            all.map { RunEffort(it.activityId, it.startedAt, it.distanceM, it.durationSec) },
        )
    }

    val state: StateFlow<RunDetailUi> = combine(repo.observe(id), route, settings.settings, efforts) { a, r, s, e ->
        val pts = r.orEmpty()
        RunDetailUi(
            a,
            pts,
            TrackMath.splits(TrackMath.timeline(pts), Units.splitMeters(s.unitDistance)),
            s,
            loading = r == null,
            efforts = e
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RunDetailUi())

    fun setNotes(text: String) {
        viewModelScope.launch { repo.setNotes(id, text) }
    }

    fun setType(t: ActivityType) {
        viewModelScope.launch { repo.setType(id, t) }
    }

    fun delete(onDone: () -> Unit) {
        viewModelScope.launch {
            repo.delete(id)
            onDone()
        }
    }

    /** F7.13: GPX file in cache/gpx, shared through the system share sheet. */
    fun shareGpx(context: Context) {
        viewModelScope.launch {
            val xml = repo.gpx(id) ?: return@launch
            val a = state.value.activity ?: return@launch
            val file = withContext(Dispatchers.IO) {
                val dir = File(context.cacheDir, "gpx").apply { mkdirs() }
                File(dir, "ironlog-${a.type.name.lowercase()}-${Fmt.localDate(a.startedAt, a.zoneId)}.gpx").apply { writeText(xml) }
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            val send = Intent(Intent.ACTION_SEND).setType("application/gpx+xml").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(send, "Export GPX"))
        }
    }
}

/** S18 run summary/detail (F7.10): map, stats, splits, notes, GPX export, delete. */
@Composable
fun RunDetailScreen(onBack: () -> Unit, vm: RunDetailViewModel = hiltViewModel()) {
    val ui by vm.state.collectAsStateWithLifecycle()
    val burn by vm.burn.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var confirmDelete by remember { mutableStateOf(false) }
    var editingNotes by remember { mutableStateOf(false) }
    val a = ui.activity
    Scaffold(
        topBar = {
            BackTopBar(a?.let { "${it.type.label} · ${Fmt.date(it.startedAt, it.zoneId)}" } ?: "Run", onBack) {
                IconButton(onClick = { vm.shareGpx(context) }) { Icon(Icons.Default.Share, contentDescription = "Export GPX") }
                IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.Delete, contentDescription = "Delete") }
            }
        },
    ) { padding ->
        if (a == null) return@Scaffold
        val s = ui.settings
        val unit = s.unitDistance
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            RouteMap(ui.route, tiles = s.mapTiles, follow = false, modifier = Modifier.fillMaxWidth().height(260.dp))
            val ride = a.type == ActivityType.RIDE
            val stats = listOf(
                "Distance" to Units.formatDecimals(Units.fromMeters(a.distanceM, unit), 2) + " ${unit.label}",
                "Moving time" to Units.formatDuration(a.movingTimeSec),
                (if (ride) "Avg speed" else "Avg pace") to
                    if (ride) {
                        Units.formatSpeed(
                            Pace.kmh(a.movingTimeSec.toDouble(), a.distanceM),
                            unit
                        )
                    } else {
                        Units.formatPace(a.avgPaceSecPerKm, unit)
                    },
                "Elapsed" to Units.formatDuration(a.elapsedTimeSec),
                "Best km" to (a.bestKmSec?.let { Units.formatDuration(it.toLong()) } ?: "–"),
                "Climb (approx.)" to (a.elevationGainM?.let { "${it.toInt()} m" } ?: "–"),
            )
            stats.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp)) {
                    row.forEach { (label, value) ->
                        Column(Modifier.weight(1f).padding(4.dp)) {
                            Text(value, style = NumberStyle)
                            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            BurnButton(burn, vm::setOwnCalories)
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActivityType.entries.forEach { t ->
                    FilterChip(selected = t == a.type, onClick = { vm.setType(t) }, label = { Text(t.label) })
                }
            }
            SectionHeader("Notes") { TextButton(onClick = { editingNotes = true }) { Text(if (a.notes == null) "Add" else "Edit") } }
            a.notes?.let { Text(it, Modifier.padding(horizontal = 16.dp)) }
            if (ui.efforts.isNotEmpty()) {
                SectionHeader("Best efforts")
                EffortsTable(ui.efforts, unit)
            }
            SectionHeader("Splits")
            SplitsTable(ui.splits, unit, ride)
            Text(
                "Climb is from GPS altitude and only approximate.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
    if (confirmDelete) {
        ConfirmDialog(
            title = "Delete this ${a?.type?.label?.lowercase() ?: "run"}?",
            text = "The route, splits and stats are deleted. This can't be undone.",
            confirmLabel = "Delete",
            onConfirm = {
                confirmDelete = false
                vm.delete(onBack)
            },
            onDismiss = { confirmDelete = false },
        )
    }
    if (editingNotes && a != null) {
        var text by remember { mutableStateOf(a.notes.orEmpty()) }
        AlertDialog(
            onDismissRequest = { editingNotes = false },
            title = { Text("Notes") },
            text = { OutlinedTextField(text, { text = it }, modifier = Modifier.fillMaxWidth(), minLines = 3) },
            confirmButton = {
                TextButton(onClick = {
                    vm.setNotes(text)
                    editingNotes = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editingNotes = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun EffortsTable(efforts: List<FlaggedEffort>, unit: app.ironlog.domain.model.DistanceUnit) {
    efforts.forEach { e ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(BestEfforts.label(e.distanceM), Modifier.weight(1.2f))
            Text(Units.formatDuration(e.durationSec.toLong()), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(Units.formatPace(Pace.secPerKm(e.durationSec, e.distanceM), unit), Modifier.weight(1.2f))
            Box(Modifier.weight(0.8f)) {
                if (e.isPr) {
                    Text(
                        "PR",
                        Modifier.clip(
                            RoundedCornerShape(6.dp)
                        ).background(MaterialTheme.colorScheme.primary).padding(horizontal = 8.dp, vertical = 2.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun SplitsTable(splits: List<Split>, unit: app.ironlog.domain.model.DistanceUnit, ride: Boolean) {
    if (splits.isEmpty()) {
        Text("No splits yet.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val full = splits.filter { it.distanceM >= Units.splitMeters(unit) - 1 }
    val fastest = full.minByOrNull { it.durationSec }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        listOf(unit.label.uppercase(), if (ride) "Speed" else "Pace", "Time", "Elev").forEach {
            Text(it, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    splits.forEach { sp ->
        val secPerKm = Pace.secPerKm(sp.durationSec, sp.distanceM)
        val bold = sp == fastest
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 16.dp)) {
            val label = if (sp.distanceM >=
                Units.splitMeters(unit) - 1
            ) {
                "${sp.index + 1}"
            } else {
                Units.formatDecimals(Units.fromMeters(sp.distanceM, unit), 2)
            }
            val weight = if (bold) FontWeight.Bold else FontWeight.Normal
            Text(label, Modifier.weight(1f), fontWeight = weight)
            Text(
                if (ride) {
                    Units.formatSpeed(
                        Pace.kmh(sp.durationSec, sp.distanceM),
                        unit
                    )
                } else {
                    Units.formatPace(secPerKm, unit, withUnit = false)
                },
                Modifier.weight(1f),
                fontWeight = weight,
            )
            Text(Units.formatDuration(sp.durationSec.toLong()), Modifier.weight(1f), fontWeight = weight)
            Text(sp.elevationDeltaM?.let { "%+d m".format(it.toInt()) } ?: "–", Modifier.weight(1f), textAlign = TextAlign.Start)
        }
        HorizontalDivider()
    }
}

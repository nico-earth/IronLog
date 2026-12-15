package app.ironlog.ui.body

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.BodyMetricEntity
import app.ironlog.data.repo.BodyRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.ChartRange
import app.ironlog.domain.calc.DatedValue
import app.ironlog.domain.calc.ProgressCalc
import app.ironlog.domain.calc.Skinfolds
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.AppSettings
import app.ironlog.domain.model.BodyFatMethod
import app.ironlog.domain.model.BodyMetricType
import app.ironlog.domain.model.MetricKind
import app.ironlog.domain.model.WeightUnit
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.KeypadMode
import app.ironlog.ui.components.KeypadRequest
import app.ironlog.ui.components.KeypadSheet
import app.ironlog.ui.components.LineChart
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.format.MetricText
import app.ironlog.ui.workout.Snack
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class BodyUiState(
    val settings: AppSettings = AppSettings(),
    val type: BodyMetricType = BodyMetricType.WEIGHT,
    /** Entries of [type], newest first. */
    val entries: List<BodyMetricEntity> = emptyList(),
    /** Daily values and the 7-day moving average, oldest first (display unit). */
    val daily: List<DatedValue> = emptyList(),
    val average: List<DatedValue> = emptyList(),
    val range: ChartRange = ChartRange.M3,
    /** Body fat only: whose readings [entries] and the chart show. Never mixed: the two ways don't agree. */
    val fat: BodyFatMethod = BodyFatMethod.SCALE,
    /** Newest body fat entry of each way of measuring. */
    val fatLatest: Map<BodyFatMethod, BodyMetricEntity> = emptyMap(),
    val loading: Boolean = true,
)

/** Body metrics (SPEC F10.1, F9.6, S15): list, add, chart per metric with a 7-day moving average. */
@HiltViewModel
class BodyViewModel @Inject constructor(
    private val body: BodyRepository,
    private val settings: SettingsRepository,
) : ViewModel() {
    private val type = MutableStateFlow(BodyMetricType.WEIGHT)
    private val range = MutableStateFlow(ChartRange.M3)
    private val fat = MutableStateFlow<BodyFatMethod?>(null)
    private val snacks = Channel<Snack>(Channel.BUFFERED)
    val events = snacks.receiveAsFlow()

    val state: StateFlow<BodyUiState> = combine(body.all, settings.settings, type, range, fat) { all, s, t, r, picked ->
        val ofType = all.filter { it.type == t }
        val isFat = t == BodyMetricType.BODY_FAT_PCT
        val latest = if (isFat) ofType.groupBy { it.fatMethod() }.mapValues { it.value.first() } else emptyMap()
        val source = picked ?: ofType.firstOrNull()?.fatMethod() ?: BodyFatMethod.SCALE
        val entries = if (isFat) ofType.filter { it.fatMethod() == source } else ofType
        val points = entries.mapNotNull { e ->
            runCatching { LocalDate.parse(e.date) }.getOrNull()?.let { DatedValue(it, MetricText.toDisplay(t, e.value, s)) }
        }
        val daily = points.groupBy { it.date }.map { (d, v) -> DatedValue(d, v.map { it.value }.average()) }.sortedBy { it.date }
        // Average over everything first so the first days of the range still get a full 7-day window.
        val from = r.cutoff(body.today())
        fun List<DatedValue>.inRange() = if (from == null) this else filter { !it.date.isBefore(from) }
        BodyUiState(s, t, entries, daily.inRange(), ProgressCalc.movingAverage(daily).inRange(), r, source, latest, loading = false)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BodyUiState())

    fun setRange(r: ChartRange) {
        range.value = r
    }

    private fun BodyMetricEntity.fatMethod() = method ?: BodyFatMethod.CALIPERS

    fun selectFat(f: BodyFatMethod) {
        fat.value = f
    }

    fun select(t: BodyMetricType) {
        type.value = t
    }

    /** [canonical]: kg, m or %, as stored. */
    fun add(t: BodyMetricType, canonical: Double) {
        // Calipers have their own page: a body fat typed here comes from the scale.
        val method = if (t == BodyMetricType.BODY_FAT_PCT) BodyFatMethod.SCALE else null
        viewModelScope.launch { body.add(t, canonical, method = method) }
    }

    fun setBodyUnit(u: WeightUnit) {
        viewModelScope.launch { settings.setUnitBodyWeight(u) }
    }

    fun delete(e: BodyMetricEntity) {
        viewModelScope.launch {
            body.delete(e)
            snacks.send(Snack("Entry deleted", "Undo") { viewModelScope.launch { body.restore(e) } })
        }
    }
}

private val DayFmt = DateTimeFormatter.ofPattern("EEE d MMM yyyy")
private val ShortFmt = DateTimeFormatter.ofPattern("d MMM")
private val LongFmt = DateTimeFormatter.ofPattern("MMM yy")
private val MonthYearFmt = DateTimeFormatter.ofPattern("MMM yyyy")

@Composable
fun BodyScreen(onBack: () -> Unit, onCalipers: () -> Unit, vm: BodyViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var adding by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        vm.events.collect { s -> if (snackbar.showSnackbar(s.message, s.action) == SnackbarResult.ActionPerformed) s.onAction?.invoke() }
    }
    val s = state.settings
    val isFat = state.type == BodyMetricType.BODY_FAT_PCT
    val withCalipers = isFat && state.fat == BodyFatMethod.CALIPERS
    Scaffold(
        topBar = { BackTopBar("Body", onBack) },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { if (withCalipers) onCalipers() else adding = true },
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = {
                    Text(
                        when {
                            withCalipers -> "Measure with calipers"
                            isFat -> "Log scale reading"
                            else -> "Log ${state.type.label.lowercase()}"
                        },
                    )
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 96.dp)) {
            item {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BodyMetricType.entries.forEach { t ->
                        FilterChip(selected = t == state.type, onClick = { vm.select(t) }, label = { Text(t.label) })
                    }
                }
            }
            if (isFat) item { FatSources(state, vm::selectFat) }
            item {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChartRange.entries.forEach { r ->
                        FilterChip(selected = r == state.range, onClick = { vm.setRange(r) }, label = { Text(r.label) })
                    }
                }
            }
            item {
                if (state.daily.size >= 2) {
                    val dates = state.daily.map { it.date }
                    val fmt = if (dates.first().plusYears(1).isBefore(dates.last())) LongFmt else ShortFmt
                    LineChart(
                        values = state.daily.map { it.value },
                        dashed = state.average.map { it.value },
                        xLabel = { i -> dates.getOrNull(i)?.format(fmt).orEmpty() },
                        yLabel = { v -> "${Units.formatDecimals(v, 1)} ${MetricText.unitLabel(state.type, s)}" },
                        modifier = Modifier.fillMaxWidth().height(220.dp).padding(8.dp),
                    )
                    Text(
                        "Solid: daily value · dashed: 7-day average",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                } else if (!state.loading) {
                    Text(
                        "Log ${state.type.label.lowercase()} on two different days in this range to see a chart.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            item { SectionHeader("Entries") }
            items(state.entries, key = { it.id }) { e ->
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(MetricText.format(e.type, e.value, s), style = MaterialTheme.typography.titleMedium)
                        Text(
                            runCatching { LocalDate.parse(e.date).format(DayFmt) }.getOrDefault(e.date),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Skinfolds.decode(e.details)?.let { f ->
                            Text(
                                "${f.method.label}, ${Units.formatDecimals(f.sumMm, 1)} mm: " +
                                    f.method.sites(f.equation).joinToString(" · ") { "${it.label} ${Units.formatNumber(f.mm[it] ?: 0.0)}" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    IconButton(onClick = { vm.delete(e) }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete entry")
                    }
                }
            }
        }
    }
    if (adding) {
        LogMetricSheet(
            type = state.type,
            settings = s,
            last = state.entries.firstOrNull()?.value,
            onSave = {
                adding = false
                vm.add(state.type, it)
            },
            onBodyUnit = vm::setBodyUnit,
            onDismiss = { adding = false },
            title = if (isFat) "Body fat on the scale" else state.type.label,
        )
    }
}

/** Scale or calipers, with the newest reading of each side by side. */
@Composable
private fun FatSources(state: BodyUiState, onPick: (BodyFatMethod) -> Unit) {
    Column {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BodyFatMethod.entries.forEach { f ->
                FilterChip(
                    selected = f == state.fat,
                    onClick = { onPick(f) },
                    modifier = Modifier.heightIn(min = 56.dp),
                    label = {
                        Column(Modifier.padding(vertical = 6.dp)) {
                            Text(f.label)
                            Text(
                                state.fatLatest[f]?.let {
                                    "${MetricText.format(it.type, it.value, state.settings)} · ${shortDate(it.date)}"
                                }
                                    ?: "Nothing yet",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    },
                )
            }
        }
        Text(
            "A scale and calipers rarely agree. Follow the trend of each one.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

/** "12 Dec", or "Oct 2021" when it's over a year ago. */
private fun shortDate(iso: String): String {
    val day = runCatching { LocalDate.parse(iso) }.getOrNull() ?: return iso
    return day.format(if (day.plusYears(1).isBefore(LocalDate.now())) MonthYearFmt else ShortFmt)
}

/**
 * Quick entry of one body metric with the app keypad (no system keyboard), prefilled with the last value.
 * Weight metrics get a kg / lb toggle: it converts the value on screen and remembers the choice as the
 * body-weight unit ([onBodyUnit]), independent of the lifting unit. [onSave] gets the canonical value
 * (kg, m or %). Swiping the sheet away cancels.
 */
@Composable
fun LogMetricSheet(
    type: BodyMetricType,
    settings: AppSettings,
    last: Double?,
    onSave: (Double) -> Unit,
    onBodyUnit: (WeightUnit) -> Unit,
    onDismiss: () -> Unit,
    title: String = type.label,
) {
    var unit by remember { mutableStateOf(settings.unitBodyWeight) }
    val s = settings.copy(unitBodyWeight = unit)
    var text by remember(type) {
        mutableStateOf(last?.let { Units.formatDecimals(MetricText.toDisplay(type, it, s), 1) }.orEmpty())
    }
    val request = remember(type, unit) {
        KeypadRequest(
            title = "$title · today",
            mode = KeypadMode.WEIGHT,
            initial = text,
            increment = if (type.kind == MetricKind.LENGTH) LENGTH_STEP else FINE_STEP,
            unitLabel = MetricText.unitLabel(type, s),
        )
    }
    KeypadSheet(
        request = request,
        onChange = { text = it },
        onDone = { text.toDoubleOrNull()?.takeIf { it > 0 }?.let { onSave(MetricText.fromDisplay(type, it, s)) } ?: onDismiss() },
        onDismiss = onDismiss,
        doneLabel = "Save",
        header = {
            if (type.kind == MetricKind.WEIGHT) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    WeightUnit.entries.forEachIndexed { i, u ->
                        SegmentedButton(
                            selected = u == unit,
                            onClick = {
                                if (u != unit) {
                                    // Convert what's on screen, rounded to 0.1 like every other weight display.
                                    text = text.toDoubleOrNull()?.let { v -> Units.formatDecimals(Units.fromKg(Units.toKg(v, unit), u), 1) }
                                        .orEmpty()
                                    unit = u
                                    onBodyUnit(u)
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(i, WeightUnit.entries.size),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(u.label) }
                    }
                }
            }
        },
    )
}

private const val FINE_STEP = 0.1
private const val LENGTH_STEP = 0.5

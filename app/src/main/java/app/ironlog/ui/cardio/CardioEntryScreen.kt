package app.ironlog.ui.cardio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.SetLogEntity
import app.ironlog.data.repo.CardioEntry
import app.ironlog.data.repo.ExerciseRepository
import app.ironlog.data.repo.ProgramRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.TimeSource
import app.ironlog.data.repo.WorkoutRepository
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.AppSettings
import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.domain.model.TrackingType
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.ChoiceField
import app.ironlog.ui.components.KeypadLogic
import app.ironlog.ui.components.KeypadMode
import app.ironlog.ui.components.KeypadRequest
import app.ironlog.ui.components.KeypadSheet
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.nav.CardioEntryRoute
import app.ironlog.ui.rememberNow
import app.ironlog.ui.theme.BigNumberStyle
import app.ironlog.ui.theme.NumberStyle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CardioForm(
    val exerciseId: Long? = null,
    val date: LocalDate? = null,
    val set: SetLogEntity = SetLogEntity(uuid = "", sessionExerciseId = 0, setIndex = 0),
    val notes: String = "",
    /** Stopwatch (F6.4): wall-clock start while running. */
    val stopwatchStartedAt: Long? = null,
    val saving: Boolean = false,
)

data class CardioUi(
    val settings: AppSettings = AppSettings(),
    val exercises: List<ExerciseInfo> = emptyList(),
    val form: CardioForm = CardioForm(),
    val dayLabel: String? = null,
    val plan: String? = null,
) {
    val exercise: ExerciseInfo? get() = exercises.firstOrNull { it.id == form.exerciseId } ?: exercises.firstOrNull()
}

/** S19 manual cardio entry (F6): exercise, duration, distance, live pace, extras, stopwatch, notes. */
@HiltViewModel
class CardioEntryViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    exerciseRepo: ExerciseRepository,
    settings: SettingsRepository,
    private val programs: ProgramRepository,
    private val workouts: WorkoutRepository,
    private val time: TimeSource,
) : ViewModel() {
    private val programDayId = savedStateHandle.toRoute<CardioEntryRoute>().programDayId.takeIf { it > 0 }
    private val form = MutableStateFlow(CardioForm())
    private val day = MutableStateFlow<Pair<String, String?>?>(null)

    val state: StateFlow<CardioUi> = combine(exerciseRepo.exercises, exerciseRepo.usage(), settings.settings, form, day) {
            all,
            usage,
            s,
            f,
            d
        ->
        val cardio = all.filter { it.trackingType == TrackingType.DISTANCE_DURATION && !it.isDeleted && !it.isHidden }
            .sortedWith(
                compareByDescending<ExerciseInfo> {
                    usage[it.id]?.lastUsedAt ?: 0L
                }.thenBy { it.name != DEFAULT_NAME }.thenBy { it.name }
            )
        CardioUi(s, cardio, f, d?.first, d?.second)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CardioUi())

    init {
        viewModelScope.launch {
            programDayId?.let { programs.day(it) }?.let { d ->
                day.value = d.label to d.cardioPlan
                // Prefill from the program day's plan (F3.4a): it goes in the notes.
                if (!d.cardioPlan.isNullOrBlank()) form.update { it.copy(notes = d.cardioPlan) }
            }
        }
    }

    fun pick(id: Long) = form.update { it.copy(exerciseId = id) }

    fun setDate(d: LocalDate?) = form.update { it.copy(date = d) }

    fun setDurationDigits(text: String) = form.update {
        it.copy(
            set = it.set.copy(
                durationSec = KeypadLogic.digitsToSeconds(text)?.takeIf { s ->
                    s >
                        0
                }
            )
        )
    }

    fun setDistanceText(text: String) {
        val unit = state.value.settings.unitDistance
        form.update {
            it.copy(set = it.set.copy(distanceM = text.toDoubleOrNull()?.takeIf { d -> d > 0 }?.let { d -> Units.toMeters(d, unit) }))
        }
    }

    fun setExtra(e: CardioExtra, v: Double?) = form.update { it.copy(set = it.set.withExtra(e, v)) }

    fun setNotes(n: String) = form.update { it.copy(notes = n) }

    /** F6.4: Start/Stop fills the duration. */
    fun toggleStopwatch() {
        val now = time.now()
        form.update { f ->
            val started = f.stopwatchStartedAt
            if (started == null) {
                f.copy(stopwatchStartedAt = now - (f.set.durationSec ?: 0) * 1000L)
            } else {
                f.copy(stopwatchStartedAt = null, set = f.set.copy(durationSec = ((now - started) / 1000).toInt().takeIf { it > 0 }))
            }
        }
    }

    fun save(onSaved: () -> Unit) {
        val ui = state.value
        val f = ui.form
        val ex = ui.exercise ?: return
        if (f.saving) return
        val now = time.now()
        val duration = f.stopwatchStartedAt?.let { ((now - it) / 1000).toInt() } ?: f.set.durationSec
        if (duration == null && f.set.distanceM == null) return
        form.update { it.copy(saving = true) }
        // Today: it ended now. Another day: noon local time, so it lands on the right calendar day.
        val start = f.date?.takeIf { it != LocalDate.now(time.zone()) }
            ?.atTime(NOON, 0)?.atZone(time.zone())?.toInstant()?.toEpochMilli()
            ?: (now - (duration ?: 0) * 1000L)
        viewModelScope.launch {
            workouts.logCardio(CardioEntry(ex.id, start, f.set.copy(durationSec = duration), f.notes, programDayId))
            onSaved()
        }
    }

    companion object {
        private const val DEFAULT_NAME = "Treadmill"
        private const val NOON = 12
    }
}

private enum class Field { DURATION, DISTANCE }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CardioEntryScreen(onBack: () -> Unit, onSaved: () -> Unit, vm: CardioEntryViewModel = hiltViewModel()) {
    val ui by vm.state.collectAsStateWithLifecycle()
    val f = ui.form
    val unit = ui.settings.unitDistance
    var editing by remember { mutableStateOf<Field?>(null) }
    var extra by remember { mutableStateOf<CardioExtra?>(null) }
    var pickDate by remember { mutableStateOf(false) }
    val now = rememberNow()
    val liveDuration = f.stopwatchStartedAt?.let { ((now - it) / 1000).toInt() } ?: f.set.durationSec
    val ex = ui.exercise

    Scaffold(topBar = { BackTopBar(ui.dayLabel ?: "Log cardio", onBack) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            ui.plan?.let { Text("Plan: $it", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp)) }
            if (ex != null) {
                ChoiceField("Exercise", ex, ui.exercises, { it.name }, { vm.pick(it.id) })
            }
            val dateLabel =
                f.date?.takeIf {
                    it != LocalDate.now()
                }?.let { Fmt.shortDate(it.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()) }
                    ?: "Today"
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { pickDate = true }.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Date", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Text(dateLabel, style = MaterialTheme.typography.titleMedium)
            }
            HorizontalDivider()
            ValueRow("Time", liveDuration?.let { Units.formatDuration(it.toLong()) } ?: "0:00") {
                if (f.stopwatchStartedAt ==
                    null
                ) {
                    editing = Field.DURATION
                }
            }
            ValueRow("Distance", f.set.distanceM?.let { Units.formatDistance(it, unit, withUnit = true) } ?: "– ${unit.label}") {
                editing =
                    Field.DISTANCE
            }
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    val pace = cardioPaceText(ex?.name.orEmpty(), liveDuration, f.set.distanceM, unit)
                    Text(pace.ifEmpty { "–" }, style = BigNumberStyle)
                    Text(
                        if (ex != null && app.ironlog.domain.calc.CardioCalc.usesSpeed(ex.name)) "Speed" else "Pace",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FilledTonalButton(onClick = vm::toggleStopwatch, modifier = Modifier.heightIn(min = 56.dp)) {
                    Icon(if (f.stopwatchStartedAt == null) Icons.Default.PlayArrow else Icons.Default.Stop, contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text(if (f.stopwatchStartedAt == null) "Stopwatch" else "Stop")
                }
            }
            SectionHeader("Optional")
            CardioExtraRows(value = { f.set.extra(it) }, onEdit = { extra = it })
            OutlinedTextField(
                f.notes,
                vm::setNotes,
                label = { Text("Notes") },
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                minLines = 2,
            )
            BigButton(
                "Save",
                onClick = { vm.save(onSaved) },
                icon = Icons.Default.Check,
                enabled = !f.saving && ex != null && (liveDuration != null || f.set.distanceM != null),
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            )
        }
    }
    when (editing) {
        Field.DURATION -> {
            val request = remember {
                KeypadRequest(
                    title = "Time (h:mm:ss)",
                    mode = KeypadMode.DURATION,
                    initial = KeypadLogic.secondsToDigits(f.set.durationSec ?: 0),
                    increment = 60.0,
                )
            }
            KeypadSheet(request, onChange = vm::setDurationDigits, onDone = { editing = null })
        }
        Field.DISTANCE -> {
            val request = remember {
                KeypadRequest(
                    title = "Distance",
                    mode = KeypadMode.DISTANCE,
                    initial = Units.formatDistance(f.set.distanceM, unit),
                    increment = 0.1,
                    unitLabel = unit.label,
                )
            }
            KeypadSheet(request, onChange = vm::setDistanceText, onDone = { editing = null })
        }
        null -> Unit
    }
    extra?.let { e ->
        CardioExtraKeypad(e, f.set.extra(e), onDone = {
            vm.setExtra(e, it)
            extra = null
        }, onDismiss = { extra = null })
    }
    if (pickDate) {
        val picker = rememberDatePickerState(
            initialSelectedDateMillis = (f.date ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(onClick = {
                    vm.setDate(picker.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() })
                    pickDate = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickDate = false }) { Text("Cancel") } },
        ) { DatePicker(picker) }
    }
}

@Composable
private fun ValueRow(label: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(value, style = NumberStyle)
    }
    HorizontalDivider()
}

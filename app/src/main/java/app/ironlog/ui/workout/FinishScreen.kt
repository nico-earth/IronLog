package app.ironlog.ui.workout

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.repo.Burn
import app.ironlog.data.repo.EnergyRepository
import app.ironlog.data.repo.SessionSummary
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.WorkoutRepository
import app.ironlog.domain.calc.SeasonalCompliment
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.WeightUnit
import app.ironlog.service.RestTimerController
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.BurnButton
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.format.PrText
import app.ironlog.ui.home.Stat
import app.ironlog.ui.nav.FinishRoute
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class FinishUiState(
    val summary: SessionSummary? = null,
    val unit: WeightUnit = WeightUnit.LB,
    val notes: String = "",
    val effort: Int? = null,
    val updateRoutine: Boolean = false,
    val saving: Boolean = false,
)

/** Finish summary (SPEC F4.8, S8). Nothing is marked FINISHED until "Save workout". */
@HiltViewModel
class FinishViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val workouts: WorkoutRepository,
    private val settings: SettingsRepository,
    private val restTimer: RestTimerController,
    private val energy: EnergyRepository,
) : ViewModel() {
    private val sessionId = savedStateHandle.toRoute<FinishRoute>().sessionId
    private val _state = MutableStateFlow(FinishUiState())
    val state: StateFlow<FinishUiState> = _state.asStateFlow()

    val burn: StateFlow<Burn?> = energy.session(sessionId, _state.map { it.effort })
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setOwnCalories(kcal: Int?) {
        burn.value?.let { b -> viewModelScope.launch { energy.setOwn(b.ref, kcal) } }
    }

    init {
        viewModelScope.launch {
            val unit = settings.current().unitWeight
            val notes = workouts.getFull(sessionId)?.session?.notes.orEmpty()
            _state.update { it.copy(summary = workouts.summary(sessionId), unit = unit, notes = notes) }
        }
    }

    fun setNotes(v: String) = _state.update { it.copy(notes = v) }

    fun setEffort(v: Int) = _state.update { it.copy(effort = if (it.effort == v) null else v) }

    fun setUpdateRoutine(v: Boolean) = _state.update { it.copy(updateRoutine = v) }

    fun save(onDone: () -> Unit) {
        val s = _state.value
        if (s.saving) return
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            workouts.finish(sessionId, s.notes, s.effort, s.updateRoutine)
            restTimer.skip()
            onDone()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FinishScreen(onBack: () -> Unit, onDone: () -> Unit, vm: FinishViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val burn by vm.burn.collectAsStateWithLifecycle()
    val s = state.summary
    Scaffold(topBar = { BackTopBar("Finish workout", onBack) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (s == null) {
                Text("Loading…")
                return@Column
            }
            Text(s.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Stat("Duration", Fmt.duration(s.durationSec))
                Stat("Volume", Fmt.volume(s.volumeKg, state.unit))
                Stat("Sets", s.completedSets.toString())
            }
            BurnButton(burn, vm::setOwnCalories, Modifier.align(Alignment.CenterHorizontally))
            if (s.completedSets > 0) {
                val compliment = remember(s) { SeasonalCompliment.build(s.volumeKg, s.startedAt, s.zoneId, s.sessionId) }
                ComplimentCard(compliment)
            }
            if (s.prs.isNotEmpty()) {
                SectionHeader("PRs 🎉")
                s.prs.groupBy { it.exerciseId }.forEach { (exId, hits) ->
                    Column {
                        Text(s.exerciseNames[exId].orEmpty(), style = MaterialTheme.typography.titleMedium)
                        hits.forEach { pr ->
                            Text(
                                PrText.line(pr, s.weightUnits[exId] ?: state.unit),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            if (s.muscles.isNotEmpty()) {
                SectionHeader("Muscles trained")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    s.muscles.sortedBy { it.ordinal }.forEach { AssistChip(onClick = {}, label = { Text(it.label) }) }
                }
            }
            SectionHeader("Effort (optional)")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (v in 1..10) FilterChip(selected = state.effort == v, onClick = { vm.setEffort(v) }, label = { Text("$v") })
            }
            OutlinedTextField(
                value = state.notes,
                onValueChange = vm::setNotes,
                label = { Text("Session notes") },
                minLines = 2,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
            if (s.hasRoutine) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp)) {
                    Checkbox(checked = state.updateRoutine, onCheckedChange = vm::setUpdateRoutine)
                    Column {
                        Text("Update routine with today's changes")
                        Text(
                            "Weights, reps, order, and exercises you added or deleted",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            BigButton("Save workout", onClick = { vm.save(onDone) }, enabled = !state.saving, modifier = Modifier.fillMaxWidth())
        }
    }
}

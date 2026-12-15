package app.ironlog.ui.library

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.repo.ExercisePhotoRepository
import app.ironlog.data.repo.ExerciseRepository
import app.ironlog.data.repo.SaveExerciseResult
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.Equipment
import app.ironlog.domain.model.ExerciseCategory
import app.ironlog.domain.model.ExerciseDraft
import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.domain.model.Mechanic
import app.ironlog.domain.model.MovementPattern
import app.ironlog.domain.model.Muscle
import app.ironlog.domain.model.TrackingType
import app.ironlog.domain.model.WeightUnit
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.ChoiceField
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.nav.ExerciseEditorRoute
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ExerciseEditorState(
    val draft: ExerciseDraft = ExerciseDraft(),
    /** The global weight unit; [unit] is what this exercise uses. */
    val globalUnit: WeightUnit = WeightUnit.LB,
    val restText: String = "",
    val incrementText: String = "",
    val error: String? = null,
    val loaded: Boolean = false,
    /** New exercise: photo picked before the first save, imported right after it. */
    val pendingPhoto: Uri? = null,
) {
    val unit: WeightUnit get() = draft.weightUnit ?: globalUnit
}

private val TrackingLabels = mapOf(
    TrackingType.WEIGHT_REPS to "Weight × reps",
    TrackingType.BODYWEIGHT_REPS to "Bodyweight reps",
    TrackingType.WEIGHTED_BODYWEIGHT to "Bodyweight + added weight",
    TrackingType.ASSISTED_BODYWEIGHT to "Assisted bodyweight",
    TrackingType.DURATION to "Time",
    TrackingType.DISTANCE_DURATION to "Distance + time",
    TrackingType.REPS_ONLY to "Reps only",
)

/** Custom exercise form (SPEC F1.3, S13). */
@HiltViewModel
class ExerciseEditorViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val exercises: ExerciseRepository,
    private val settings: SettingsRepository,
    private val photos: ExercisePhotoRepository,
) : ViewModel() {
    private val route = savedStateHandle.toRoute<ExerciseEditorRoute>()
    private val _state = MutableStateFlow(ExerciseEditorState())
    val state: StateFlow<ExerciseEditorState> = _state.asStateFlow()

    /** The saved exercise (editing): its photo changes apply at once, like on the detail page. */
    val info: StateFlow<ExerciseInfo?> = exercises.exercises
        .map { list -> list.firstOrNull { it.id == route.exerciseId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun cameraUri(): Uri = photos.cameraUri()

    fun pickPhoto(uri: Uri) {
        if (route.exerciseId == 0L) {
            _state.update { it.copy(pendingPhoto = uri) }
        } else {
            viewModelScope.launch { photos.setPhoto(route.exerciseId, uri) }
        }
    }

    fun removePhoto() {
        if (route.exerciseId == 0L) {
            _state.update { it.copy(pendingPhoto = null) }
        } else {
            viewModelScope.launch { photos.detachPhoto(route.exerciseId) }
        }
    }

    init {
        viewModelScope.launch {
            val unit = settings.current().unitWeight
            val draft = if (route.exerciseId !=
                0L
            ) {
                exercises.draftFor(route.exerciseId) ?: ExerciseDraft()
            } else {
                ExerciseDraft(name = route.name)
            }
            _state.value = ExerciseEditorState(
                draft = draft,
                globalUnit = unit,
                restText = draft.defaultRestSec?.toString().orEmpty(),
                incrementText = draft.weightIncrementKg?.let { Units.formatNumber(Units.fromKg(it, draft.weightUnit ?: unit)) }.orEmpty(),
                loaded = true,
            )
        }
    }

    fun edit(transform: (ExerciseDraft) -> ExerciseDraft) = _state.update { it.copy(draft = transform(it.draft), error = null) }

    fun setRest(t: String) = _state.update { it.copy(restText = t.filter(Char::isDigit).take(4)) }

    /** Per-exercise unit (null = global); the increment field is re-expressed in the new unit. */
    fun setWeightUnit(u: WeightUnit?) = _state.update { s ->
        val kg = s.incrementText.toDoubleOrNull()?.let { Units.toKg(it, s.unit) }
        val next = s.copy(draft = s.draft.copy(weightUnit = u))
        next.copy(incrementText = kg?.let { Units.formatNumber(Units.fromKg(it, next.unit)) } ?: s.incrementText)
    }

    fun setIncrement(t: String) = _state.update { it.copy(incrementText = t.filter { c -> c.isDigit() || c == '.' }.take(6)) }

    fun toggleMuscle(m: Muscle, primary: Boolean) = edit { d ->
        if (primary) {
            d.copy(primaryMuscles = d.primaryMuscles.toggle(m), secondaryMuscles = d.secondaryMuscles - m)
        } else {
            d.copy(secondaryMuscles = d.secondaryMuscles.toggle(m), primaryMuscles = d.primaryMuscles - m)
        }
    }

    fun save(onSaved: (Long) -> Unit) {
        val s = _state.value
        val draft = s.draft.copy(
            defaultRestSec = s.restText.toIntOrNull(),
            weightIncrementKg = s.incrementText.toDoubleOrNull()?.takeIf { it > 0 }?.let { Units.toKg(it, s.unit) },
        )
        viewModelScope.launch {
            when (val r = exercises.save(draft)) {
                is SaveExerciseResult.Saved -> {
                    s.pendingPhoto?.let { photos.setPhoto(r.id, it) }
                    onSaved(r.id)
                }
                SaveExerciseResult.NameEmpty -> _state.update { it.copy(error = "Give it a name") }
                SaveExerciseResult.NameTaken -> _state.update { it.copy(error = "An exercise with this name already exists") }
            }
        }
    }

    private fun <T> Set<T>.toggle(v: T) = if (v in this) this - v else this + v
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExerciseEditorScreen(onBack: () -> Unit, onSaved: (Long) -> Unit, vm: ExerciseEditorViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val info by vm.info.collectAsStateWithLifecycle()
    val d = state.draft
    Scaffold(
        topBar = {
            BackTopBar(if (d.id == 0L) "New exercise" else "Edit exercise", onBack) {
                TextButton(onClick = { vm.save(onSaved) }, enabled = state.loaded) { Text("Save") }
            }
        },
    ) { padding ->
        if (!state.loaded) return@Scaffold
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            OutlinedTextField(
                value = d.name,
                onValueChange = { v -> vm.edit { it.copy(name = v) } },
                label = { Text("Name") },
                isError = state.error != null,
                supportingText = state.error?.let { { Text(it) } },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            OutlinedTextField(
                value = d.aliases,
                onValueChange = { v -> vm.edit { it.copy(aliases = v) } },
                label = { Text("Other names (separate with ;)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            ChoiceField("Tracking", d.trackingType, TrackingType.entries, {
                TrackingLabels.getValue(it)
            }, { v -> vm.edit { it.copy(trackingType = v) } })
            ChoiceField("Equipment", d.equipment, Equipment.entries, { it.label }, { v -> vm.edit { it.copy(equipment = v) } })
            ChoiceField("Category", d.category, ExerciseCategory.entries, { it.label }, { v -> vm.edit { it.copy(category = v) } })
            ChoiceField("Movement pattern", d.movementPattern, listOf(null) + MovementPattern.entries, {
                it?.label ?: "None"
            }, { v -> vm.edit { it.copy(movementPattern = v) } })
            ChoiceField("Mechanic", d.mechanic, listOf(null) + Mechanic.entries, {
                it?.label ?: "None"
            }, { v -> vm.edit { it.copy(mechanic = v) } })
            SectionHeader("Photo")
            PhotoControls(
                info,
                cameraUri = vm::cameraUri,
                onPicked = vm::pickPhoto,
                onRemove = vm::removePhoto,
                modifier = Modifier.padding(horizontal = 12.dp),
                note = when {
                    d.id != 0L -> null
                    state.pendingPhoto != null -> "Photo chosen: it's added when you save."
                    else -> "Optional: a photo of the machine or movement."
                },
            )
            SectionHeader("Primary muscles")
            MuscleChips(d.primaryMuscles) { vm.toggleMuscle(it, primary = true) }
            SectionHeader("Secondary muscles")
            MuscleChips(d.secondaryMuscles) { vm.toggleMuscle(it, primary = false) }
            OutlinedTextField(
                value = state.restText,
                onValueChange = vm::setRest,
                label = { Text("Default rest (seconds, blank = global default)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            ChoiceField(
                "Weight unit",
                d.weightUnit,
                listOf(null) + WeightUnit.entries,
                { it?.label ?: "Same as settings (${state.globalUnit.label})" },
                vm::setWeightUnit,
            )
            OutlinedTextField(
                value = state.incrementText,
                onValueChange = vm::setIncrement,
                label = { Text("Weight step (${state.unit.label}): keypad ± and progression. Blank = default") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            if (d.trackingType.usesReps || d.trackingType == TrackingType.DURATION) {
                ListItem(
                    headlineContent = { Text("Log left and right separately") },
                    supportingContent = {
                        Text(
                            if (d.trackingType == TrackingType.DURATION) {
                                "For side planks and the like: a time for each side."
                            } else {
                                "For single-arm or single-leg lifts: reps per side; the lower one counts for PRs."
                            },
                        )
                    },
                    trailingContent = {
                        Switch(checked = d.isUnilateral, onCheckedChange = { v -> vm.edit { it.copy(isUnilateral = v) } })
                    },
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            OutlinedTextField(
                value = d.notes,
                onValueChange = { v -> vm.edit { it.copy(notes = v) } },
                label = { Text("Notes (setup, seat height…)") },
                minLines = 2,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            Text(
                "Tip: muscles and movement pattern drive swap suggestions.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MuscleChips(selected: Set<Muscle>, onToggle: (Muscle) -> Unit) {
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Muscle.entries.forEach { m -> FilterChip(selected = m in selected, onClick = { onToggle(m) }, label = { Text(m.label) }) }
    }
}

package app.ironlog.ui.picker

import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.repo.ExerciseRepository
import app.ironlog.data.repo.LastPerformance
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.ExerciseSearch
import app.ironlog.domain.calc.PickerFilters
import app.ironlog.domain.calc.PickerRanking
import app.ironlog.domain.calc.PickerTab
import app.ironlog.domain.calc.SetFormat
import app.ironlog.domain.model.Equipment
import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.domain.model.MuscleGroup
import app.ironlog.domain.model.WeightUnit
import app.ironlog.ui.format.Fmt
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

data class PickerRow(val exercise: ExerciseInfo, val subtitle: String)

data class PickerInput(
    val tab: PickerTab = PickerTab.RECENT,
    val query: String = "",
    val filters: PickerFilters = PickerFilters(),
    val selected: List<Long> = emptyList(),
)

data class PickerUiState(
    val input: PickerInput = PickerInput(),
    val rows: List<PickerRow> = emptyList(),
    val loading: Boolean = true,
    /** "Create '‹query›'" row (F2.7) when no exercise has exactly that name. */
    val createName: String? = null,
)

/** Exercise picker (SPEC F2, S6). Always opens on Recent: [reset] is called every time the sheet opens. */
@HiltViewModel
class PickerViewModel @Inject constructor(
    exerciseRepository: ExerciseRepository,
    settingsRepository: SettingsRepository,
) : ViewModel() {
    private val input = MutableStateFlow(PickerInput())

    /**
     * The search text as typed, in Compose snapshot state so the field sees each keystroke at once. The field must
     * read this, not state.input: state lags one search behind, and feeding a stale value back drops or reorders
     * fast keystrokes.
     */
    private val typedQuery = mutableStateOf("")
    val query: String get() = typedQuery.value

    val state: StateFlow<PickerUiState> = combine(
        exerciseRepository.exercises,
        exerciseRepository.usage(),
        exerciseRepository.lastPerformances(),
        settingsRepository.settings,
        input,
    ) { all, usage, last, settings, inp ->
        val list = if (inp.query.isBlank()) {
            PickerRanking.tab(inp.tab, all, usage, inp.filters)
        } else {
            PickerRanking.search(inp.query, all, usage, inp.filters)
        }
        val q = ExerciseSearch.normalize(inp.query.trim())
        val exact = q.isNotEmpty() && all.any { !it.isDeleted && ExerciseSearch.normalize(it.name) == q }
        PickerUiState(
            input = inp,
            rows = list.map { PickerRow(it, subtitle(it, last[it.id], settings.unitWeight)) },
            loading = false,
            createName = inp.query.trim().takeIf { it.isNotEmpty() && !exact },
        )
    }.flowOn(Dispatchers.Default) // ranking ~1,000 exercises stays off the main thread
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PickerUiState())

    fun reset() {
        typedQuery.value = ""
        input.value = PickerInput()
    }

    fun setTab(tab: PickerTab) = input.update { it.copy(tab = tab) }

    fun setQuery(q: String) {
        typedQuery.value = q
        input.update { it.copy(query = q) }
    }

    fun toggleMuscle(g: MuscleGroup) = input.update {
        val s = it.filters.muscleGroups
        it.copy(filters = it.filters.copy(muscleGroups = if (g in s) s - g else s + g))
    }

    fun toggleEquipment(e: Equipment) = input.update {
        val s = it.filters.equipment
        it.copy(filters = it.filters.copy(equipment = if (e in s) s - e else s + e))
    }

    fun toggleSelected(id: Long) = input.update {
        it.copy(selected = if (id in it.selected) it.selected - id else it.selected + id)
    }

    companion object {
        fun subtitle(e: ExerciseInfo, last: LastPerformance?, unit: WeightUnit): String {
            if (last != null) {
                val perf = SetFormat.lastPerformance(last.sets.map { it.shownAs(e.trackingType) }, unit)
                if (perf.isNotEmpty()) return "last: $perf · ${Fmt.ago(last.startedAt)}"
            }
            val muscles = e.primaryMuscles.joinToString(", ") { it.label }
            return listOf(e.equipment.label, muscles).filter { it.isNotEmpty() }.joinToString(" · ")
        }
    }
}

package app.ironlog.ui.swap

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.repo.ExerciseRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.ScoredAlternative
import app.ironlog.domain.calc.SetFormat
import app.ironlog.domain.calc.SwapContext
import app.ironlog.domain.calc.SwapFilter
import app.ironlog.domain.calc.SwapSuggester
import app.ironlog.domain.model.AlternativeSource
import app.ironlog.domain.model.ExerciseInfo
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SwapRow(val exercise: ExerciseInfo, val muscles: String, val last: String?, val pinned: Boolean)

data class SwapUiState(
    val original: ExerciseInfo? = null,
    val filters: Set<SwapFilter> = emptySet(),
    val yours: List<SwapRow> = emptyList(),
    val suggested: List<SwapRow> = emptyList(),
)

private data class SwapInput(val originalId: Long, val inSessionIds: Set<Long>, val filters: Set<SwapFilter> = emptySet())

/** Swap sheet (SPEC F5 / S5): ranked alternatives computed by [SwapSuggester]. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SwapViewModel @Inject constructor(
    private val exercises: ExerciseRepository,
    settings: SettingsRepository,
) : ViewModel() {
    private val input = MutableStateFlow<SwapInput?>(null)

    private val alternatives = input.filterNotNull().flatMapLatest { exercises.observeAlternatives(it.originalId) }

    val state: StateFlow<SwapUiState> = combine(
        input.filterNotNull(),
        exercises.exercises,
        combine(exercises.usage(), exercises.lastPerformances(), ::Pair),
        alternatives,
        settings.settings,
    ) { inp, all, (usage, last), alts, s ->
        val original = all.firstOrNull { it.id == inp.originalId } ?: return@combine SwapUiState()
        val ctx = SwapContext(
            original = original,
            inSessionIds = inp.inSessionIds,
            pinnedIds = alts.filter { it.source == AlternativeSource.USER }.map { it.alternativeId }.toSet(),
            learnedCounts = alts.filter { it.source == AlternativeSource.LEARNED }.associate { it.alternativeId to it.useCount },
            sessionCounts = usage.mapValues { it.value.sessionCount90d },
            filters = inp.filters,
        )
        val result = SwapSuggester.suggest(all, ctx)
        fun row(a: ScoredAlternative) = SwapRow(
            exercise = a.exercise,
            muscles = a.exercise.primaryMuscles.joinToString(", ") { it.label },
            last = last[a.exercise.id]?.sets?.map { it.shownAs(a.exercise.trackingType) }
                ?.let { SetFormat.lastPerformance(it, s.unitWeight) }?.takeIf { it.isNotEmpty() },
            pinned = a.isPinned,
        )
        SwapUiState(original, inp.filters, result.yours.map(::row), result.suggested.map(::row))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SwapUiState())

    fun load(originalId: Long, inSessionIds: Set<Long>) {
        if (input.value?.originalId != originalId) input.value = SwapInput(originalId, inSessionIds)
    }

    fun toggleFilter(f: SwapFilter) = input.update { it?.copy(filters = if (f in it.filters) it.filters - f else it.filters + f) }

    fun togglePin(alternativeId: Long, pinned: Boolean) {
        val originalId = input.value?.originalId ?: return
        viewModelScope.launch {
            if (pinned) exercises.unpin(originalId, alternativeId) else exercises.pin(originalId, alternativeId)
        }
    }
}

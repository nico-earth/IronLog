package app.ironlog.ui.routine

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.repo.ExerciseRepository
import app.ironlog.data.repo.RoutineRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.Progression
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.Equipment
import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.domain.model.ProgressionRule
import app.ironlog.domain.model.RoutineDraft
import app.ironlog.domain.model.RoutineExerciseDraft
import app.ironlog.domain.model.RoutineSetDraft
import app.ironlog.domain.model.SetType
import app.ironlog.domain.model.WeightUnit
import app.ironlog.ui.components.KeypadMode
import app.ironlog.ui.components.KeypadRequest
import app.ironlog.ui.components.moved
import app.ironlog.ui.nav.RoutineEditorRoute
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** An exercise slot in the editor with a stable UI key (new slots have id 0). */
data class EditorItem(val key: Long, val ex: RoutineExerciseDraft)

enum class TargetField { REPS_MIN, REPS_MAX, WEIGHT, RPE }

data class TargetEdit(val itemKey: Long, val setIndex: Int, val field: TargetField, val request: KeypadRequest)

data class RoutineEditorState(
    val id: Long = 0,
    val name: String = "",
    val notes: String = "",
    val items: List<EditorItem> = emptyList(),
    val selected: Set<Long> = emptySet(),
    val unit: WeightUnit = WeightUnit.LB,
    /** The routine's own progression rule; null = [defaultRule] from Settings. */
    val progression: ProgressionRule? = null,
    val defaultRule: ProgressionRule = ProgressionRule.DOUBLE,
    val dirty: Boolean = false,
    val loaded: Boolean = false,
) {
    /** Selected slots are 2+ and consecutive: "Group as superset" is allowed (F3.2). */
    val canGroup: Boolean
        get() {
            val idx = items.mapIndexedNotNull { i, item -> i.takeIf { item.key in selected } }
            return idx.size >= 2 && idx.last() - idx.first() == idx.size - 1
        }

    /** The rule of the exercises that follow the routine. */
    val routineRule: ProgressionRule get() = Progression.resolve(null, progression, defaultRule)

    /** Exercises with their own rule, which a routine change doesn't reach. */
    val ownRules: Int get() = items.count { it.ex.progression != null }
}

/** Routine editor (SPEC F3.1/F3.2, S3). Works on an in-memory draft; Save writes it in one transaction. */
@HiltViewModel
class RoutineEditorViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val routines: RoutineRepository,
    exercises: ExerciseRepository,
    private val settings: SettingsRepository,
) : ViewModel() {
    private val routineId = savedStateHandle.toRoute<RoutineEditorRoute>().routineId
    private val _state = MutableStateFlow(RoutineEditorState())
    val state: StateFlow<RoutineEditorState> = _state.asStateFlow()
    private val _keypad = MutableStateFlow<TargetEdit?>(null)
    val keypad: StateFlow<TargetEdit?> = _keypad.asStateFlow()
    private var nextKey = -1L

    val infos: StateFlow<Map<Long, ExerciseInfo>> = exercises.exercises.map { l -> l.associateBy { it.id } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    init {
        viewModelScope.launch {
            val current = settings.current()
            val unit = current.unitWeight
            val draft = if (routineId != 0L) routines.draft(routineId) ?: RoutineDraft() else RoutineDraft()
            _state.value = RoutineEditorState(
                id = draft.id,
                name = draft.name,
                notes = draft.notes,
                items = draft.exercises.map { EditorItem(if (it.id != 0L) it.id else nextKey--, it) },
                unit = unit,
                progression = draft.progression,
                defaultRule = current.progressionDefault,
                loaded = true,
            )
        }
    }

    private fun edit(t: (RoutineEditorState) -> RoutineEditorState) = _state.update { t(it).copy(dirty = true) }

    private fun editItem(key: Long, t: (RoutineExerciseDraft) -> RoutineExerciseDraft) =
        edit { s -> s.copy(items = s.items.map { if (it.key == key) it.copy(ex = t(it.ex)) else it }) }

    fun setName(v: String) = edit { it.copy(name = v) }

    fun setNotes(v: String) = edit { it.copy(notes = v) }

    fun addExercises(ids: List<Long>) = edit { s ->
        val defaults = { id: Long -> RoutineExerciseDraft(exerciseId = id) }
        s.copy(items = s.items + ids.map { EditorItem(nextKey--, defaults(it)) })
    }

    fun move(from: Int, to: Int) = edit { it.copy(items = it.items.moved(from, to)) }

    fun remove(key: Long) = edit { s -> s.copy(items = cleanGroups(s.items.filterNot { it.key == key }), selected = s.selected - key) }

    fun toggleSelected(key: Long) = _state.update { s -> s.copy(selected = if (key in s.selected) s.selected - key else s.selected + key) }

    fun groupSelected() = edit { s ->
        if (!s.canGroup) return@edit s
        val group = (s.items.mapNotNull { it.ex.supersetGroup }.maxOrNull() ?: 0) + 1
        s.copy(
            items = cleanGroups(
                s.items.map {
                    if (it.key in
                        s.selected
                    ) {
                        it.copy(ex = it.ex.copy(supersetGroup = group))
                    } else {
                        it
                    }
                }
            ),
            selected = emptySet()
        )
    }

    fun ungroup(key: Long) = edit { s ->
        s.copy(items = cleanGroups(s.items.map { if (it.key == key) it.copy(ex = it.ex.copy(supersetGroup = null)) else it }))
    }

    fun setNotes(key: Long, v: String) = editItem(key) { it.copy(notes = v) }

    fun stepRest(key: Long, delta: Int) = editItem(key) { ex ->
        val current = ex.restSec ?: DEFAULT_REST_START
        val next = (current + delta).coerceIn(0, MAX_REST)
        ex.copy(restSec = next)
    }

    fun resetRest(key: Long) = editItem(key) { it.copy(restSec = null) }

    /** Null = follow the routine. */
    fun setProgression(key: Long, rule: ProgressionRule?) = editItem(key) { it.copy(progression = rule) }

    /** Null = follow Settings. Exercises that follow the routine change with it. */
    fun setRoutineProgression(rule: ProgressionRule?) = edit { it.copy(progression = rule) }

    /** Every exercise drops its own rule and follows the routine. */
    fun followRoutine() = edit { s -> s.copy(items = s.items.map { it.copy(ex = it.ex.copy(progression = null)) }) }

    fun addSet(key: Long) = editItem(key) { ex ->
        ex.copy(
            sets =
                ex.sets + (ex.sets.lastOrNull()?.copy(setType = SetType.WORKING) ?: RoutineSetDraft())
        )
    }

    fun removeSet(key: Long, index: Int) = editItem(key) { ex -> ex.copy(sets = ex.sets.filterIndexed { i, _ -> i != index }) }

    fun setType(key: Long, index: Int, type: SetType) = editItem(key) { ex ->
        ex.copy(
            sets = ex.sets.mapIndexed { i, s ->
                if (i ==
                    index
                ) {
                    s.copy(setType = type)
                } else {
                    s
                }
            }
        )
    }

    fun openKeypad(key: Long, index: Int, field: TargetField) {
        val item = _state.value.items.firstOrNull { it.key == key } ?: return
        val set = item.ex.sets.getOrNull(index) ?: return
        val unit = _state.value.unit
        val info = infos.value[item.ex.exerciseId]
        val name = info?.name.orEmpty()
        val request = when (field) {
            TargetField.REPS_MIN -> KeypadRequest(
                "$name · set ${index + 1} · min reps",
                KeypadMode.REPS,
                set.repsMin?.toString().orEmpty(),
                hasNext = true
            )
            TargetField.REPS_MAX -> KeypadRequest("$name · set ${index + 1} · max reps", KeypadMode.REPS, set.repsMax?.toString().orEmpty())
            TargetField.WEIGHT -> KeypadRequest(
                "$name · set ${index + 1} · target weight (optional)",
                KeypadMode.WEIGHT,
                Units.formatWeight(set.weightKg, unit),
                increment = Units.increment(info?.weightIncrementKg, info?.equipment ?: Equipment.OTHER, unit),
                unitLabel = unit.label,
            )
            TargetField.RPE -> KeypadRequest(
                "$name · set ${index + 1} · target RPE (optional)",
                KeypadMode.RPE,
                set.rpe?.let {
                    Units.formatNumber(it)
                }.orEmpty()
            )
        }
        _keypad.value = TargetEdit(key, index, field, request)
    }

    fun onKeypadChange(text: String) {
        val k = _keypad.value ?: return
        val unit = _state.value.unit
        editItem(k.itemKey) { ex ->
            ex.copy(
                sets = ex.sets.mapIndexed { i, s ->
                    if (i != k.setIndex) {
                        s
                    } else {
                        when (k.field) {
                            TargetField.REPS_MIN -> s.copy(
                                repsMin = text.toIntOrNull(),
                                repsMax = s.repsMax?.let { mx ->
                                    text.toIntOrNull()?.let { maxOf(it, mx) }
                                        ?: mx
                                }
                            )
                            TargetField.REPS_MAX -> s.copy(repsMax = text.toIntOrNull())
                            TargetField.WEIGHT -> s.copy(weightKg = text.toDoubleOrNull()?.let { Units.toKg(it, unit) })
                            TargetField.RPE -> s.copy(rpe = text.toDoubleOrNull())
                        }
                    }
                },
            )
        }
    }

    fun keypadNext() {
        val k = _keypad.value ?: return
        if (k.field == TargetField.REPS_MIN) openKeypad(k.itemKey, k.setIndex, TargetField.REPS_MAX) else closeKeypad()
    }

    fun closeKeypad() {
        _keypad.value = null
    }

    /** Apply this set's targets to every set of the exercise. */
    fun applyToAll(key: Long, index: Int) = editItem(key) { ex ->
        val src = ex.sets.getOrNull(index) ?: return@editItem ex
        ex.copy(sets = ex.sets.map { it.copy(repsMin = src.repsMin, repsMax = src.repsMax, weightKg = src.weightKg, rpe = src.rpe) })
    }

    fun save(onSaved: () -> Unit) {
        val s = _state.value
        viewModelScope.launch {
            routines.save(
                RoutineDraft(id = s.id, name = s.name, notes = s.notes, exercises = s.items.map { it.ex }, progression = s.progression),
            )
            onSaved()
        }
    }

    companion object {
        const val DEFAULT_REST_START = 120
        const val MAX_REST = 900

        /** A superset needs 2+ consecutive members; lone or split members lose their group. */
        fun cleanGroups(items: List<EditorItem>): List<EditorItem> {
            var i = 0
            val valid = mutableSetOf<Int>()
            val seen = mutableSetOf<Int>()
            while (i < items.size) {
                val g = items[i].ex.supersetGroup
                var j = i
                while (j < items.size && g != null && items[j].ex.supersetGroup == g) j++
                if (g != null) {
                    if (g !in seen && j - i >= 2) valid += g
                    seen += g
                    i = j
                } else {
                    i++
                }
            }
            return items.map {
                if (it.ex.supersetGroup != null &&
                    it.ex.supersetGroup !in valid
                ) {
                    it.copy(ex = it.ex.copy(supersetGroup = null))
                } else {
                    it
                }
            }
        }
    }
}

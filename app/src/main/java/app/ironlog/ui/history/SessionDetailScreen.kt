package app.ironlog.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import app.ironlog.data.db.SessionFull
import app.ironlog.data.repo.Burn
import app.ironlog.data.repo.EnergyRepository
import app.ironlog.data.repo.ExerciseRepository
import app.ironlog.data.repo.ProgressRepository
import app.ironlog.data.repo.RoutineRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.WorkoutRepository
import app.ironlog.domain.calc.BodySide
import app.ironlog.domain.calc.SideTimes
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.AppSettings
import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.domain.model.SetType
import app.ironlog.domain.model.TrackingType
import app.ironlog.domain.model.WeightUnit
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BurnButton
import app.ironlog.ui.components.ConfirmDialog
import app.ironlog.ui.components.KeypadLogic
import app.ironlog.ui.components.KeypadMode
import app.ironlog.ui.components.KeypadRequest
import app.ironlog.ui.components.KeypadSheet
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.nav.SessionDetailRoute
import app.ironlog.ui.workout.KeypadTarget
import app.ironlog.ui.workout.OpenKeypad
import app.ironlog.ui.workout.SetColumns
import app.ironlog.ui.workout.SetHeader
import app.ironlog.ui.workout.SetRow
import app.ironlog.ui.workout.Snack
import app.ironlog.ui.workout.WorkoutViewModel
import javax.inject.Inject
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SessionDetailState(
    val full: SessionFull? = null,
    val infos: Map<Long, ExerciseInfo> = emptyMap(),
    val settings: AppSettings = AppSettings(),
    val loading: Boolean = true,
)

/** Session detail / edit after the fact (SPEC F8.3, F8.5, S10). Edits persist immediately like the live logger. */
@HiltViewModel
class SessionDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val workouts: WorkoutRepository,
    exercises: ExerciseRepository,
    settings: SettingsRepository,
    private val routines: RoutineRepository,
    private val progress: ProgressRepository,
    private val energy: EnergyRepository,
) : ViewModel() {
    private val sessionId = savedStateHandle.toRoute<SessionDetailRoute>().sessionId
    private val _keypad = MutableStateFlow<OpenKeypad?>(null)
    val keypad: StateFlow<OpenKeypad?> = _keypad
    val burn: StateFlow<Burn?> = energy.session(sessionId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setOwnCalories(kcal: Int?) {
        burn.value?.let { b -> viewModelScope.launch { energy.setOwn(b.ref, kcal) } }
    }

    private val snacks = Channel<Snack>(Channel.BUFFERED)
    val events = snacks.receiveAsFlow()
    private var pending: Job? = null
    private var recompute: Job? = null

    /** Editing an old session can make or break later PRs (M2 acceptance): recompute once edits settle. */
    private fun recomputePrsSoon() {
        recompute?.cancel()
        recompute = viewModelScope.launch {
            delay(RECOMPUTE_DELAY_MS)
            progress.recomputeForSession(sessionId)
        }
    }

    override fun onCleared() {
        // The user may leave right after an edit: finish the recompute outside the cancelled viewModelScope.
        if (recompute?.isActive == true) {
            recompute?.cancel()
            @OptIn(DelicateCoroutinesApi::class)
            GlobalScope.launch { progress.recomputeForSession(sessionId) }
        }
    }

    private fun unitOf(setId: Long): WeightUnit {
        val st = state.value
        val ex = st.full?.exercises?.firstOrNull { e -> e.sets.any { it.id == setId } }
        return ex?.let { st.infos[it.sessionExercise.exerciseId] }?.unit(st.settings.unitWeight) ?: st.settings.unitWeight
    }

    val state: StateFlow<SessionDetailState> = combine(workouts.observeSession(sessionId), exercises.exercises, settings.settings) {
            full,
            all,
            s
        ->
        SessionDetailState(full, all.associateBy { it.id }, s, loading = false)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SessionDetailState())

    fun openKeypad(setId: Long, mode: KeypadMode) {
        val st = state.value
        val ex = st.full?.exercises?.firstOrNull { e -> e.sets.any { it.id == setId } } ?: return
        val set = ex.sets.first { it.id == setId }
        val name = st.infos[ex.sessionExercise.exerciseId]?.name.orEmpty()
        val u = unitOf(setId)
        val request = when (mode) {
            KeypadMode.WEIGHT -> KeypadRequest(
                "$name · weight",
                mode,
                Units.formatWeight(set.weightKg, u),
                Units.defaultIncrement(
                    st.infos[ex.sessionExercise.exerciseId]?.equipment ?: app.ironlog.domain.model.Equipment.OTHER,
                    u
                ),
                u.label
            )
            KeypadMode.REPS -> KeypadRequest("$name · reps", mode, set.reps?.toString().orEmpty())
            KeypadMode.REPS_LEFT -> KeypadRequest("$name · reps left", mode, (set.repsLeft ?: set.reps)?.toString().orEmpty())
            KeypadMode.REPS_RIGHT -> KeypadRequest("$name · reps right", mode, (set.repsRight ?: set.reps)?.toString().orEmpty())
            KeypadMode.WEIGHT_LEFT, KeypadMode.WEIGHT_RIGHT -> {
                val u = st.infos[ex.sessionExercise.exerciseId]?.unit(st.settings.unitWeight) ?: st.settings.unitWeight
                val w = if (mode == KeypadMode.WEIGHT_LEFT) set.weightLeftKg else set.weightRightKg
                KeypadRequest(
                    "$name · weight ${if (mode == KeypadMode.WEIGHT_LEFT) "left" else "right"}",
                    mode,
                    Units.formatWeight(w ?: set.weightKg, u),
                    Units.defaultIncrement(
                        st.infos[ex.sessionExercise.exerciseId]?.equipment ?: app.ironlog.domain.model.Equipment.OTHER,
                        u,
                    ),
                    u.label,
                )
            }
            KeypadMode.RPE -> KeypadRequest("$name · RPE", mode, Fmt.rpe(set.rpe))
            KeypadMode.DURATION -> KeypadRequest("$name · time (m:ss)", mode, KeypadLogic.secondsToDigits(set.durationSec ?: 0), 15.0)
            KeypadMode.DURATION_LEFT, KeypadMode.DURATION_RIGHT -> {
                val side = if (mode == KeypadMode.DURATION_LEFT) BodySide.LEFT else BodySide.RIGHT
                val sec = SideTimes.shown(set.durationLeftSec, set.durationRightSec, set.durationSec).of(side)
                KeypadRequest("$name · time ${side.label} (m:ss)", mode, KeypadLogic.secondsToDigits(sec ?: 0), 15.0)
            }
            KeypadMode.DISTANCE -> KeypadRequest(
                "$name · distance",
                mode,
                Units.formatDistance(set.distanceM, st.settings.unitDistance),
                0.1,
                st.settings.unitDistance.label,
            )
        }
        _keypad.value = OpenKeypad(KeypadTarget(setId, mode), request)
    }

    fun onKeypadChange(text: String) {
        val target = _keypad.value?.target ?: return
        val s = state.value.settings.copy(unitWeight = unitOf(target.setId))
        pending?.cancel()
        pending = viewModelScope.launch {
            delay(WorkoutViewModel.DEBOUNCE_MS)
            workouts.updateSet(target.setId) { WorkoutViewModel.applyText(it, target.mode, text, s) }
            recomputePrsSoon()
        }
    }

    fun closeKeypad() {
        _keypad.value = null
    }

    fun toggle(setId: Long) {
        viewModelScope.launch {
            workouts.toggleComplete(setId)
            recomputePrsSoon()
        }
    }

    fun setType(setId: Long, type: SetType) {
        viewModelScope.launch {
            workouts.updateSet(setId) { it.copy(setType = type) }
            recomputePrsSoon()
        }
    }

    fun deleteSet(setId: Long) {
        viewModelScope.launch {
            val d = workouts.deleteSet(setId) ?: return@launch
            recomputePrsSoon()
            snacks.send(
                Snack("Set deleted", "Undo") {
                    viewModelScope.launch {
                        workouts.restoreSet(d)
                        recomputePrsSoon()
                    }
                },
            )
        }
    }

    fun delete(onDone: () -> Unit) {
        viewModelScope.launch {
            workouts.deleteSession(sessionId)
            onDone()
        }
    }

    /** F3.5: a routine with this session's exercises; each set's logged weight and reps become its target. */
    fun saveAsRoutine(name: String) {
        viewModelScope.launch {
            val full = state.value.full ?: return@launch
            if (full.exercises.none { e -> e.sets.any { it.isCompleted } }) {
                snacks.send(Snack("No completed sets to save"))
                return@launch
            }
            routines.createFromSession(full, name.trim().ifBlank { full.session.name })
            snacks.send(Snack("Saved as routine \"${name.trim().ifBlank { full.session.name }}\""))
        }
    }

    /** F8.5: new session with the same exercises (swapped-out cards excluded). */
    fun repeat(onStarted: (Long) -> Unit) {
        viewModelScope.launch {
            if (workouts.getInProgress() != null) {
                snacks.send(Snack("Finish or discard the current workout first"))
                return@launch
            }
            val full = state.value.full ?: return@launch
            val id = workouts.start(null, name = full.session.name)
            val exerciseIds = full.exercises.sortedBy {
                it.sessionExercise.sortOrder
            }.filterNot { it.sessionExercise.isSwappedOut }.map { it.sessionExercise.exerciseId }
            workouts.addExercises(id, exerciseIds)
            onStarted(id)
        }
    }
}

@Composable
fun SessionDetailScreen(onBack: () -> Unit, onStarted: (Long) -> Unit, vm: SessionDetailViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val keypad by vm.keypad.collectAsState()
    val burn by vm.burn.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var confirmDelete by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf<String?>(null) }
    var asLogged by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        vm.events.collect { s ->
            if (snackbar.showSnackbar(s.message, s.action) == SnackbarResult.ActionPerformed) s.onAction?.invoke()
        }
    }
    val full = state.full
    LaunchedEffect(full, state.loading) { if (!state.loading && full == null) onBack() }
    Scaffold(
        topBar = {
            BackTopBar(full?.session?.name ?: "Workout", onBack) {
                IconButton(onClick = { vm.repeat(onStarted) }) { Icon(Icons.Default.Replay, contentDescription = "Repeat this workout") }
                IconButton(onClick = { naming = full?.session?.name.orEmpty() }) {
                    Icon(Icons.Default.BookmarkAdd, contentDescription = "Save as routine")
                }
                IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.Delete, contentDescription = "Delete workout") }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (full == null) return@Scaffold
        val s = full.session
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${Fmt.date(s.startedAt, s.zoneId)} · ${Fmt.time(s.startedAt)}", style = MaterialTheme.typography.titleMedium)
                    s.endedAt?.let {
                        Text("Duration ${Fmt.duration((it - s.startedAt) / 1000)}", style = MaterialTheme.typography.bodyMedium)
                    }
                    s.perceivedEffort?.let { Text("Effort $it/10", style = MaterialTheme.typography.bodyMedium) }
                    BurnButton(burn, vm::setOwnCalories)
                    s.notes?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        if (asLogged) {
                            "Sets in the order you logged them. Switch to By exercise to edit."
                        } else {
                            "Tap a value to fix it; swipe a set left to delete it."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        listOf("By exercise", "As logged").forEachIndexed { i, label ->
                            SegmentedButton(
                                selected = asLogged == (i == 1),
                                onClick = { asLogged = i == 1 },
                                shape = SegmentedButtonDefaults.itemShape(i, 2),
                            ) { Text(label) }
                        }
                    }
                }
            }
            if (asLogged) {
                loggedOrderItems(full, state.infos, state.settings)
                return@LazyColumn
            }
            items(full.exercises.sortedBy { it.sessionExercise.sortOrder }, key = { it.sessionExercise.id }) { ex ->
                val info = state.infos[ex.sessionExercise.exerciseId]
                val cols = SetColumns.of(
                    info?.trackingType ?: TrackingType.WEIGHT_REPS,
                    state.settings.showRpeColumn,
                    info?.isUnilateral == true
                )
                val unit = info?.unit(state.settings.unitWeight) ?: state.settings.unitWeight
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
                ) {
                    Text(
                        info?.name.orEmpty() + if (ex.sessionExercise.isSwappedOut) " (swapped)" else "",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp),
                    )
                    SetHeader(cols, unit, state.settings.unitDistance)
                    var working = 0
                    ex.sets.sortedBy { it.setIndex }.forEach { set ->
                        val badge = if (set.setType == SetType.WORKING) (++working).toString() else set.setType.badge
                        key(set.id) {
                            SetRow(
                                set = set,
                                badge = badge,
                                previous = "",
                                cols = cols,
                                unit = unit,
                                distance = state.settings.unitDistance,
                                focused = false,
                                onValue = { vm.openKeypad(set.id, it) },
                                onToggle = { vm.toggle(set.id) },
                                onType = { vm.setType(set.id, it) },
                                onDelete = { vm.deleteSet(set.id) },
                                onLongPress = {},
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.surface)
                        }
                    }
                }
            }
        }
    }
    keypad?.let { KeypadSheet(it.request, onChange = vm::onKeypadChange, onDone = vm::closeKeypad) }
    naming?.let { current ->
        AlertDialog(
            onDismissRequest = { naming = null },
            title = { Text("Save as routine") },
            text = {
                OutlinedTextField(
                    value = current,
                    onValueChange = { naming = it },
                    label = { Text("Routine name") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.saveAsRoutine(current)
                    naming = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { naming = null }) { Text("Cancel") } },
        )
    }
    if (confirmDelete) {
        ConfirmDialog(
            title = "Delete this workout?",
            text = "Its sets disappear from history and stats. This can't be undone.",
            confirmLabel = "Delete",
            onConfirm = {
                confirmDelete = false
                vm.delete {} // the screen closes itself once the session is gone
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

private const val RECOMPUTE_DELAY_MS = 1_000L

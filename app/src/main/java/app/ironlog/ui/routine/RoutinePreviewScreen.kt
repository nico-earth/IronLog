package app.ironlog.ui.routine

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.RoutineFull
import app.ironlog.data.db.RoutineSetEntity
import app.ironlog.data.repo.ExerciseRepository
import app.ironlog.data.repo.RoutineRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.WorkoutRepository
import app.ironlog.domain.model.AppSettings
import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.domain.model.SetType
import app.ironlog.domain.model.WeightUnit
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.ConfirmDialog
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.nav.RoutinePreviewRoute
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class RoutinePreviewState(
    val routine: RoutineFull? = null,
    val infos: Map<Long, ExerciseInfo> = emptyMap(),
    val settings: AppSettings = AppSettings(),
    val loading: Boolean = true,
)

/** Routine preview (SPEC S2). */
@HiltViewModel
class RoutinePreviewViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val routines: RoutineRepository,
    private val workouts: WorkoutRepository,
    exercises: ExerciseRepository,
    settings: SettingsRepository,
) : ViewModel() {
    private val routineId = savedStateHandle.toRoute<RoutinePreviewRoute>().routineId

    val state: StateFlow<RoutinePreviewState> = combine(routines.observe(routineId), exercises.exercises, settings.settings) { r, all, s ->
        RoutinePreviewState(r, all.associateBy { it.id }, s, loading = false)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RoutinePreviewState())

    fun start(onStarted: (Long) -> Unit) {
        viewModelScope.launch { onStarted(workouts.start(routineId)) }
    }

    fun duplicate() {
        viewModelScope.launch { routines.duplicate(routineId) }
    }

    fun delete(onDone: () -> Unit) {
        viewModelScope.launch {
            routines.delete(routineId)
            onDone()
        }
    }
}

/** "3 × 8–12 @ 135 lb" style summary of routine set targets. */
fun targetSummary(sets: List<RoutineSetEntity>, unit: WeightUnit): String {
    val working = sets.filter { it.setType != SetType.WARMUP }
    val warm = sets.size - working.size
    val first = working.firstOrNull() ?: return Fmt.count(sets.size, "set")
    val same = working.all {
        it.targetRepsMin == first.targetRepsMin && it.targetRepsMax == first.targetRepsMax &&
            it.targetWeightKg == first.targetWeightKg
    }
    val reps = Fmt.repsRange(first.targetRepsMin, first.targetRepsMax)
    val base = if (same) {
        "${working.size} × ${reps.ifEmpty { "?" }}" + (first.targetWeightKg?.let { " @ ${Fmt.weight(it, unit, withUnit = true)}" } ?: "")
    } else {
        Fmt.count(working.size, "set")
    }
    return if (warm > 0) "$warm warm-up + $base" else base
}

@Composable
fun RoutinePreviewScreen(onBack: () -> Unit, onEdit: () -> Unit, onStarted: (Long) -> Unit, vm: RoutinePreviewViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val r = state.routine
    LaunchedEffect(r, state.loading) { if (!state.loading && r == null) onBack() }
    Scaffold(
        topBar = {
            BackTopBar(r?.routine?.name.orEmpty(), onBack) {
                IconButton(onClick = onEdit) { Icon(Icons.Default.Edit, contentDescription = "Edit routine") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "More") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Duplicate") }, onClick = {
                            menu = false
                            vm.duplicate()
                        })
                        DropdownMenuItem(text = { Text("Delete") }, onClick = {
                            menu = false
                            confirmDelete = true
                        })
                    }
                }
            }
        },
        bottomBar = {
            BigButton("Start workout", onClick = {
                vm.start(onStarted)
            }, icon = Icons.Default.PlayArrow, modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp))
        },
    ) { padding ->
        if (r == null) return@Scaffold
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 16.dp)) {
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        r.routine.lastPerformedAt?.let {
                            "Last performed ${Fmt.ago(it)}"
                        } ?: "Never performed",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    r.routine.notes?.let { Text(it) }
                }
            }
            items(r.exercises.sortedBy { it.routineExercise.sortOrder }, key = { it.routineExercise.id }) { re ->
                val info = state.infos[re.routineExercise.exerciseId]
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    re.routineExercise.supersetGroup?.let {
                        Text("Superset", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    Text(info?.name.orEmpty(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        targetSummary(
                            re.sets.sortedBy {
                                it.setIndex
                            },
                            state.settings.unitWeight
                        ),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    re.routineExercise.notes?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                HorizontalDivider()
            }
        }
    }
    if (confirmDelete) {
        ConfirmDialog(
            title = "Delete routine?",
            text = "Past workouts stay in History. Program days using it will need a new routine.",
            confirmLabel = "Delete",
            onConfirm = {
                confirmDelete = false
                vm.delete {} // the screen closes itself once the routine is gone
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

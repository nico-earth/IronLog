package app.ironlog.ui.library

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.ExerciseHistoryRow
import app.ironlog.data.repo.ExercisePhotoRepository
import app.ironlog.data.repo.ExerciseRepository
import app.ironlog.data.repo.ProgressRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.localDateOf
import app.ironlog.data.repo.toLogged
import app.ironlog.domain.calc.ChartRange
import app.ironlog.domain.calc.E1rm
import app.ironlog.domain.calc.ProgressCalc
import app.ironlog.domain.calc.SessionPoint
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.AlternativeSource
import app.ironlog.domain.model.AppSettings
import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.domain.model.WeightUnit
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.ConfirmDialog
import app.ironlog.ui.components.LineChart
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.nav.ExerciseDetailRoute
import app.ironlog.ui.picker.ExercisePickerSheet
import app.ironlog.ui.workout.HistoryBlock
import app.ironlog.ui.workout.Snack
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AltUi(val exercise: ExerciseInfo, val pinned: Boolean, val swaps: Int)

data class Bests(val heaviestKg: Double?, val bestE1rmKg: Double?, val mostReps: Int?)

/** What the exercise chart shows (SPEC F9.3). */
enum class ChartMetric(val label: String) { E1RM("Est. 1RM"), TOP_SET("Top set"), VOLUME("Volume") }

data class ExerciseDetailState(
    val exercise: ExerciseInfo? = null,
    val settings: AppSettings = AppSettings(),
    val alternatives: List<AltUi> = emptyList(),
    val sessions: List<List<ExerciseHistoryRow>> = emptyList(),
    val bests: Bests = Bests(null, null, null),
    val points: List<SessionPoint> = emptyList(),
    val metric: ChartMetric = ChartMetric.E1RM,
    val range: ChartRange = ChartRange.M6,
    val loading: Boolean = true,
) {
    /** Unit for this exercise: its own override or the global setting. */
    val unit: WeightUnit get() = exercise?.unit(settings.unitWeight) ?: settings.unitWeight
}

/** Exercise detail (SPEC F1.2, F1.4, F1.6, F8.4, S12). Charts arrive in M2. */
@HiltViewModel
class ExerciseDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val exercises: ExerciseRepository,
    settings: SettingsRepository,
    private val progress: ProgressRepository,
    private val photos: ExercisePhotoRepository,
) : ViewModel() {
    private val chart = MutableStateFlow(ChartMetric.E1RM to ChartRange.M6)

    val exerciseId = savedStateHandle.toRoute<ExerciseDetailRoute>().exerciseId
    private val snacks = Channel<Snack>(Channel.BUFFERED)
    val events = snacks.receiveAsFlow()

    val state: StateFlow<ExerciseDetailState> = combine(
        exercises.exercises,
        exercises.history(exerciseId),
        exercises.observeAlternatives(exerciseId),
        settings.settings,
        combine(progress.observeCompletedSets(exerciseId), chart, ::Pair),
    ) { all, history, alts, s, (sets, chartSel) ->
        val byId = all.associateBy { it.id }
        val altUi = alts.groupBy { it.alternativeId }.mapNotNull { (id, list) ->
            byId[id]?.let {
                AltUi(
                    it,
                    list.any { a -> a.source == AlternativeSource.USER },
                    list.filter { a ->
                        a.source ==
                            AlternativeSource.LEARNED
                    }.sumOf { a -> a.useCount }
                )
            }
        }.sortedWith(compareByDescending<AltUi> { it.pinned }.thenByDescending { it.swaps })
        val working = history.filter { it.setType.isWorking }
        val logged = sets.map { it.toLogged() }
        val zones = sets.associate { it.sessionId to it.zoneId }
        val points = ProgressCalc.exerciseSeries(logged, { localDateOf(it.sessionStartedAt, zones[it.sessionId].orEmpty()) }, s.e1rmFormula)
        ExerciseDetailState(
            exercise = byId[exerciseId],
            settings = s,
            alternatives = altUi,
            sessions = history.groupBy { it.sessionId }.values.toList(),
            bests = Bests(
                heaviestKg = working.mapNotNull { it.weightKg }.maxOrNull(),
                bestE1rmKg = working.mapNotNull { r ->
                    r.weightKg?.let { w -> r.reps?.let { E1rm.estimate(w, it, s.e1rmFormula) } }
                }.maxOrNull(),
                mostReps = working.mapNotNull { it.reps }.maxOrNull(),
            ),
            points = points,
            metric = chartSel.first,
            range = chartSel.second,
            loading = false,
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ExerciseDetailState())

    fun setMetric(m: ChartMetric) = chart.update { it.copy(first = m) }

    fun setRange(r: ChartRange) = chart.update { it.copy(second = r) }

    /** F1.5: all history moves to [intoId]; this exercise disappears (confirmed in the UI). */
    fun mergeInto(intoId: Long, onMerged: (Long) -> Unit) {
        viewModelScope.launch {
            if (exercises.merge(exerciseId, intoId)) {
                progress.recomputePrs(listOf(intoId))
                onMerged(intoId)
            }
        }
    }

    fun cameraUri(): Uri = photos.cameraUri()

    fun setPhoto(uri: Uri) {
        viewModelScope.launch {
            if (!photos.setPhoto(exerciseId, uri)) snacks.send(Snack("Couldn't read that photo"))
        }
    }

    /** No confirmation: Undo puts the same photo back; the file is pruned later. */
    fun removePhoto() {
        viewModelScope.launch {
            val old = photos.detachPhoto(exerciseId) ?: return@launch
            snacks.send(
                Snack("Photo removed", "Undo") { viewModelScope.launch { photos.restorePhoto(exerciseId, old) } },
            )
        }
    }

    fun toggleFavorite() {
        val e = state.value.exercise ?: return
        viewModelScope.launch { exercises.setFavorite(e.id, !e.isFavorite) }
    }

    fun toggleHidden() {
        val e = state.value.exercise ?: return
        viewModelScope.launch {
            exercises.setHidden(e.id, !e.isHidden)
            snacks.send(
                Snack(if (e.isHidden) "Visible again" else "Hidden from lists", "Undo") {
                    viewModelScope.launch { exercises.setHidden(e.id, e.isHidden) }
                }
            )
        }
    }

    /** F1.4: deletion is blocked when history exists; offer Hide instead. */
    fun delete(onDeleted: () -> Unit) {
        val e = state.value.exercise ?: return
        viewModelScope.launch {
            if (exercises.delete(e.id)) {
                onDeleted()
            } else {
                snacks.send(
                    Snack("Used in workouts or routines, so it can't be deleted", "Hide it") {
                        viewModelScope.launch { exercises.setHidden(e.id, true) }
                    }
                )
            }
        }
    }

    fun pin(altId: Long) {
        viewModelScope.launch { exercises.pin(exerciseId, altId) }
    }

    fun unpin(altId: Long) {
        viewModelScope.launch { exercises.unpin(exerciseId, altId) }
    }
}

@Composable
fun ExerciseDetailScreen(
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onOpenSession: (Long) -> Unit,
    onMerged: (Long) -> Unit,
    vm: ExerciseDetailViewModel = hiltViewModel()
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var menu by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }
    var mergePicker by remember { mutableStateOf(false) }
    var mergeTarget by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(Unit) {
        vm.events.collect { s -> if (snackbar.showSnackbar(s.message, s.action) == SnackbarResult.ActionPerformed) s.onAction?.invoke() }
    }
    val e = state.exercise
    val unit = state.unit
    Scaffold(
        topBar = {
            BackTopBar(e?.name ?: "", onBack) {
                if (e != null) {
                    IconButton(onClick = vm::toggleFavorite) {
                        Icon(if (e.isFavorite) Icons.Default.Star else Icons.Default.StarBorder, contentDescription = "Favorite")
                    }
                    IconButton(onClick = onEdit) { Icon(Icons.Default.Edit, contentDescription = "Edit") }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text(if (e.isHidden) "Unhide" else "Hide") }, onClick = {
                                menu = false
                                vm.toggleHidden()
                            })
                            DropdownMenuItem(text = { Text("Merge into…") }, onClick = {
                                menu = false
                                mergePicker = true
                            })
                            DropdownMenuItem(text = { Text("Delete") }, onClick = {
                                menu = false
                                vm.delete(onBack)
                            })
                        }
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (e == null) return@Scaffold
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                PhotoControls(
                    e,
                    cameraUri = vm::cameraUri,
                    onPicked = vm::setPhoto,
                    onRemove = vm::removePhoto,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                )
            }
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        listOfNotNull(e.equipment.label, e.category.label, e.mechanic?.label, e.movementPattern?.label).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (e.primaryMuscles.isNotEmpty()) {
                        Text(
                            "Primary: ${e.primaryMuscles.joinToString(", ") {
                                it.label
                            }}",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    if (e.secondaryMuscles.isNotEmpty()) {
                        Text(
                            "Secondary: ${e.secondaryMuscles.joinToString(", ") {
                                it.label
                            }}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (e.aliases.isNotEmpty()) {
                        Text(
                            "Also: ${e.aliases.joinToString(", ")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            item {
                SectionHeader("Bests")
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    app.ironlog.ui.home.Stat(
                        "Heaviest",
                        state.bests.heaviestKg?.let { Units.formatWeight(it, unit, withUnit = true) } ?: "–"
                    )
                    app.ironlog.ui.home.Stat(
                        "Best e1RM",
                        state.bests.bestE1rmKg?.let { Units.formatWeight(it, unit, withUnit = true) } ?: "–"
                    )
                    app.ironlog.ui.home.Stat("Most reps", state.bests.mostReps?.toString() ?: "–")
                }
            }
            item { ProgressSection(state, vm) }
            item {
                SectionHeader("Alternatives") {
                    TextButton(onClick = { picker = true }) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Text("Pin")
                    }
                }
            }
            if (state.alternatives.isEmpty()) {
                item {
                    Text(
                        "Swaps you make and alternatives you pin show up here.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
            }
            items(state.alternatives, key = { "a${it.exercise.id}" }) { alt ->
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(alt.exercise.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            listOfNotNull(
                                "pinned".takeIf {
                                    alt.pinned
                                },
                                "swapped ${alt.swaps}×".takeIf { alt.swaps > 0 }
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (alt.pinned) {
                        IconButton(onClick = { vm.unpin(alt.exercise.id) }, modifier = Modifier.size(48.dp)) {
                            Icon(
                                Icons.Default.PushPin,
                                contentDescription = "Unpin ${alt.exercise.name}",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    } else {
                        IconButton(onClick = { vm.pin(alt.exercise.id) }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Outlined.PushPin, contentDescription = "Pin ${alt.exercise.name}")
                        }
                    }
                }
            }
            item { SectionHeader("History") }
            if (state.sessions.isEmpty()) {
                item {
                    Text(
                        "Not logged yet.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
            }
            items(state.sessions, key = { "s${it.first().sessionId}" }) { sets ->
                Box(
                    Modifier.fillMaxWidth().clickable {
                        onOpenSession(sets.first().sessionId)
                    }.padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    HistoryBlock(sets, unit)
                }
            }
        }
    }
    if (picker) {
        ExercisePickerSheet(
            title = "Pin an alternative",
            multiSelect = false,
            onPicked = {
                picker = false
                vm.pin(it.first())
            },
            onCreate = { picker = false },
            onDismiss = { picker = false },
            excludeIds = setOf(vm.exerciseId),
        )
    }
    if (mergePicker) {
        ExercisePickerSheet(
            title = "Merge into…",
            multiSelect = false,
            onPicked = {
                mergePicker = false
                mergeTarget = it.first()
            },
            onCreate = { mergePicker = false },
            onDismiss = { mergePicker = false },
            excludeIds = setOf(vm.exerciseId),
        )
    }
    mergeTarget?.let { target ->
        ConfirmDialog(
            title = "Merge ${e?.name.orEmpty()}?",
            text = "All its workouts, routine slots and alternatives move to the exercise you picked, and " +
                "${e?.name.orEmpty()} is removed (its name stays searchable as an alias). This can't be undone.",
            confirmLabel = "Merge",
            onConfirm = {
                mergeTarget = null
                vm.mergeInto(target, onMerged)
            },
            onDismiss = { mergeTarget = null },
        )
    }
}

private val ChartDate = DateTimeFormatter.ofPattern("d MMM")
private val ChartDateYear = DateTimeFormatter.ofPattern("MMM yy")

/** F9.3: best e1RM / top set / volume per session, 3M · 6M · 1Y · All. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProgressSection(state: ExerciseDetailState, vm: ExerciseDetailViewModel) {
    val unit = state.unit
    SectionHeader("Progress")
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChartMetric.entries.forEach { m ->
            FilterChip(selected = state.metric == m, onClick = { vm.setMetric(m) }, label = { Text(m.label) })
        }
    }
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChartRange.entries.forEach { r -> FilterChip(selected = state.range == r, onClick = { vm.setRange(r) }, label = { Text(r.label) }) }
    }
    val points = remember(state.points, state.range) { ProgressCalc.inRange(state.points, state.range, LocalDate.now()) }
    val values = points.mapNotNull { p ->
        when (state.metric) {
            ChartMetric.E1RM -> p.bestE1rmKg
            ChartMetric.TOP_SET -> p.topSetKg
            ChartMetric.VOLUME -> p.volumeKg.takeIf { it > 0 }
        }?.let { p.date to Units.fromKg(it, unit) }
    }
    if (values.size < 2) {
        Text(
            if (state.points.isEmpty()) "Log this exercise in two workouts to see a trend." else "Not enough data in this range.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
        return
    }
    val spansYears = values.first().first.year != values.last().first.year
    LineChart(
        values = values.map { it.second },
        xLabel = { i -> values.getOrNull(i)?.first?.format(if (spansYears) ChartDateYear else ChartDate).orEmpty() },
        yLabel = { v ->
            if (state.metric ==
                ChartMetric.VOLUME
            ) {
                Fmt.volume(Units.toKg(v, unit), unit)
            } else {
                "${Units.formatDecimals(v, 1)} ${unit.label}"
            }
        },
        modifier = Modifier.fillMaxWidth().height(220.dp).padding(horizontal = 8.dp),
    )
}

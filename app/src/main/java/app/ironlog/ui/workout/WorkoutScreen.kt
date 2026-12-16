package app.ironlog.ui.workout

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ironlog.data.db.ExerciseHistoryRow
import app.ironlog.domain.calc.CardioCalc
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.SetType
import app.ironlog.domain.model.TrackingType
import app.ironlog.domain.model.WeightUnit
import app.ironlog.service.RestTimerState
import app.ironlog.ui.cardio.CardioExtrasSheet
import app.ironlog.ui.cardio.cardioPaceText
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.ConfirmDialog
import app.ironlog.ui.components.FitText
import app.ironlog.ui.components.KeypadSheet
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.picker.ExercisePickerSheet
import app.ironlog.ui.rememberNow
import app.ironlog.ui.swap.SwapSheet
import app.ironlog.ui.theme.BigNumberStyle
import kotlinx.coroutines.launch

private const val MS_PER_SEC = 1_000

/** Ask the row holding [setId] to scroll itself into view; [nonce] repeats the request for the same set. */
private data class BringRequest(val setId: Long, val nonce: Long)

/** A row counts as on screen when this share of it is visible. */
private const val VISIBLE_SHARE = 0.6f

/** Text dialog target: set notes or exercise notes. */
private data class NotesEdit(val title: String, val initial: String, val hint: String? = null, val save: (String) -> Unit)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkoutScreen(
    onBack: () -> Unit,
    onFinish: (Long) -> Unit,
    onDiscarded: () -> Unit,
    onCreateExercise: (String) -> Unit,
    createdExerciseId: Long?,
    consumeCreated: () -> Unit,
    vm: WorkoutViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val keypad by vm.keypad.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    var pickerOpen by remember { mutableStateOf(false) }
    var swapFor by remember { mutableStateOf<CardUi?>(null) }
    var pickAnyForSwap by remember { mutableStateOf<Long?>(null) }
    var historyFor by remember { mutableStateOf<CardUi?>(null) }
    var notes by remember { mutableStateOf<NotesEdit?>(null) }
    var extrasFor by remember { mutableStateOf<Long?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    // Card id the reorder sheet opened from (0 = top-bar menu); null = closed.
    var reorderFrom by remember { mutableStateOf<Long?>(null) }
    var restFor by remember { mutableStateOf<CardUi?>(null) }

    // Jump to next set: after a log the list scrolls to the next set; "Next set" appears while it's off screen.
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var bring by remember { mutableStateOf<BringRequest?>(null) }
    var visibleFocus by remember { mutableStateOf<Long?>(null) }
    val cardsNow by rememberUpdatedState(state.cards)
    fun scrollToSet(setId: Long) {
        scope.launch {
            val idx = cardsNow.indexOfFirst { c -> c.sets.any { it.set.id == setId } }
            if (idx < 0) return@launch
            // Card off screen: bring it in first (its rows aren't composed yet), then the row itself.
            if (listState.layoutInfo.visibleItemsInfo.none { it.index == idx }) listState.animateScrollToItem(idx)
            bring = BringRequest(setId, System.nanoTime())
        }
    }
    LaunchedEffect(Unit) { vm.scrollToSet.collect { scrollToSet(it) } }

    LaunchedEffect(Unit) {
        vm.events.collect { s ->
            val result = snackbar.showSnackbar(
                s.message,
                actionLabel = s.action,
                duration = if (s.action != null && !s.short) SnackbarDuration.Long else SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed) s.onAction?.invoke()
        }
    }
    LaunchedEffect(state.gone) { if (state.gone) onBack() }
    LaunchedEffect(createdExerciseId) {
        createdExerciseId?.let {
            vm.onExerciseCreated(it)
            consumeCreated()
        }
    }
    NotificationPermissionRequest()
    KeepScreenOn(state.settings.keepScreenOnDuringWorkout && !state.loading)

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                title = { WorkoutHeader(state) },
                actions = {
                    val allCollapsed = state.cards.isNotEmpty() && state.collapsed.size == state.cards.size
                    // On a narrow phone with a large font the header needs this room; ⋮ has the same actions.
                    val roomy =
                        LocalConfiguration.current.screenWidthDp >= ROOMY_WIDTH_DP && LocalDensity.current.fontScale <= ROOMY_FONT_SCALE
                    if (roomy) {
                        IconButton(onClick = { if (allCollapsed) vm.expandAll() else vm.collapseAll() }) {
                            Icon(
                                if (allCollapsed) Icons.Default.UnfoldMore else Icons.Default.UnfoldLess,
                                contentDescription = if (allCollapsed) "Expand all exercises" else "Collapse all exercises",
                            )
                        }
                    }
                    Button(onClick = { onFinish(vm.sessionId) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Finish") }
                    Box {
                        IconButton(onClick = { menuOpen = true }) { Icon(Icons.Default.MoreVert, contentDescription = "More") }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(text = { Text("Expand all") }, onClick = {
                                menuOpen = false
                                vm.expandAll()
                            })
                            DropdownMenuItem(text = { Text("Collapse all") }, onClick = {
                                menuOpen = false
                                vm.collapseAll()
                            })
                            DropdownMenuItem(text = { Text("Reorder exercises") }, onClick = {
                                menuOpen = false
                                reorderFrom = 0L
                            })
                            DropdownMenuItem(text = { Text("Discard workout") }, onClick = {
                                menuOpen = false
                                confirmDiscard = true
                            })
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = { state.rest?.let { RestBar(it, onAdd = vm::restAdd, onSkip = vm::restSkip) } },
        floatingActionButton = {
            val target = state.focusSetId
            if (target != null && visibleFocus != target && keypad == null && !state.loading) {
                val idx = state.cards.indexOfFirst { c -> c.sets.any { it.set.id == target } }
                // derivedStateOf: recompose only when the arrow flips, not on every scrolled pixel.
                val above by remember(idx) { derivedStateOf { idx in 0 until listState.firstVisibleItemIndex } }
                ExtendedFloatingActionButton(
                    onClick = {
                        state.cards.getOrNull(idx)?.let { vm.expand(it.se.id) }
                        scrollToSet(target)
                    },
                    icon = { Icon(if (above) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward, contentDescription = null) },
                    text = { Text("Next set") },
                )
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), state = listState, contentPadding = PaddingValues(bottom = 96.dp)) {
            itemsIndexed(state.cards, key = { _, c -> c.se.id }) { i, card ->
                ExerciseCard(
                    card = card,
                    prevGroup = state.cards.getOrNull(i - 1)?.let { it.se.supersetGroup ?: NO_GROUP },
                    nextGroup = state.cards.getOrNull(i + 1)?.let { it.se.supersetGroup ?: NO_GROUP },
                    onRestTime = { restFor = card },
                    state = state,
                    vm = vm,
                    onSwap = { swapFor = card },
                    onHistory = { historyFor = card },
                    onReorder = { reorderFrom = card.se.id },
                    collapsed = card.se.id in state.collapsed,
                    onToggleCollapsed = { vm.toggleCollapsed(card.se.id) },
                    onNotes = {
                        notes = NotesEdit("Today's note · ${card.name}", card.se.notes.orEmpty()) { vm.setExerciseNotes(card.se.id, it) }
                    },
                    onPermanentNote = {
                        notes = NotesEdit(
                            "Exercise note · ${card.name}",
                            card.info?.notes.orEmpty(),
                            hint = "Shown in every workout: seat height, grip, machine setting…",
                        ) { vm.setPermanentNote(card.se.exerciseId, it) }
                    },
                    onSetNotes = { set -> notes = NotesEdit("Set notes", set.notes.orEmpty()) { vm.setNotes(set.id, it) } },
                    onCardioExtras = { set -> extrasFor = set.id },
                    bring = bring,
                    onFocusVisible = { id, visible ->
                        if (visible) {
                            visibleFocus = id
                        } else if (visibleFocus == id) {
                            visibleFocus = null
                        }
                    },
                )
            }
            if (!state.loading) {
                item {
                    BigButton(
                        "Add exercise",
                        onClick = { pickerOpen = true },
                        icon = Icons.Default.Add,
                        colors = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(),
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                    )
                }
            }
        }
    }

    val timer by vm.timer.collectAsState()
    timer?.let { t ->
        ExerciseTimerSheet(
            t,
            sound = state.settings.restTimerSound,
            vibrate = state.settings.restTimerVibrate,
            onMode = vm::timerMode,
            onTarget = vm::timerTarget,
            onStart = vm::timerStart,
            onPause = vm::timerPause,
            onReset = vm::timerReset,
            onSave = vm::timerSave,
            onClose = vm::closeTimer,
        )
    }
    keypad?.let { k ->
        KeypadSheet(
            request = k.request,
            onChange = vm::onKeypadChange,
            onDone = vm::keypadDone,
            onNext = vm::keypadNext,
            onDismiss = vm::closeKeypad,
            plates = vm::plateText,
        )
    }
    if (pickerOpen) {
        ExercisePickerSheet(
            title = "Add exercise",
            multiSelect = true,
            onPicked = {
                pickerOpen = false
                vm.addExercises(it)
            },
            onCreate = {
                pickerOpen = false
                vm.createPurpose = CreatePurpose.Add
                onCreateExercise(it)
            },
            onDismiss = { pickerOpen = false },
        )
    }
    swapFor?.let { card ->
        SwapSheet(
            originalId = card.se.exerciseId,
            inSessionIds = state.cards.map { it.se.exerciseId }.toSet(),
            onChoose = {
                swapFor = null
                vm.swap(card.se.id, it)
            },
            onPickAny = {
                swapFor = null
                pickAnyForSwap = card.se.id
            },
            onDismiss = { swapFor = null },
        )
    }
    pickAnyForSwap?.let { seId ->
        ExercisePickerSheet(
            title = "Swap with…",
            multiSelect = false,
            onPicked = {
                pickAnyForSwap = null
                vm.swap(seId, it.first())
            },
            onCreate = {
                pickAnyForSwap = null
                vm.createPurpose = CreatePurpose.Swap(seId)
                onCreateExercise(it)
            },
            onDismiss = { pickAnyForSwap = null },
        )
    }
    restFor?.let { card ->
        RestTimeDialog(
            current = card.se.restSec,
            defaultSec = vm.defaultRestSec(card),
            onPick = {
                vm.setRest(card.se.id, it)
                restFor = null
            },
            onDismiss = { restFor = null },
        )
    }
    reorderFrom?.let { from ->
        ReorderExercisesSheet(
            cards = state.cards,
            highlightId = from,
            onReorder = vm::reorderExercises,
            onDismiss = { reorderFrom = null },
        )
    }
    historyFor?.let { card ->
        HistorySheet(
            card.name,
            vm,
            card.se.exerciseId,
            card.unit,
            state.settings.unitDistance,
            state.settings.e1rmFormula,
            onDismiss = { historyFor = null },
        )
    }
    notes?.let { n -> NotesDialog(n, onDismiss = { notes = null }) }
    extrasFor?.let { id ->
        val set = state.cards.firstNotNullOfOrNull { c -> c.sets.firstOrNull { it.set.id == id }?.set }
        if (set == null) {
            extrasFor = null
        } else {
            CardioExtrasSheet(
                set = set,
                onSave = { e, v -> vm.setCardioExtra(id, e, v) },
                onNotes = {
                    extrasFor = null
                    notes = NotesEdit("Set notes", set.notes.orEmpty()) { vm.setNotes(id, it) }
                },
                onDismiss = { extrasFor = null },
            )
        }
    }
    if (confirmDiscard) {
        ConfirmDialog(
            title = "Discard workout?",
            text = "All sets logged in this workout will be thrown away. This can't be undone.",
            confirmLabel = "Discard",
            onConfirm = {
                confirmDiscard = false
                vm.discard(onDiscarded)
            },
            onDismiss = { confirmDiscard = false },
        )
    }
}

@Composable
private fun WorkoutHeader(state: WorkoutUiState) {
    val now = rememberNow()
    val session = state.session ?: return
    Column {
        Text(session.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        FitText(
            "${Fmt.duration(
                (now - session.startedAt) / 1000
            )} · ${Fmt.volume(state.volumeKg, state.settings.unitWeight)} · ${Fmt.count(state.setsDone, "set")}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExerciseCard(
    card: CardUi,
    /** Neighbours' superset numbers ([NO_GROUP] = not in one); null = no neighbour on that side. */
    prevGroup: Int?,
    nextGroup: Int?,
    onRestTime: () -> Unit,
    state: WorkoutUiState,
    vm: WorkoutViewModel,
    onSwap: () -> Unit,
    onHistory: () -> Unit,
    onReorder: () -> Unit,
    collapsed: Boolean,
    onToggleCollapsed: () -> Unit,
    onNotes: () -> Unit,
    onPermanentNote: () -> Unit,
    onSetNotes: (app.ironlog.data.db.SetLogEntity) -> Unit,
    onCardioExtras: (app.ironlog.data.db.SetLogEntity) -> Unit,
    bring: BringRequest?,
    onFocusVisible: (setId: Long, visible: Boolean) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var photoOpen by remember { mutableStateOf(false) }
    if (photoOpen && card.info != null) app.ironlog.ui.components.PhotoViewerDialog(card.info, onDismiss = { photoOpen = false })
    val dim = card.se.skipped || card.se.isSwappedOut
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row {
            if (card.supersetLabel != null) {
                Box(Modifier.width(6.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
            }
            Column(Modifier.weight(1f).alpha(if (dim) 0.6f else 1f)) {
                Row(
                    Modifier.fillMaxWidth().combinedClickable(
                        onClickLabel = if (collapsed) "Expand" else "Collapse",
                        onClick = onToggleCollapsed,
                        onLongClick = onSwap,
                    ).padding(start = 4.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // ≡ opens the drag-to-reorder sheet (tap or start dragging it).
                    Icon(
                        Icons.Default.DragHandle,
                        contentDescription = "Reorder exercises",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(width = 36.dp, height = 48.dp)
                            .combinedClickable(onClick = onReorder)
                            .pointerInput(Unit) { detectDragGestures(onDragStart = { onReorder() }) { change, _ -> change.consume() } }
                            .padding(horizontal = 6.dp, vertical = 12.dp),
                    )
                    if (app.ironlog.ui.components.hasExercisePhoto(card.info)) {
                        // Tap = big animated photo; the set rows and the swap button are untouched.
                        app.ironlog.ui.components.ExerciseThumb(card.info, onClick = { photoOpen = true })
                        Spacer(Modifier.size(12.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        card.supersetLabel?.let {
                            Text("Superset $it", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                        FitText(
                            card.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            minSize = 13.sp,
                        )
                        val sub = when {
                            card.se.isSwappedOut -> "Partially done → swapped"
                            card.se.skipped -> "Skipped"
                            card.restSec == 0 -> "Rest off"
                            else -> "Rest ${Fmt.duration(card.restSec.toLong())}"
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            // Tap anywhere on the header to fold or unfold the card; the chevron shows which.
                            Icon(
                                if (collapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp).size(20.dp),
                            )
                        }
                    }
                    IconButton(onClick = onHistory, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.History, contentDescription = "History of ${card.name}")
                    }
                    if (!card.se.isSwappedOut) {
                        IconButton(onClick = onSwap, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Default.SwapHoriz, contentDescription = "Swap ${card.name}")
                        }
                    }
                    Box {
                        IconButton(onClick = {
                            menu = true
                        }, modifier = Modifier.size(48.dp)) { Icon(Icons.Default.MoreVert, contentDescription = "Exercise menu") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            fun item(label: String, action: () -> Unit) = DropdownMenuItemSpec(label, action)
                            listOfNotNull(
                                item("Swap", onSwap).takeIf { !card.se.isSwappedOut },
                                item("Reorder exercises", onReorder),
                                item("Superset with previous") { vm.linkSuperset(card.se.id, -1) }
                                    .takeIf { prevGroup != null && (card.se.supersetGroup == null || prevGroup != card.se.supersetGroup) },
                                item("Superset with next") { vm.linkSuperset(card.se.id, 1) }
                                    .takeIf { nextGroup != null && (card.se.supersetGroup == null || nextGroup != card.se.supersetGroup) },
                                item("Remove from superset") { vm.unlinkSuperset(card.se.id) }.takeIf { card.se.supersetGroup != null },
                                item("Rest time…", onRestTime),
                                item("Add warm-ups") { vm.addWarmups(card.se.id) }
                                    .takeIf { card.tracking.usesWeight && card.sets.none { it.set.setType == SetType.WARMUP } },
                                item(if (card.info?.notes == null) "Add exercise note" else "Edit exercise note", onPermanentNote),
                                item("Today's note", onNotes),
                                item(if (card.se.skipped) "Unskip" else "Skip") { vm.toggleSkip(card.se.id) },
                                item("Stopwatch") { vm.openStopwatch(card.se.id) },
                                item(if (card.logsSides) "Log both sides together" else "Log left/right separately") {
                                    vm.setLogSides(card, !card.logsSides)
                                }.takeIf { card.canLogSides },
                                item("View history", onHistory),
                                item("Remove") { vm.removeExercise(card.se.id) },
                            ).forEach { spec ->
                                DropdownMenuItem(text = { Text(spec.label) }, onClick = {
                                    menu = false
                                    spec.action()
                                })
                            }
                        }
                    }
                }
                if (collapsed) {
                    Text(
                        WorkoutViewModel.collapsedSummary(card),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (card.sets.isNotEmpty() && card.sets.all { it.set.isCompleted }) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
                    )
                }
                card.info?.notes?.let {
                    // Permanent note: shown even when collapsed, it's what you need at the machine.
                    Text(
                        "📌 $it",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = if (collapsed) 1 else Int.MAX_VALUE,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp),
                    )
                }
                if (!collapsed) {
                    card.se.notes?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }
                }
                if (!card.se.skipped && !collapsed) {
                    val cols = SetColumns.of(card.tracking, state.settings.showRpeColumn, card.logsSides)
                    Spacer(Modifier.size(4.dp))
                    val speed = CardioCalc.usesSpeed(card.name)
                    SetHeader(
                        cols,
                        card.unit,
                        state.settings.unitDistance,
                        paceLabel = if (speed) "Speed" else "/${state.settings.unitDistance.label}"
                    )
                    card.sets.forEach { row ->
                        androidx.compose.runtime.key(row.set.id) {
                            val focused = row.set.id == state.focusSetId
                            val requester = remember { BringIntoViewRequester() }
                            if (bring?.setId == row.set.id) LaunchedEffect(bring) { requester.bringIntoView() }
                            if (focused) DisposableEffect(Unit) { onDispose { onFocusVisible(row.set.id, false) } }
                            val report = if (focused) {
                                Modifier.onGloballyPositioned {
                                    val shown = it.boundsInWindow().height // clipped by the list's viewport
                                    onFocusVisible(row.set.id, it.size.height > 0 && shown >= it.size.height * VISIBLE_SHARE)
                                }
                            } else {
                                Modifier
                            }
                            Box(Modifier.fillMaxWidth().bringIntoViewRequester(requester).then(report)) {
                                SetRow(
                                    set = row.set,
                                    badge = row.badge,
                                    previous = row.previous,
                                    cols = cols,
                                    unit = card.unit,
                                    distance = state.settings.unitDistance,
                                    focused = focused,
                                    onValue = { mode -> vm.openKeypad(row.set.id, mode) },
                                    onToggle = { vm.toggleComplete(row.set.id) },
                                    onType = { vm.setType(row.set.id, it) },
                                    onDelete = { vm.deleteSet(row.set.id) },
                                    onLongPress = { if (cols.pace) onCardioExtras(row.set) else onSetNotes(row.set) },
                                    pace = cardioPaceText(card.name, row.set.durationSec, row.set.distanceM, state.settings.unitDistance),
                                    holdToLogMs = state.settings.holdToLogSec * MS_PER_SEC,
                                    onHoldHint = vm::holdHint,
                                    onTimer = { vm.openTimer(row.set.id) }.takeIf { card.tracking == TrackingType.DURATION },
                                    previousSides = if (cols.twoLines) sidePrevious(row.previousSet, card.unit) else null,
                                    onSideTimer = { side -> vm.openTimer(row.set.id, side) },
                                )
                            }
                            // Per-side sets are two lines tall: a thicker gap makes each set's end obvious.
                            HorizontalDivider(thickness = if (cols.twoLines) 4.dp else 1.dp, color = MaterialTheme.colorScheme.surface)
                        }
                    }
                    if (!card.se.isSwappedOut) {
                        TextButton(onClick = { vm.addSet(card.se.id) }, modifier = Modifier.padding(start = 8.dp).heightIn(min = 48.dp)) {
                            Icon(Icons.Default.Add, contentDescription = null)
                            Text("Add set")
                        }
                    }
                }
            }
        }
    }
}

private data class DropdownMenuItemSpec(val label: String, val action: () -> Unit)

/** Neighbour exists but isn't in a superset (keeps "no neighbour" = null distinct). */
private const val NO_GROUP = -1

private val REST_CHOICES = listOf(0, 30, 60, 90, 120, 180)

/** Rest for one exercise in this workout: its default, Off, or a fixed time. Written to session_exercise.restSec. */
@Composable
private fun RestTimeDialog(current: Int?, defaultSec: Int, onPick: (Int?) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rest time") },
        text = {
            Column {
                Text(
                    "For this exercise in this workout. In a superset the rest comes after the last exercise of the round.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val choices = listOf<Pair<Int?, String>>(null to "Default (${Fmt.duration(defaultSec.toLong())})") +
                    REST_CHOICES.map { it to if (it == 0) "Off" else Fmt.duration(it.toLong()) }
                choices.forEach { (sec, label) ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = sec == current, onClick = { onPick(sec) }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = sec == current, onClick = null)
                        Text(label, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun RestBar(rest: RestTimerState, onAdd: (Int) -> Unit, onSkip: () -> Unit) {
    rememberNow() // recompose every second
    val remaining = rest.remainingMs()
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp) {
        Column(Modifier.navigationBarsPadding()) {
            LinearProgressIndicator(
                progress = { (remaining / 1000f / rest.totalSec).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Rest", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FitText(Fmt.duration((remaining + 999) / 1000), style = BigNumberStyle, minSize = 20.sp)
                }
                FilledTonalButton(onClick = {
                    onAdd(-15)
                }, modifier = Modifier.heightIn(min = 56.dp), contentPadding = RestButtonPadding) { Text("−15") }
                Spacer(Modifier.size(8.dp))
                FilledTonalButton(onClick = {
                    onAdd(15)
                }, modifier = Modifier.heightIn(min = 56.dp), contentPadding = RestButtonPadding) { Text("+15") }
                Spacer(Modifier.size(8.dp))
                Button(onClick = onSkip, modifier = Modifier.heightIn(min = 56.dp), contentPadding = RestButtonPadding) { Text("Skip") }
            }
        }
    }
}

private const val ROOMY_WIDTH_DP = 380
private const val ROOMY_FONT_SCALE = 1.15f

/** Narrower than the buttons' default, so the time keeps room on narrow phones with a large font. */
private val RestButtonPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)

@Composable
fun HistoryBlock(sets: List<ExerciseHistoryRow>, unit: WeightUnit) {
    val first = sets.first()
    Column {
        Text("${Fmt.date(first.startedAt, first.zoneId)} · ${first.sessionName}", style = MaterialTheme.typography.titleSmall)
        Text(
            sets.sortedBy { it.setIndex }.joinToString("   ") { historyValue(it, unit) },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun NotesDialog(n: NotesEdit, onDismiss: () -> Unit) {
    var text by remember(n) { mutableStateOf(n.initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(n.title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = n.hint?.let { h -> { Text(h) } },
                minLines = 3,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = {
                n.save(text)
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** POST_NOTIFICATIONS (Android 13+) for the rest-timer notification; denial is fine, the in-app bar still works. */
@Composable
private fun NotificationPermissionRequest() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        val granted =
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!granted) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

/** F4.10: window keep-screen-on while the workout screen is visible. */
@Composable
private fun KeepScreenOn(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(enabled) {
        view.keepScreenOn = enabled
        onDispose { view.keepScreenOn = false }
    }
}

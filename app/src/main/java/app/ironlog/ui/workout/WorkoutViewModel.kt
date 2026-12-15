package app.ironlog.ui.workout

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.BarEntity
import app.ironlog.data.db.ExerciseHistoryRow
import app.ironlog.data.db.PlateEntity
import app.ironlog.data.db.SessionEntity
import app.ironlog.data.db.SessionExerciseEntity
import app.ironlog.data.db.SessionFull
import app.ironlog.data.db.SetLogEntity
import app.ironlog.data.repo.ExerciseRepository
import app.ironlog.data.repo.LastPerformance
import app.ironlog.data.repo.PlateRepository
import app.ironlog.data.repo.ProgressRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.WorkoutRepository
import app.ironlog.data.repo.restSecondsFor
import app.ironlog.data.repo.toPastSet
import app.ironlog.domain.calc.BodySide
import app.ironlog.domain.calc.ClockMode
import app.ironlog.domain.calc.ExerciseClock
import app.ironlog.domain.calc.FlowExercise
import app.ironlog.domain.calc.FlowSet
import app.ironlog.domain.calc.PrKind
import app.ironlog.domain.calc.SetFormat
import app.ironlog.domain.calc.Side
import app.ironlog.domain.calc.SideTimes
import app.ironlog.domain.calc.Sides
import app.ironlog.domain.calc.Units
import app.ironlog.domain.calc.Warmups
import app.ironlog.domain.calc.WorkoutFlow
import app.ironlog.domain.model.AppSettings
import app.ironlog.domain.model.Equipment
import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.domain.model.PastSet
import app.ironlog.domain.model.SessionStatus
import app.ironlog.domain.model.SetType
import app.ironlog.domain.model.TrackingType
import app.ironlog.domain.model.WeightUnit
import app.ironlog.service.RestTimerController
import app.ironlog.service.RestTimerState
import app.ironlog.service.WorkoutLimitChecker
import app.ironlog.ui.cardio.CardioExtra
import app.ironlog.ui.cardio.withExtra
import app.ironlog.ui.components.KeypadLogic
import app.ironlog.ui.components.KeypadMode
import app.ironlog.ui.components.KeypadRequest
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.format.PlateText
import app.ironlog.ui.format.PrText
import app.ironlog.ui.nav.WorkoutRoute
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The exercise timer sheet: [setId] gets the time when saved; null = a plain stopwatch. For a set timed left and right,
 * [side] is the side being timed and [next] the one that still has to be, if any.
 */
data class TimerUi(
    val setId: Long?,
    val title: String,
    val clock: ExerciseClock,
    val side: BodySide? = null,
    val next: BodySide? = null,
)

data class SetRowUi(
    val set: SetLogEntity,
    /** "W", "1", "2", "D"… */
    val badge: String,
    val previous: String,
    val previousSet: PastSet?,
)

data class CardUi(
    val se: SessionExerciseEntity,
    val info: ExerciseInfo?,
    val sets: List<SetRowUi>,
    val restSec: Int,
    /** "A", "B"… when part of a superset. */
    val supersetLabel: String?,
    /** Weight unit of this exercise: its own override (M2) or the global setting. */
    val unit: WeightUnit = WeightUnit.LB,
) {
    val name: String get() = info?.name ?: "Exercise"
    val tracking: TrackingType get() = info?.trackingType ?: TrackingType.WEIGHT_REPS

    /** Reps logged left and right (unilateral exercise). */
    val perSide: Boolean get() = info?.isUnilateral == true && tracking.usesReps

    /** Weight and reps per side, on two lines per set (Dec 2026). */
    val sideWeights: Boolean get() = perSide && tracking.usesWeight

    /** A time per side, on two lines per set (side plank). */
    val sideTimes: Boolean get() = info?.isUnilateral == true && tracking == TrackingType.DURATION

    val logsSides: Boolean get() = perSide || sideTimes

    /** "Log left/right separately" in ⋮: any exercise with reps, machines too (one side at a time on a pec deck), or timed. */
    val canLogSides: Boolean get() = tracking.usesReps || tracking == TrackingType.DURATION
}

data class WorkoutUiState(
    val session: SessionEntity? = null,
    val cards: List<CardUi> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val volumeKg: Double = 0.0,
    val setsDone: Int = 0,
    val rest: RestTimerState? = null,
    val focusSetId: Long? = null,
    /** Session-exercise ids whose card shows only its header and a one-line summary. */
    val collapsed: Set<Long> = emptySet(),
    val loading: Boolean = true,
    /** Session finished/discarded elsewhere or deleted: leave the screen. */
    val gone: Boolean = false,
)

data class KeypadTarget(val setId: Long, val mode: KeypadMode)

data class OpenKeypad(val target: KeypadTarget, val request: KeypadRequest)

data class Snack(
    val message: String,
    val action: String? = null,
    /** Show briefly even with an action (e.g. "Set logged · Undo" after every set). */
    val short: Boolean = false,
    // Last, so call sites can pass it as a trailing lambda.
    val onAction: (() -> Unit)? = null,
)

/** What to do with an exercise created from the picker's "Create '…'" row. */
sealed interface CreatePurpose {
    data object Add : CreatePurpose
    data class Swap(val seId: Long) : CreatePurpose
}

/** Live workout (SPEC F4, F5, S4). Every edit goes straight to Room; the UI only renders [state]. */
// One entry point per card/set action of the live workout screen: splitting it would only scatter the same state.
@Suppress("TooManyFunctions")
@HiltViewModel
class WorkoutViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val workouts: WorkoutRepository,
    private val exercises: ExerciseRepository,
    settingsRepository: SettingsRepository,
    plateRepository: PlateRepository,
    private val restTimer: RestTimerController,
    private val progress: ProgressRepository,
    private val workoutLimit: WorkoutLimitChecker,
) : ViewModel() {
    val sessionId: Long = savedStateHandle.toRoute<WorkoutRoute>().sessionId

    init {
        // Max workout duration: arm the background check for this workout (again when the setting changes), and
        // check every 30 s while the screen is open. When it closes the workout the screen goes away by itself.
        viewModelScope.launch {
            settingsRepository.settings.map { it.maxWorkoutMin }.distinctUntilChanged().collect { workoutLimit.schedule() }
        }
        viewModelScope.launch {
            while (true) {
                workoutLimit.checkNow()
                delay(LIMIT_CHECK_MS)
            }
        }
    }

    private val focus = MutableStateFlow<Long?>(null)

    // Collapsed cards: UI-only, so kept in the saved state (rotation, process death), not in Room.
    private val collapsed = MutableStateFlow(savedStateHandle.get<LongArray>(KEY_COLLAPSED)?.toSet().orEmpty())
    private val _timer = MutableStateFlow<TimerUi?>(null)

    /** The open exercise timer (countdown / stopwatch sheet), or null. */
    val timer: StateFlow<TimerUi?> = _timer
    private val _keypad = MutableStateFlow<OpenKeypad?>(null)
    val keypad: StateFlow<OpenKeypad?> = _keypad
    private val snacks = Channel<Snack>(Channel.BUFFERED)

    // After a set is logged: the next set to log, so the screen can scroll to it.
    private val scrollRequests = MutableSharedFlow<Long>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val scrollToSet: Flow<Long> = scrollRequests
    val events: Flow<Snack> = snacks.receiveAsFlow()
    var createPurpose: CreatePurpose? = null

    private val plates: StateFlow<Pair<List<BarEntity>, List<PlateEntity>>> =
        combine(plateRepository.bars, plateRepository.plates, ::Pair).stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            emptyList<BarEntity>() to emptyList()
        )

    private val session = workouts.observeSession(sessionId)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    // Only the exercises in this session; "previous" values come from finished sessions, so they
    // are reloaded when the exercise set changes, not on every keypad write.
    private val exerciseIds = session
        .map { full -> full?.exercises?.map { it.sessionExercise.exerciseId }?.toSet().orEmpty() }
        .distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val exerciseMap = exerciseIds.flatMapLatest { ids -> exercises.observeInfos(ids) }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val lastPerformances = exerciseIds.mapLatest { ids -> exercises.lastPerformancesFor(ids, sessionId) }

    val state: StateFlow<WorkoutUiState> = combine(
        session,
        exerciseMap,
        lastPerformances,
        settingsRepository.settings,
        combine(restTimer.state, focus, collapsed, ::Triple),
    ) { full, infos, last, settings, (rest, focusId, folded) ->
        if (full == null || full.session.status != SessionStatus.IN_PROGRESS) {
            return@combine WorkoutUiState(gone = true, loading = false)
        }
        val cards = buildCards(full, infos, last, settings)
        val all = cards.flatMap { c -> c.sets.map { it.set } }
        val done = all.filter { it.isCompleted }
        val focusValid = focusId?.takeIf { id -> all.any { it.id == id && !it.isCompleted } }
        WorkoutUiState(
            session = full.session,
            cards = cards,
            settings = settings,
            volumeKg = done.filter { it.setType.isWorking }.sumOf { (it.weightKg ?: 0.0) * (it.reps ?: 0) },
            setsDone = done.size,
            rest = rest,
            focusSetId = focusValid ?: WorkoutFlow.firstIncomplete(cards.toFlow()),
            collapsed = folded.intersect(cards.map { it.se.id }.toSet()),
            loading = false,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), WorkoutUiState())

    private fun buildCards(
        full: SessionFull,
        infos: Map<Long, ExerciseInfo>,
        last: Map<Long, LastPerformance>,
        s: AppSettings,
    ): List<CardUi> {
        val ordered = full.exercises.sortedBy { it.sessionExercise.sortOrder }
        val groupLetters = ordered.mapNotNull { it.sessionExercise.supersetGroup }.distinct().withIndex().associate { (i, g) ->
            g to
                ('A' + i).toString()
        }
        return ordered.map { ex ->
            val info = infos[ex.sessionExercise.exerciseId]
            val lastSets = last[ex.sessionExercise.exerciseId]?.sets.orEmpty()
            val unit = info?.unit(s.unitWeight) ?: s.unitWeight
            var working = 0
            val rows = ex.sets.sortedBy { it.setIndex }.map { set ->
                val badge = if (set.setType == SetType.WORKING) (++working).toString() else set.setType.badge
                val prev = lastSets.firstOrNull { it.setIndex == set.setIndex }?.shownAs(info?.trackingType)
                SetRowUi(set, badge, prev?.let { SetFormat.compact(it, unit) }.orEmpty(), prev)
            }
            CardUi(
                se = ex.sessionExercise,
                info = info,
                sets = rows,
                restSec = restSecondsFor(ex.sessionExercise.restSec, info, s.defaultRestCompoundSec, s.defaultRestIsolationSec),
                supersetLabel = ex.sessionExercise.supersetGroup?.let { groupLetters[it] },
                unit = unit,
            )
        }
    }

    private fun List<CardUi>.toFlow(): List<FlowExercise> = map { c ->
        FlowExercise(
            c.se.id,
            c.se.supersetGroup,
            c.sets.map { FlowSet(it.set.id, it.set.isCompleted) },
            skipped =
                c.se.skipped || c.se.isSwappedOut
        )
    }

    // --- Sets ---

    fun toggleComplete(setId: Long) {
        val card = cardOf(setId) ?: return
        // Sets are logged in order: a ✓ on a later set only moves the focus to the set that's next.
        val tap = WorkoutFlow.resolveTap(card.flowSets(), setId, isToggle = true) ?: return
        if (tap.redirected) {
            focus.value = tap.setId
            val next = card.sets.firstOrNull { it.set.id == tap.setId }
            viewModelScope.launch { snacks.send(Snack("Log ${next?.let { setName(it) } ?: "the next set"} first")) }
            return
        }
        viewModelScope.launch {
            // A value typed just before the ✓ may still be in its debounce window: write it first so the
            // PR check below sees the real weight and reps.
            flushPendingWrites()
            val done = workouts.toggleComplete(setId)
            if (!done) {
                announced.remove(setId)
                return@launch
            }
            afterLogged(setId)
        }
    }

    /** Focus moves on, the rest timer starts (when the superset round is over) and new PRs are toasted. */
    private suspend fun afterLogged(setId: Long) {
        val cards = state.value.cards
        val current = cards.firstOrNull { c -> c.sets.any { it.set.id == setId } } ?: return
        val flow = cards.toFlow().map { fe -> fe.copy(sets = fe.sets.map { if (it.id == setId) it.copy(completed = true) else it }) }
        val decision = WorkoutFlow.afterComplete(flow, current.se.id, setId)
        focus.value = decision.nextSetId
        // The next set to log is never hidden: its card opens if it was collapsed (e.g. the other half of a superset).
        cards.firstOrNull { c -> c.sets.any { it.set.id == decision.nextSetId } }?.let { setCollapsed(collapsed.value - it.se.id) }
        decision.nextSetId?.let { scrollRequests.tryEmit(it) }
        val restStarted = decision.startRest && current.restSec > 0
        if (restStarted) restTimer.start(current.restSec, current.name)
        // One snackbar: the PR toast when the set is a record, else "Set logged"; both offer Undo.
        val row = current.sets.firstOrNull { it.set.id == setId }
        val text = freshPrText(current.name, setId) ?: "${row?.let { setName(it) }?.replaceFirstChar { it.uppercase() } ?: "Set"} logged"
        snacks.send(Snack(text, "Undo", short = true) { undoLog(setId, restStarted) })
    }

    /** Undo of a log: the set is open again, the rest it started is cancelled and the focus goes back to it. */
    private fun undoLog(setId: Long, restStarted: Boolean) {
        viewModelScope.launch {
            val stillDone = state.value.cards.any { c -> c.sets.any { it.set.id == setId && it.set.isCompleted } }
            if (!stillDone) return@launch
            workouts.toggleComplete(setId)
            announced.remove(setId)
            if (restStarted) restTimer.skip()
            focus.value = setId
        }
    }

    /** A quick tap on an open ✓: say how logging works now (at most every few seconds, so taps don't queue snackbars). */
    fun holdHint() {
        val now = System.currentTimeMillis()
        if (now - lastHoldHintAt < HINT_GAP_MS) return
        lastHoldHintAt = now
        val sec = state.value.settings.holdToLogSec
        viewModelScope.launch { snacks.send(Snack("Hold ✓ for $sec s to log, or tap Done on the keypad after the last value")) }
    }

    private var lastHoldHintAt = 0L

    /** PR kinds already announced per set, so editing a completed set only toasts what's new. */
    private val announced = HashMap<Long, Set<PrKind>>()

    /** F4.12: PR toast as soon as a completed set holds a record, whether it was just ticked or edited afterwards. */
    private suspend fun announcePrs(exerciseName: String, setId: Long) {
        freshPrText(exerciseName, setId)?.let { snacks.send(Snack(it)) }
    }

    /** The PR toast for records this set holds that weren't announced yet, or null. */
    private suspend fun freshPrText(exerciseName: String, setId: Long): String? {
        val kinds = progress.liveKinds(sessionId, setId)
        val fresh = kinds - announced[setId].orEmpty()
        announced[setId] = kinds.toSet()
        return if (fresh.isNotEmpty()) PrText.toast(exerciseName, fresh) else null
    }

    private fun cardOf(setId: Long): CardUi? = state.value.cards.firstOrNull { c -> c.sets.any { it.set.id == setId } }

    private fun CardUi.flowSets() = sets.map { FlowSet(it.set.id, it.set.isCompleted) }

    private fun setName(row: SetRowUi) = if (row.set.setType == SetType.WORKING) "set ${row.badge}" else row.set.setType.label.lowercase()

    /**
     * F4.11: warm-ups before the first working set: bar × 10, 40/60/80 % rounded down to plates (barbell)
     * or to the exercise increment.
     */
    fun addWarmups(seId: Long) {
        val card = state.value.cards.firstOrNull { it.se.id == seId } ?: return
        val unit = card.unit
        val firstWorking = card.sets.firstOrNull { it.set.setType.isWorking }?.set?.weightKg
        viewModelScope.launch {
            if (firstWorking == null || firstWorking <= 0) {
                snacks.send(Snack("Enter the working weight first"))
                return@launch
            }
            val working = Units.fromKg(firstWorking, unit)
            val (bars, plateList) = plates.value
            val equipment = card.info?.equipment ?: Equipment.OTHER
            val bar = bars.firstOrNull { it.nominalUnit == unit && it.isDefault } ?: bars.firstOrNull { it.nominalUnit == unit }
            val sets = if (equipment == Equipment.BARBELL && bar != null) {
                Warmups.generate(working, bar.weight) { w ->
                    val r = PlateRepository.calculate(w, bar, plateList, unit)
                    r.exact?.total ?: r.lower?.total ?: bar.weight
                }
            } else {
                Warmups.generate(working, null, Warmups.floorTo(Units.increment(card.info?.weightIncrementKg, equipment, unit)))
            }
            val added = workouts.addWarmups(seId, sets.map { Units.toKg(it.weight, unit) to it.reps })
            snacks.send(Snack(if (added == 0) "Too light for warm-ups" else "Added ${Fmt.count(added, "warm-up set")}"))
        }
    }

    fun focusSet(setId: Long) {
        focus.value = setId
    }

    fun addSet(seId: Long) {
        viewModelScope.launch { workouts.addSet(seId) }
    }

    fun deleteSet(setId: Long) {
        viewModelScope.launch {
            val deleted = workouts.deleteSet(setId) ?: return@launch
            snacks.send(Snack("Set deleted", "Undo") { viewModelScope.launch { workouts.restoreSet(deleted) } })
        }
    }

    fun setType(setId: Long, type: SetType) {
        viewModelScope.launch { workouts.updateSet(setId) { it.copy(setType = type) } }
    }

    /** F6.1 optional cardio extras (calories, heart rate, incline, level). */
    fun setCardioExtra(setId: Long, e: CardioExtra, value: Double?) {
        viewModelScope.launch { workouts.updateSet(setId) { it.withExtra(e, value) } }
    }

    fun setNotes(setId: Long, notes: String) {
        viewModelScope.launch { workouts.updateSet(setId) { it.copy(notes = notes.ifBlank { null }) } }
    }

    // --- Keypad (F4.2) ---

    fun openKeypad(tappedId: Long, mode: KeypadMode) {
        val st = state.value
        val card = st.cards.firstOrNull { c -> c.sets.any { it.set.id == tappedId } } ?: return
        // Strict order: a tap on a set after the next one opens the next one instead.
        val setId = WorkoutFlow.resolveTap(card.flowSets(), tappedId, isToggle = false)?.setId ?: tappedId
        val idx = card.sets.indexOfFirst { it.set.id == setId }
        val row = card.sets[idx]
        val prevRow = card.sets.getOrNull(idx - 1)?.set
        val unit = card.unit
        val dist = st.settings.unitDistance
        val equipment = card.info?.equipment ?: Equipment.OTHER
        val t = card.tracking
        val request = when (mode) {
            KeypadMode.WEIGHT -> KeypadRequest(
                title = "${card.name} · Set ${row.badge} · weight",
                mode = mode,
                initial = Units.formatWeight(row.set.weightKg, unit),
                increment = Units.increment(card.info?.weightIncrementKg, equipment, unit),
                unitLabel = unit.label,
                sameAsPrevious = (prevRow?.weightKg ?: row.previousSet?.weightKg)?.let { Units.formatWeight(it, unit) },
                hasNext = t.usesReps,
                showPlates = equipment == Equipment.BARBELL,
            )
            KeypadMode.REPS -> KeypadRequest(
                title = "${card.name} · Set ${row.badge} · reps",
                mode = mode,
                initial = row.set.reps?.toString().orEmpty(),
                sameAsPrevious = (prevRow?.reps ?: row.previousSet?.reps)?.toString(),
            )
            KeypadMode.WEIGHT_LEFT, KeypadMode.WEIGHT_RIGHT -> sideWeightRequest(card, row, prevRow, mode == KeypadMode.WEIGHT_LEFT)
            KeypadMode.REPS_LEFT -> KeypadRequest(
                title = "${card.name} · Set ${row.badge} · reps left",
                mode = mode,
                initial = sideReps(card, row.set, left = true),
                sameAsPrevious = (prevRow?.repsLeft ?: row.previousSet?.repsLeft ?: row.previousSet?.reps)?.toString(),
                hasNext = true,
            )
            KeypadMode.REPS_RIGHT -> KeypadRequest(
                title = "${card.name} · Set ${row.badge} · reps right",
                mode = mode,
                initial = sideReps(card, row.set, left = false),
                sameAsPrevious = (row.set.repsLeft ?: prevRow?.repsRight ?: row.previousSet?.repsRight)?.toString(),
            )
            KeypadMode.RPE -> KeypadRequest(
                title = "${card.name} · Set ${row.badge} · RPE (optional)",
                mode = mode,
                initial = row.set.rpe?.let {
                    Units.formatNumber(it)
                }.orEmpty()
            )
            KeypadMode.DURATION -> KeypadRequest(
                title = "${card.name} · Set ${row.badge} · time (m:ss)",
                mode = mode,
                initial = KeypadLogic.secondsToDigits(row.set.durationSec ?: 0),
                increment = 15.0,
                sameAsPrevious = (prevRow?.durationSec ?: row.previousSet?.durationSec)?.let { KeypadLogic.secondsToDigits(it) },
            )
            KeypadMode.DURATION_LEFT -> sideTimeRequest(card, row, prevRow, BodySide.LEFT)
            KeypadMode.DURATION_RIGHT -> sideTimeRequest(card, row, prevRow, BodySide.RIGHT)
            KeypadMode.DISTANCE -> KeypadRequest(
                title = "${card.name} · Set ${row.badge} · distance",
                mode = mode,
                initial = Units.formatDistance(row.set.distanceM, dist),
                increment = 0.1,
                unitLabel = dist.label,
                hasNext = t.usesDuration,
            )
        }
        focus.value = setId
        _keypad.value = OpenKeypad(KeypadTarget(setId, mode), request)
    }

    /** One side's reps as the keypad starts: two-line sets show the set's reps until a side is typed. */
    private fun sideReps(card: CardUi, s: SetLogEntity, left: Boolean): String {
        val side = if (left) s.repsLeft else s.repsRight
        return (if (card.sideWeights) side ?: s.reps else side)?.toString().orEmpty()
    }

    /** Keypad for one side's weight of a set logged per side (Dec 2026). */
    private fun sideWeightRequest(card: CardUi, row: SetRowUi, prevRow: SetLogEntity?, leftSide: Boolean): KeypadRequest {
        val unit = card.unit
        fun sideOf(w: Double?, l: Double?, r: Double?) = (if (leftSide) l else r) ?: w
        return KeypadRequest(
            title = "${card.name} · Set ${row.badge} · weight ${if (leftSide) "left" else "right"}",
            mode = if (leftSide) KeypadMode.WEIGHT_LEFT else KeypadMode.WEIGHT_RIGHT,
            initial = Units.formatWeight(sideOf(row.set.weightKg, row.set.weightLeftKg, row.set.weightRightKg), unit),
            increment = Units.increment(card.info?.weightIncrementKg, card.info?.equipment ?: Equipment.OTHER, unit),
            unitLabel = unit.label,
            sameAsPrevious = (
                prevRow?.let { sideOf(it.weightKg, it.weightLeftKg, it.weightRightKg) }
                    ?: row.previousSet?.let { sideOf(it.weightKg, it.weightLeftKg, it.weightRightKg) }
                )?.let { Units.formatWeight(it, unit) },
            hasNext = true,
        )
    }

    /** Keypad for one side's time (side plank). "Same as previous" on the right is the left's time. */
    private fun sideTimeRequest(card: CardUi, row: SetRowUi, prevRow: SetLogEntity?, side: BodySide): KeypadRequest {
        val before = prevRow?.sideTimes()?.of(side) ?: row.previousSet?.let { p ->
            SideTimes.shown(p.durationLeftSec, p.durationRightSec, p.durationSec).of(side)
        }
        return KeypadRequest(
            title = "${card.name} · Set ${row.badge} · time ${side.label} (m:ss)",
            mode = if (side == BodySide.LEFT) KeypadMode.DURATION_LEFT else KeypadMode.DURATION_RIGHT,
            initial = KeypadLogic.secondsToDigits(row.set.sideTimes().of(side) ?: 0),
            increment = 15.0,
            sameAsPrevious = ((if (side == BodySide.RIGHT) row.set.durationLeftSec else null) ?: before)
                ?.let { KeypadLogic.secondsToDigits(it) },
            hasNext = side == BodySide.LEFT,
        )
    }

    private class PendingWrite(val write: suspend () -> Unit) {
        var job: Job? = null
    }

    private val pending = HashMap<KeypadTarget, PendingWrite>()

    /** What the keypad shows now, per field typed in since it opened. */
    private val lastText = HashMap<KeypadTarget, String>()

    /** Sets whose weight or reps were edited while the keypad was open (set id → exercise name). */
    private val editedSets = LinkedHashMap<Long, String>()

    /** Debounced (250 ms) write of the keypad text ("persist every edit, debounced ≤ 300 ms"). */
    fun onKeypadChange(text: String) {
        val target = _keypad.value?.target ?: return
        val card = cardOf(target.setId)
        val s = state.value.settings.let { if (card != null) it.copy(unitWeight = card.unit) else it }
        // Raising the weight or reps of a set that's already ticked can make it a PR. Checked when the keypad
        // closes: a snackbar would be hidden under the sheet, and half-typed values aren't worth a toast.
        if (card != null && target.mode in PR_MODES) {
            editedSets[target.setId] = card.name
        }
        lastText[target] = text
        if (text.isNotBlank() && target.mode == KeypadMode.DURATION_LEFT) sidesDone += target.setId to BodySide.LEFT
        if (text.isNotBlank() && target.mode == KeypadMode.DURATION_RIGHT) sidesDone += target.setId to BodySide.RIGHT
        val entry = PendingWrite { workouts.updateSet(target.setId) { applyText(it, target.mode, text, s) } }
        pending[target]?.job?.cancel()
        pending[target] = entry
        entry.job = viewModelScope.launch {
            delay(DEBOUNCE_MS)
            entry.write()
            pending.remove(target, entry)
        }
    }

    /** Writes every keypad edit still waiting for its debounce, now. The writes are idempotent. */
    private suspend fun flushPendingWrites() {
        val all = pending.values.toList()
        pending.clear()
        all.forEach {
            it.job?.cancel()
            it.write()
        }
    }

    fun keypadNext() {
        val target = _keypad.value?.target ?: return
        when (target.mode) {
            KeypadMode.WEIGHT -> openKeypad(
                target.setId,
                if (cardOf(target.setId)?.perSide ==
                    true
                ) {
                    KeypadMode.REPS_LEFT
                } else {
                    KeypadMode.REPS
                }
            )
            KeypadMode.WEIGHT_LEFT -> openKeypad(target.setId, KeypadMode.REPS_LEFT)
            KeypadMode.REPS_LEFT -> openKeypad(
                target.setId,
                if (cardOf(target.setId)?.sideWeights == true) KeypadMode.WEIGHT_RIGHT else KeypadMode.REPS_RIGHT,
            )
            KeypadMode.WEIGHT_RIGHT -> openKeypad(target.setId, KeypadMode.REPS_RIGHT)
            KeypadMode.DISTANCE -> openKeypad(target.setId, KeypadMode.DURATION)
            KeypadMode.DURATION_LEFT -> openKeypad(target.setId, KeypadMode.DURATION_RIGHT)
            else -> closeKeypad()
        }
    }

    /** Swipe-away or back: values are kept (they're written as you type), the set is not logged. */
    fun closeKeypad() = closeKeypad(logSetId = null)

    /**
     * The keypad's Done button. On the set's last value (reps, right-side reps or time) it also logs the
     * set, as the ✓ would, so the rest timer starts without a second tap. A blank value only closes.
     */
    fun keypadDone() {
        val open = _keypad.value ?: return
        val target = open.target
        val card = cardOf(target.setId)
        val row = card?.sets?.firstOrNull { it.set.id == target.setId }
        val text = lastText[target] ?: open.request.initial
        val log = card != null && row != null && !row.set.isCompleted && target.mode == lastMode(card.tracking, card.logsSides) &&
            text.isNotBlank() && WorkoutFlow.resolveTap(card.flowSets(), target.setId, isToggle = true)?.redirected == false
        closeKeypad(logSetId = target.setId.takeIf { log })
    }

    private fun closeKeypad(logSetId: Long?) {
        _keypad.value = null
        lastText.clear()
        val edited = editedSets.toMap()
        editedSets.clear()
        viewModelScope.launch {
            // One coroutine: the typed value is written before the set is marked done, so PRs see it.
            flushPendingWrites()
            if (logSetId != null && workouts.toggleComplete(logSetId)) afterLogged(logSetId)
            edited.forEach { (setId, name) -> announcePrs(name, setId) }
        }
    }

    fun plateText(displayWeight: Double?): String? {
        val (bars, plateList) = plates.value
        val setId = _keypad.value?.target?.setId
        val unit = state.value.cards.firstOrNull { c -> c.sets.any { it.set.id == setId } }?.unit ?: state.value.settings.unitWeight
        return PlateText.inline(displayWeight, bars, plateList, unit)
    }

    // --- Exercise cards (F4.6, F5) ---

    fun addExercises(ids: List<Long>) {
        viewModelScope.launch { workouts.addExercises(sessionId, ids) }
    }

    // --- Exercise timer (Dec 2026): countdown / stopwatch for timed sets, plain stopwatch for any exercise ---

    /** Sides timed or typed since the screen opened: tells whether the timer should offer the other side next. */
    private val sidesDone = HashSet<Pair<Long, BodySide>>()

    /**
     * Timer for a timed set: a countdown to its time (else last time's, else 1:00), and a stopwatch. With a [side], it times
     * that side of a set logged left and right, then offers the other one.
     */
    fun openTimer(setId: Long, side: BodySide? = null, mode: ClockMode = ClockMode.COUNTDOWN) {
        val card = cardOf(setId) ?: return
        val row = card.sets.firstOrNull { it.set.id == setId } ?: return
        val own = if (side == null) row.set.durationSec else row.set.sideTimes().of(side)
        val target = own ?: row.previousSet?.durationSec ?: ExerciseClock.DEFAULT_TARGET_SEC
        _timer.value = TimerUi(
            setId,
            listOfNotNull(card.name, setName(row), side?.label).joinToString(" · "),
            ExerciseClock(mode, target),
            side,
            side?.other?.takeIf { setId to it !in sidesDone },
        )
    }

    /**
     * Card ⋮ "Log left/right separately": weight and reps, or the time, per side from now on, for this exercise (Dec 2026).
     * Off again: open sets drop the prefilled side times, which the single time cell wouldn't show.
     */
    fun setLogSides(card: CardUi, on: Boolean) {
        viewModelScope.launch {
            exercises.setUnilateral(card.se.exerciseId, on)
            if (!on) {
                card.sets.filter { !it.set.isCompleted && (it.set.durationLeftSec != null || it.set.durationRightSec != null) }
                    .forEach { row -> workouts.updateSet(row.set.id) { it.copy(durationLeftSec = null, durationRightSec = null) } }
            }
        }
    }

    /** A plain stopwatch from a card's ⋮ menu: nothing is written to the sets. */
    fun openStopwatch(seId: Long) {
        val card = state.value.cards.firstOrNull { it.se.id == seId } ?: return
        _timer.value = TimerUi(null, card.name, ExerciseClock(ClockMode.STOPWATCH))
    }

    private fun updateClock(f: (ExerciseClock) -> ExerciseClock) {
        _timer.value = _timer.value?.let { it.copy(clock = f(it.clock)) }
    }

    fun timerMode(mode: ClockMode) = updateClock { if (it.totalMs(now()) == 0L) it.copy(mode = mode) else it }

    fun timerTarget(deltaSec: Int) = updateClock { it.withTarget(it.targetSec + deltaSec) }

    fun timerStart() = updateClock { it.start(now()) }

    fun timerPause() = updateClock { it.pause(now()) }

    fun timerReset() = updateClock { it.reset() }

    fun closeTimer() {
        _timer.value = null
    }

    /**
     * Writes the timed result into the set; with [log], also logs it like the ✓ (rest timer, focus, PRs). When the other
     * side is still to do, [log] opens its timer instead, in the same mode.
     */
    fun timerSave(log: Boolean) {
        val t = _timer.value ?: return
        val setId = t.setId ?: return closeTimer()
        val sec = t.clock.resultSec(now())
        _timer.value = null
        if (sec <= 0) return
        viewModelScope.launch {
            flushPendingWrites()
            workouts.updateSet(setId) { withTime(it, t.side, sec) }
            t.side?.let { sidesDone += setId to it }
            if (log && t.next != null) return@launch openTimer(setId, t.next, t.clock.mode)
            val done = state.value.cards.any { c -> c.sets.any { it.set.id == setId && it.set.isCompleted } }
            if (log && !done) toggleComplete(setId)
        }
    }

    private fun now() = System.currentTimeMillis()

    // --- Expand / collapse ---

    fun toggleCollapsed(seId: Long) = setCollapsed(if (seId in collapsed.value) collapsed.value - seId else collapsed.value + seId)

    fun expand(seId: Long) = setCollapsed(collapsed.value - seId)

    fun collapseAll() = setCollapsed(state.value.cards.map { it.se.id }.toSet())

    fun expandAll() = setCollapsed(emptySet())

    private fun setCollapsed(ids: Set<Long>) {
        collapsed.value = ids
        savedStateHandle[KEY_COLLAPSED] = ids.toLongArray()
    }

    fun linkSuperset(seId: Long, delta: Int) {
        viewModelScope.launch { workouts.linkSuperset(seId, delta) }
    }

    fun unlinkSuperset(seId: Long) {
        viewModelScope.launch { workouts.unlinkSuperset(seId) }
    }

    /** Rest after this exercise's sets in this workout only: seconds, 0 = off, null = the exercise's default. */
    fun setRest(seId: Long, sec: Int?) {
        viewModelScope.launch { workouts.updateExercise(seId) { it.copy(restSec = sec) } }
    }

    /** The rest an exercise gets without a workout override (exercise default, else compound/isolation default). */
    fun defaultRestSec(card: CardUi): Int = state.value.settings.let {
        restSecondsFor(null, card.info, it.defaultRestCompoundSec, it.defaultRestIsolationSec)
    }

    fun reorderExercises(orderedSeIds: List<Long>) {
        viewModelScope.launch { workouts.reorderExercises(sessionId, orderedSeIds) }
    }

    fun toggleSkip(seId: Long) {
        viewModelScope.launch { workouts.updateExercise(seId) { it.copy(skipped = !it.skipped) } }
    }

    /** The exercise's permanent note: every workout shows it, not just this one. */
    fun setPermanentNote(exerciseId: Long, notes: String) {
        viewModelScope.launch { exercises.setNotes(exerciseId, notes) }
    }

    fun setExerciseNotes(seId: Long, notes: String) {
        viewModelScope.launch { workouts.updateExercise(seId) { it.copy(notes = notes.ifBlank { null }) } }
    }

    fun removeExercise(seId: Long) {
        viewModelScope.launch {
            val removed = workouts.removeExercise(seId) ?: return@launch
            snacks.send(Snack("Exercise removed", "Undo") { viewModelScope.launch { workouts.restoreExercise(removed) } })
        }
    }

    /** F5.3–F5.5: swap, then offer "Always use in routine". */
    fun swap(seId: Long, newExerciseId: Long) {
        viewModelScope.launch {
            val outcome = workouts.swap(seId, newExerciseId) ?: return@launch
            val name = exercises.getInfo(newExerciseId)?.name ?: "new exercise"
            val slot = outcome.routineExerciseId
            if (slot != null) {
                snacks.send(
                    Snack("Swapped to $name for this workout", "Always use in routine") {
                        viewModelScope.launch {
                            workouts.applySwapToRoutine(slot, newExerciseId)
                            snacks.send(Snack("Routine updated"))
                        }
                    }
                )
            } else {
                snacks.send(Snack("Swapped to $name"))
            }
        }
    }

    fun onExerciseCreated(id: Long) {
        when (val p = createPurpose) {
            is CreatePurpose.Swap -> swap(p.seId, id)
            else -> addExercises(listOf(id))
        }
        createPurpose = null
    }

    fun history(exerciseId: Long): Flow<List<ExerciseHistoryRow>> = exercises.history(exerciseId)

    // --- Rest timer (F4.4) ---

    fun restAdd(sec: Int) = restTimer.add(sec)

    fun restSkip() = restTimer.skip()

    fun discard(onDone: () -> Unit) {
        viewModelScope.launch {
            restTimer.skip()
            workouts.discard(sessionId)
            onDone()
        }
    }

    companion object {
        private const val LIMIT_CHECK_MS = 30_000L

        /** One line under a collapsed card: "Skipped", "3/3 sets done", "1/3 sets done · next 95 × 7". */
        fun collapsedSummary(card: CardUi): String {
            val total = card.sets.size
            val done = card.sets.count { it.set.isCompleted }
            val next = card.sets.firstOrNull { !it.set.isCompleted }?.set
            val nextText = next?.let { s ->
                SetFormat.compact(s.toPastSet().shownAs(card.tracking), card.unit)
            }.orEmpty()
            return when {
                card.se.skipped -> "Skipped"
                total == 0 -> "No sets"
                next == null -> "✓ ${Fmt.count(done, "set")} done"
                nextText.isEmpty() -> "$done/$total sets done"
                else -> "$done/$total sets done · next $nextText"
            }
        }

        /** The field whose Done logs the set: the last one the Next chain reaches for this exercise. */
        fun lastMode(t: TrackingType, perSide: Boolean): KeypadMode = when {
            perSide && t.usesReps -> KeypadMode.REPS_RIGHT
            t.usesReps -> KeypadMode.REPS
            perSide && t == TrackingType.DURATION -> KeypadMode.DURATION_RIGHT
            t.usesDuration -> KeypadMode.DURATION
            t.usesDistance -> KeypadMode.DISTANCE
            else -> KeypadMode.WEIGHT
        }

        private val PR_MODES = setOf(
            KeypadMode.WEIGHT,
            KeypadMode.REPS,
            KeypadMode.REPS_LEFT,
            KeypadMode.REPS_RIGHT,
            KeypadMode.WEIGHT_LEFT,
            KeypadMode.WEIGHT_RIGHT,
        )

        const val DEBOUNCE_MS = 250L
        private const val KEY_COLLAPSED = "collapsedCards"
        private const val HINT_GAP_MS = 4_000L

        /** Per-side sets count the weaker side (PRs, volume, progression stay conservative). */
        private fun lower(a: Int?, b: Int?): Int? = listOfNotNull(a, b).minOrNull()

        private fun kgOf(text: String, settings: AppSettings) = text.toDoubleOrNull()?.let { Units.toKg(it, settings.unitWeight) }

        private fun SetLogEntity.sideTimes() = SideTimes.shown(durationLeftSec, durationRightSec, durationSec)

        /** [side] null = one time for the whole set, which then has no sides any more. */
        fun withTime(s: SetLogEntity, side: BodySide?, sec: Int?): SetLogEntity {
            if (side == null) return s.copy(durationSec = sec, durationLeftSec = null, durationRightSec = null, hint = null)
            val t = s.sideTimes().with(side, sec)
            return s.copy(durationSec = t.single, durationLeftSec = t.left, durationRightSec = t.right, hint = null)
        }

        private fun secondsOf(text: String) = KeypadLogic.digitsToSeconds(text)?.takeIf { it > 0 }

        private fun SetLogEntity.hasSideWeights() = weightLeftKg != null || weightRightKg != null

        /**
         * An edit of one side of a set logged with a weight per side: the other side is first made concrete from
         * what it showed (the set's single values), then the set's weight and reps become the weaker side ([Sides]).
         */
        private fun sided(s: SetLogEntity, edit: (SetLogEntity) -> SetLogEntity): SetLogEntity {
            val base = s.copy(
                weightLeftKg = s.weightLeftKg ?: s.weightKg,
                weightRightKg = s.weightRightKg ?: s.weightKg,
                repsLeft = s.repsLeft ?: s.reps,
                repsRight = s.repsRight ?: s.reps,
            )
            val e = edit(base)
            val weaker = Sides.summary(Side(e.weightLeftKg, e.repsLeft), Side(e.weightRightKg, e.repsRight))
            return e.copy(weightKg = weaker.weightKg, reps = weaker.reps, hint = null)
        }

        fun applyText(s: SetLogEntity, mode: KeypadMode, text: String, settings: AppSettings): SetLogEntity = when (mode) {
            KeypadMode.WEIGHT -> s.copy(weightKg = text.toDoubleOrNull()?.let { Units.toKg(it, settings.unitWeight) }, hint = null)
            KeypadMode.REPS -> s.copy(reps = text.toIntOrNull(), hint = null)
            KeypadMode.WEIGHT_LEFT -> sided(s) { it.copy(weightLeftKg = kgOf(text, settings)) }
            KeypadMode.WEIGHT_RIGHT -> sided(s) { it.copy(weightRightKg = kgOf(text, settings)) }
            KeypadMode.REPS_LEFT -> if (s.hasSideWeights()) {
                sided(s) { it.copy(repsLeft = text.toIntOrNull()) }
            } else {
                text.toIntOrNull().let { l -> s.copy(repsLeft = l, reps = lower(l, s.repsRight), hint = null) }
            }
            KeypadMode.REPS_RIGHT -> if (s.hasSideWeights()) {
                sided(s) { it.copy(repsRight = text.toIntOrNull()) }
            } else {
                text.toIntOrNull().let { r -> s.copy(repsRight = r, reps = lower(s.repsLeft, r), hint = null) }
            }
            KeypadMode.RPE -> s.copy(rpe = text.toDoubleOrNull()?.coerceIn(1.0, 10.0))
            KeypadMode.DURATION -> withTime(s, null, secondsOf(text))
            KeypadMode.DURATION_LEFT -> withTime(s, BodySide.LEFT, secondsOf(text))
            KeypadMode.DURATION_RIGHT -> withTime(s, BodySide.RIGHT, secondsOf(text))
            KeypadMode.DISTANCE -> s.copy(distanceM = text.toDoubleOrNull()?.let { Units.toMeters(it, settings.unitDistance) })
        }
    }
}

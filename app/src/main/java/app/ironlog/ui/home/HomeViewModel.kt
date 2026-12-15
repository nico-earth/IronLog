package app.ironlog.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.BodyMetricEntity
import app.ironlog.data.db.GpsActivityEntity
import app.ironlog.data.db.SessionEntity
import app.ironlog.data.db.SessionSummaryRow
import app.ironlog.data.repo.BodyRepository
import app.ironlog.data.repo.NextDay
import app.ironlog.data.repo.ProgramRepository
import app.ironlog.data.repo.RoutineRepository
import app.ironlog.data.repo.RunRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.WorkoutRepository
import app.ironlog.data.seed.SeedRepository
import app.ironlog.domain.model.AppSettings
import app.ironlog.domain.model.BodyMetricType
import app.ironlog.domain.model.DistanceUnit
import app.ironlog.domain.model.WeightUnit
import app.ironlog.service.LiveRun
import app.ironlog.service.RunController
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RoutineCard(val id: Long, val name: String, val exerciseCount: Int, val lastPerformedAt: Long?)

/** [sessions] counts gym and cardio sessions plus GPS activities; [distanceM] = runs + cardio machine distance. */
data class WeekStats(val sessions: Int, val sets: Int, val volumeKg: Double, val distanceM: Double = 0.0)

data class HomeUiState(
    val settings: AppSettings = AppSettings(),
    val inProgress: SessionEntity? = null,
    val next: NextDay? = null,
    val nextRoutineName: String? = null,
    val routines: List<RoutineCard> = emptyList(),
    val week: WeekStats = WeekStats(0, 0, 0.0),
    /** Latest body weight entry (F10.1 quick entry). */
    val latestWeight: BodyMetricEntity? = null,
    val run: LiveRun? = null,
    val loading: Boolean = true,
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val workouts: WorkoutRepository,
    private val programs: ProgramRepository,
    routines: RoutineRepository,
    private val body: BodyRepository,
    runRepo: RunRepository,
    runController: RunController,
) : ViewModel() {

    private val settingsAndWeight = combine(settings.settings, body.latestWeight) { s, w -> s to w }
    private val activity = combine(workouts.observeHistory(), runRepo.finished, runController.state) { h, r, live -> Triple(h, r, live) }

    val state: StateFlow<HomeUiState> = combine(
        settingsAndWeight,
        workouts.inProgress,
        programs.nextDay,
        routines.routinesFull,
        activity,
    ) { (s, weight), inProgress, next, routineList, (history, runs, live) ->
        val cards = routineList.map { RoutineCard(it.routine.id, it.routine.name, it.exercises.size, it.routine.lastPerformedAt) }
        HomeUiState(
            settings = s,
            inProgress = inProgress,
            next = next,
            nextRoutineName = next?.day?.routineId?.let { id -> cards.firstOrNull { it.id == id }?.name },
            routines = cards,
            week = weekStats(history, s.firstDayOfWeek, runs = runs),
            latestWeight = weight,
            run = live,
            loading = false,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    fun start(routineId: Long?, programDayId: Long?, onStarted: (Long) -> Unit) {
        viewModelScope.launch { onStarted(workouts.start(routineId, programDayId)) }
    }

    /** [kg] canonical. */
    fun logWeight(kg: Double) {
        viewModelScope.launch { body.add(BodyMetricType.WEIGHT, kg) }
    }

    fun setBodyUnit(u: WeightUnit) {
        viewModelScope.launch { settings.setUnitBodyWeight(u) }
    }

    fun advance(programId: Long) {
        viewModelScope.launch { programs.advance(programId) }
    }

    fun pickDay(programId: Long, index: Int) {
        viewModelScope.launch { programs.pickDay(programId, index) }
    }

    companion object {
        fun weekStats(
            history: List<SessionSummaryRow>,
            firstDay: DayOfWeek,
            today: LocalDate = LocalDate.now(),
            runs: List<GpsActivityEntity> = emptyList(),
        ): WeekStats {
            val start = today.with(
                TemporalAdjusters.previousOrSame(firstDay)
            ).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val week = history.filter { it.startedAt >= start }
            val weekRuns = runs.filter { it.startedAt >= start }
            return WeekStats(
                sessions = week.size + weekRuns.size,
                sets = week.sumOf { it.setCount },
                volumeKg = week.sumOf { it.volumeKg ?: 0.0 },
                distanceM = week.sumOf { it.distanceM ?: 0.0 } + weekRuns.sumOf { it.distanceM },
            )
        }
    }
}

data class OnboardingState(val weight: WeightUnit = WeightUnit.LB, val distance: DistanceUnit = DistanceUnit.KM, val busy: Boolean = false)

/** First launch (SPEC §7): units (lb/km preselected) and starter program vs build my own. */
@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val seed: SeedRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(OnboardingState())
    val state: StateFlow<OnboardingState> = _state.asStateFlow()

    fun setWeight(u: WeightUnit) = _state.update { it.copy(weight = u) }

    fun setDistance(u: DistanceUnit) = _state.update { it.copy(distance = u) }

    fun finish(useStarterProgram: Boolean, onDone: () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            seed.ensureSeeded()
            settings.setUnitWeight(_state.value.weight)
            settings.setUnitDistance(_state.value.distance)
            if (useStarterProgram) seed.createStarterProgram()
            settings.setOnboardingDone(true)
            onDone()
        }
    }
}

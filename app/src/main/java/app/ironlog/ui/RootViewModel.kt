package app.ironlog.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.LaunchRequests
import app.ironlog.data.db.GpsActivityEntity
import app.ironlog.data.repo.ExercisePhotoRepository
import app.ironlog.data.repo.ExerciseRepository
import app.ironlog.data.repo.QuickStart
import app.ironlog.data.repo.QuickTarget
import app.ironlog.data.repo.RunRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.WorkoutRepository
import app.ironlog.domain.model.AppSettings
import app.ironlog.service.LiveRun
import app.ironlog.service.RestTimerController
import app.ironlog.service.RestTimerState
import app.ironlog.service.RunController
import app.ironlog.service.WorkoutLimitChecker
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The "Workout in progress" mini-bar content (SPEC §7). */
data class ActiveWorkout(val sessionId: Long, val name: String, val startedAt: Long, val currentExercise: String?)

data class RootState(
    /** null until DataStore has loaded (avoids flashing onboarding). */
    val settings: AppSettings? = null,
    val active: ActiveWorkout? = null,
    val rest: RestTimerState? = null,
    val run: LiveRun? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class RootViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val workouts: WorkoutRepository,
    exercises: ExerciseRepository,
    restTimer: RestTimerController,
    private val runs: RunController,
    private val runRepo: RunRepository,
    val launchRequests: LaunchRequests,
    photos: ExercisePhotoRepository,
    private val quickStart: QuickStart,
    private val workoutLimit: WorkoutLimitChecker,
) : ViewModel() {
    init {
        // Photos removed without Undo on a previous visit: delete their files now.
        viewModelScope.launch { photos.pruneOrphans() }
    }

    private val active = workouts.inProgress.flatMapLatest { s ->
        if (s == null) {
            flowOf(null)
        } else {
            workouts.observeSession(s.id).map { full ->
                val current = full?.exercises
                    ?.filterNot { it.sessionExercise.isSwappedOut || it.sessionExercise.skipped }
                    ?.sortedBy { it.sessionExercise.sortOrder }
                    ?.firstOrNull { ex -> ex.sets.any { !it.isCompleted } }
                ActiveWorkout(s.id, s.name, s.startedAt, current?.let { exercises.getInfo(it.sessionExercise.exerciseId)?.name })
            }
        }
    }

    val state: StateFlow<RootState> = combine(settingsRepository.settings, active, restTimer.state, runs.state) { s, a, r, run ->
        RootState(s, a, r, run)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RootState())

    /** The open workout to resume at launch, after closing it if it passed the max duration (Dec 2026). */
    suspend fun inProgressId(): Long? {
        workoutLimit.checkNow()
        workoutLimit.schedule()
        return workouts.getInProgress()?.id
    }

    /** The one-time health and safety notice was read: never shown at launch again. */
    fun acceptHealthNotice() {
        viewModelScope.launch { settingsRepository.setHealthNoticeAccepted(true) }
    }

    /** Home widget's Start (M5): starts the next routine if needed and says where to go. */
    suspend fun quickStart(): QuickTarget = quickStart.go()

    /** F7.9: a RECORDING/PAUSED run in the DB with no live controller means the process died mid-run. */
    suspend fun interruptedRun(): GpsActivityEntity? = if (runs.state.value == null) runRepo.unfinished() else null

    /** Returns true when the run is live again (location permission may have been revoked meanwhile). */
    suspend fun resumeInterrupted(id: Long): Boolean = runs.resumeInterrupted(id)

    suspend fun finishInterrupted(id: Long): Long? = runs.finishInterrupted(id)

    suspend fun discardInterrupted(id: Long) = runs.discardInterrupted(id)
}

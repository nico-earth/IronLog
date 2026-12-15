package app.ironlog.ui.widget

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import app.ironlog.data.repo.ProgramRepository
import app.ironlog.data.repo.QuickStart
import app.ironlog.data.repo.RunRepository
import app.ironlog.data.repo.WorkoutRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce

/**
 * Keeps the home widget in line with the data while the app process lives: the next day changes when a workout
 * is finished or a day skipped, Resume appears while a workout or run is in progress. Room re-emits these
 * flows on every relevant write, so no repository needs to know about the widget.
 */
@Singleton
class WidgetRefresher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val quickStart: QuickStart,
    private val programs: ProgramRepository,
    private val workouts: WorkoutRepository,
    private val runs: RunRepository,
) {
    @OptIn(FlowPreview::class)
    suspend fun run() {
        combine(programs.nextDay, workouts.inProgress, runs.unfinishedFlow) { _, _, _ -> }
            .debounce(DEBOUNCE_MS)
            .collect { if (NextWorkoutWidget.ids(context).isNotEmpty()) NextWorkoutWidget.push(context, quickStart.info()) }
    }

    private companion object {
        const val DEBOUNCE_MS = 500L
    }
}

package app.ironlog.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.ironlog.R
import app.ironlog.data.db.GpsActivityEntity
import app.ironlog.data.repo.BurnRef
import app.ironlog.data.repo.QuickTarget
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.DistanceUnit
import app.ironlog.service.LiveRun
import app.ironlog.service.RestTimerState
import app.ironlog.service.RunStatus
import app.ironlog.ui.body.BodyScreen
import app.ironlog.ui.body.CaliperScreen
import app.ironlog.ui.cardio.CardioEntryScreen
import app.ironlog.ui.components.ConfirmDialog
import app.ironlog.ui.components.FitText
import app.ironlog.ui.food.FoodDetailScreen
import app.ironlog.ui.food.FoodImportScreen
import app.ironlog.ui.food.FoodNav
import app.ironlog.ui.food.FoodPicker
import app.ironlog.ui.food.FoodScreen
import app.ironlog.ui.food.MealSlotsScreen
import app.ironlog.ui.food.NutritionScreen
import app.ironlog.ui.food.PhotoEstimateScreen
import app.ironlog.ui.food.PickerTarget
import app.ironlog.ui.food.RecipeEditorScreen
import app.ironlog.ui.food.TargetsScreen
import app.ironlog.ui.food.TemplateEditorScreen
import app.ironlog.ui.food.TemplatesScreen
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.history.HistoryScreen
import app.ironlog.ui.history.SessionDetailScreen
import app.ironlog.ui.home.HomeScreen
import app.ironlog.ui.home.OnboardingScreen
import app.ironlog.ui.importer.JefitImportScreen
import app.ironlog.ui.library.ExerciseDetailScreen
import app.ironlog.ui.library.ExerciseEditorScreen
import app.ironlog.ui.library.LibraryScreen
import app.ironlog.ui.nav.AdidasImportRoute
import app.ironlog.ui.nav.AiReviewSettingsRoute
import app.ironlog.ui.nav.BackupRoute
import app.ironlog.ui.nav.BodyRoute
import app.ironlog.ui.nav.CREATED_EXERCISE_KEY
import app.ironlog.ui.nav.CaliperRoute
import app.ironlog.ui.nav.CardioEntryRoute
import app.ironlog.ui.nav.ExerciseDetailRoute
import app.ironlog.ui.nav.ExerciseEditorRoute
import app.ironlog.ui.nav.FinishRoute
import app.ironlog.ui.nav.FoodDetailRoute
import app.ironlog.ui.nav.FoodImportRoute
import app.ironlog.ui.nav.FoodPickerRoute
import app.ironlog.ui.nav.FoodRoute
import app.ironlog.ui.nav.GpsDiagnosticsRoute
import app.ironlog.ui.nav.HealthConnectRoute
import app.ironlog.ui.nav.HealthNoticeRoute
import app.ironlog.ui.nav.HistoryRoute
import app.ironlog.ui.nav.HomeRoute
import app.ironlog.ui.nav.JefitImportRoute
import app.ironlog.ui.nav.JefitPlanImportRoute
import app.ironlog.ui.nav.LibraryRoute
import app.ironlog.ui.nav.LiveRunRoute
import app.ironlog.ui.nav.MealSlotsRoute
import app.ironlog.ui.nav.NutritionRoute
import app.ironlog.ui.nav.OnboardingRoute
import app.ironlog.ui.nav.PhotoEstimateRoute
import app.ironlog.ui.nav.PlateCalculatorRoute
import app.ironlog.ui.nav.PlatesRoute
import app.ironlog.ui.nav.PreRunRoute
import app.ironlog.ui.nav.ProgramEditorRoute
import app.ironlog.ui.nav.ProgramsRoute
import app.ironlog.ui.nav.ProgressRoute
import app.ironlog.ui.nav.RecipeEditorRoute
import app.ironlog.ui.nav.RoutineEditorRoute
import app.ironlog.ui.nav.RoutinePreviewRoute
import app.ironlog.ui.nav.RunDetailRoute
import app.ironlog.ui.nav.SamsungChecklistRoute
import app.ironlog.ui.nav.SessionDetailRoute
import app.ironlog.ui.nav.SettingsRoute
import app.ironlog.ui.nav.StepsRoute
import app.ironlog.ui.nav.TargetsRoute
import app.ironlog.ui.nav.TemplateEditorRoute
import app.ironlog.ui.nav.TemplatesRoute
import app.ironlog.ui.nav.WorkoutRoute
import app.ironlog.ui.progress.ProgressScreen
import app.ironlog.ui.routine.ProgramEditorScreen
import app.ironlog.ui.routine.ProgramsScreen
import app.ironlog.ui.routine.RoutineEditorScreen
import app.ironlog.ui.routine.RoutinePreviewScreen
import app.ironlog.ui.run.GpsDiagnosticsScreen
import app.ironlog.ui.run.LiveRunScreen
import app.ironlog.ui.run.PreRunScreen
import app.ironlog.ui.run.RunDetailScreen
import app.ironlog.ui.run.SamsungChecklistScreen
import app.ironlog.ui.settings.BackupScreen
import app.ironlog.ui.settings.HealthNoticeGate
import app.ironlog.ui.settings.HealthNoticeScreen
import app.ironlog.ui.settings.PlateCalculatorScreen
import app.ironlog.ui.settings.PlatesScreen
import app.ironlog.ui.settings.SettingsScreen
import app.ironlog.ui.workout.FinishScreen
import app.ironlog.ui.workout.WorkoutScreen
import java.time.LocalDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class TopTab(val route: Any, val label: Int, val icon: ImageVector)

private val TopTabs = listOf(
    TopTab(HomeRoute, R.string.tab_home, Icons.Default.Home),
    TopTab(HistoryRoute, R.string.tab_history, Icons.Default.History),
    TopTab(ProgressRoute, R.string.tab_progress, Icons.AutoMirrored.Filled.ShowChart),
    TopTab(LibraryRoute, R.string.tab_library, Icons.Default.FitnessCenter),
)

/** Meal logger tab, last on the right; hidden when turned off in Settings → Food. */
private val FoodTab = TopTab(FoodRoute, R.string.tab_food, Icons.Default.Restaurant)

@Composable
fun IronLogRoot(vm: RootViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val settings = state.settings ?: return // DataStore still loading: render nothing for a frame
    // Before anything else, once per install: nothing below (resume, widget or file links) runs until it's accepted.
    if (!settings.healthNoticeAccepted) return HealthNoticeGate(onAccept = vm::acceptHealthNotice)
    val nav = rememberNavController()
    val start = remember { if (settings.onboardingDone) HomeRoute else OnboardingRoute }
    var resumeChecked by rememberSaveable { mutableStateOf(false) }
    var interrupted by remember { mutableStateOf<GpsActivityEntity?>(null) }
    val scope = rememberCoroutineScope()

    // F4.7: on app start, an IN_PROGRESS session opens straight into the live workout.
    // F7.9: a run whose process died gets the Resume / Finish / Discard dialog instead.
    LaunchedEffect(Unit) {
        if (!resumeChecked) {
            resumeChecked = true
            if (settings.onboardingDone) {
                interrupted = vm.interruptedRun()
                if (interrupted == null) vm.inProgressId()?.let { nav.navigate(WorkoutRoute(it)) }
            }
        }
    }

    // Home widget's Start button (M5): start or resume, then open the right screen.
    val startNext by vm.launchRequests.startNext.collectAsStateWithLifecycle()
    LaunchedEffect(startNext, settings.onboardingDone) {
        if (startNext == null || !settings.onboardingDone) return@LaunchedEffect
        // Consuming changes this effect's key and cancels it, so the start itself runs in the root scope.
        vm.launchRequests.startNextConsumed()
        scope.launch {
            when (val t = vm.quickStart()) {
                is QuickTarget.Workout -> nav.navigate(WorkoutRoute(t.sessionId)) { launchSingleTop = true }
                QuickTarget.LiveRun -> nav.navigate(LiveRunRoute) { launchSingleTop = true }
                is QuickTarget.PreRun -> nav.navigate(PreRunRoute(t.programDayId))
                is QuickTarget.Cardio -> nav.navigate(CardioEntryRoute(t.programDayId))
                QuickTarget.Home -> Unit
            }
        }
    }

    // Run notification tap (F7.2) → live run screen, which handles the Stop request itself.
    val openRun by vm.launchRequests.openRun.collectAsStateWithLifecycle()
    LaunchedEffect(openRun, state.run != null) {
        if (openRun == null) return@LaunchedEffect
        if (state.run != null) {
            if (nav.currentDestination?.hasRoute(LiveRunRoute::class) != true) nav.navigate(LiveRunRoute) { launchSingleTop = true }
        } else {
            vm.launchRequests.consumed()
        }
    }

    // A recipe or template opened from a message or file app (N11.2).
    val openFood by vm.launchRequests.openFood.collectAsStateWithLifecycle()
    LaunchedEffect(openFood, settings.onboardingDone) {
        val uri = openFood ?: return@LaunchedEffect
        if (!settings.onboardingDone) return@LaunchedEffect
        vm.launchRequests.openFoodConsumed()
        nav.navigate(FoodImportRoute(uri))
    }

    interrupted?.let { a ->
        InterruptedRunDialog(
            a,
            settings.unitDistance,
            onResume = {
                interrupted = null
                scope.launch { if (vm.resumeInterrupted(a.id)) nav.navigate(LiveRunRoute) { launchSingleTop = true } }
            },
            onFinish = {
                interrupted = null
                scope.launch { vm.finishInterrupted(a.id)?.let { nav.navigate(RunDetailRoute(it, justFinished = true)) } }
            },
            onDiscard = {
                interrupted = null
                scope.launch { vm.discardInterrupted(a.id) }
            },
        )
    }

    val backStack by nav.currentBackStackEntryAsState()
    val dest = backStack?.destination
    val tabs = if (settings.food.tabEnabled) TopTabs + FoodTab else TopTabs
    val onTopTab = tabs.any { tab -> dest?.hierarchy?.any { it.hasRoute(tab.route::class) } == true }
    val inWorkout = dest?.hasRoute(WorkoutRoute::class) == true || dest?.hasRoute(FinishRoute::class) == true
    val inRun = dest?.hasRoute(LiveRunRoute::class) == true

    val onboarding = dest?.hasRoute(OnboardingRoute::class) == true
    val run = state.run?.takeIf { !inRun && !onboarding }
    val active = state.active?.takeIf { !inWorkout && !inRun && !onboarding }

    Scaffold(
        bottomBar = {
            // Without the tabs, the mini-bars sit at the screen's bottom edge: keep them above the system's
            // navigation buttons (NavigationBar does this itself).
            val lift = !onTopTab && (run != null || active != null)
            Column(if (lift) Modifier.navigationBarsPadding() else Modifier) {
                if (run != null) {
                    RunMiniBar(run, settings.unitDistance, onClick = { nav.navigate(LiveRunRoute) { launchSingleTop = true } })
                }
                if (active != null) {
                    WorkoutMiniBar(active, state.rest, onClick = {
                        nav.navigate(WorkoutRoute(active.sessionId)) { launchSingleTop = true }
                    })
                }
                if (onTopTab) BottomNav(nav, dest, tabs)
            }
        },
    ) { padding ->
        // Mark the bars' space as used, so the screens' own Scaffolds and top bars don't add it a second time.
        NavHost(nav, startDestination = start, modifier = Modifier.padding(padding).consumeWindowInsets(padding)) {
            graph(nav)
        }
    }
}

private fun NavHostController.openTab(route: Any) = navigate(route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

@Composable
private fun BottomNav(nav: NavHostController, dest: androidx.navigation.NavDestination?, tabs: List<TopTab>) {
    NavigationBar {
        tabs.forEach { tab ->
            val selected = dest?.hierarchy?.any { it.hasRoute(tab.route::class) } == true
            NavigationBarItem(
                selected = selected,
                onClick = { nav.openTab(tab.route) },
                icon = { Icon(tab.icon, contentDescription = null) },
                label = { FitText(stringResource(tab.label), minSize = 9.sp) },
            )
        }
    }
}

private fun createdExerciseFlow(entry: NavBackStackEntry) = entry.savedStateHandle.getStateFlow<Long?>(CREATED_EXERCISE_KEY, null)

private fun consumeCreated(entry: NavBackStackEntry) {
    entry.savedStateHandle[CREATED_EXERCISE_KEY] = null
}

/** Meal logger pages (MEAL-LOGGER-SPEC §6). */
private fun androidx.navigation.NavGraphBuilder.foodGraph(nav: NavHostController) {
    val back: () -> Unit = { nav.popBackStack() }
    val recipe: (Long, Boolean) -> Unit = { id, copy -> nav.navigate(RecipeEditorRoute(id, copy)) }
    composable<FoodRoute> {
        FoodScreen(
            remember(nav) {
                FoodNav(
                    openPicker = { slot, date, recipes ->
                        nav.navigate(FoodPickerRoute(slot, date.toString(), recipes)) { launchSingleTop = true }
                    },
                    openFood = { nav.navigate(FoodDetailRoute(it)) },
                    openTemplates = { nav.navigate(TemplatesRoute) },
                    openTargets = { nav.navigate(TargetsRoute) },
                    openSlots = { nav.navigate(MealSlotsRoute) },
                    openCharts = { nav.navigate(NutritionRoute) },
                    openSteps = { nav.navigate(StepsRoute) },
                    openPhotoEstimate = { slot, date ->
                        nav.navigate(PhotoEstimateRoute(slot, date.toString())) { launchSingleTop = true }
                    },
                    openExercise = { ref ->
                        when (ref) {
                            is BurnRef.Session -> nav.navigate(SessionDetailRoute(ref.id))
                            is BurnRef.Activity -> nav.navigate(RunDetailRoute(ref.id))
                        }
                    },
                )
            },
        )
    }
    composable<FoodPickerRoute> { entry ->
        val r = entry.toRoute<FoodPickerRoute>()
        FoodPicker(PickerTarget.Diary(r.slotId, LocalDate.parse(r.date), r.recipes, r.scan), onClose = back, onRecipe = recipe)
    }
    composable<PhotoEstimateRoute> { entry ->
        val r = entry.toRoute<PhotoEstimateRoute>()
        PhotoEstimateScreen(r.slotId, LocalDate.parse(r.date), onClose = back)
    }
    composable<FoodDetailRoute> { entry -> FoodDetailScreen(entry.toRoute<FoodDetailRoute>().foodId, onBack = back, onRecipe = recipe) }
    composable<RecipeEditorRoute> { RecipeEditorScreen(onBack = back) }
    composable<TemplatesRoute> {
        TemplatesScreen(
            onBack = back,
            onEdit = { nav.navigate(TemplateEditorRoute(it)) },
            onImport = { nav.navigate(FoodImportRoute(it)) },
        )
    }
    composable<FoodImportRoute> { FoodImportScreen(onBack = back) }
    composable<TemplateEditorRoute> { TemplateEditorScreen(onBack = back) }
    composable<TargetsRoute> { TargetsScreen(onBack = back) }
    composable<NutritionRoute> { NutritionScreen(onBack = back) }
    composable<MealSlotsRoute> { MealSlotsScreen(onBack = back) }
}

private fun androidx.navigation.NavGraphBuilder.bodyGraph(nav: NavHostController, back: () -> Unit) {
    composable<BodyRoute> { BodyScreen(onBack = back, onCalipers = { nav.navigate(CaliperRoute) { launchSingleTop = true } }) }
    composable<CaliperRoute> { CaliperScreen(onBack = back) }
}

private fun androidx.navigation.NavGraphBuilder.settingsGraph(nav: NavHostController, back: () -> Unit) {
    composable<SettingsRoute> {
        SettingsScreen(
            onBack = back,
            onPrograms = { nav.navigate(ProgramsRoute) },
            onPlates = { nav.navigate(PlatesRoute) },
            onCalculator = { nav.navigate(PlateCalculatorRoute) },
            onBackup = { nav.navigate(BackupRoute) },
            onTargets = { nav.navigate(TargetsRoute) },
            onMeals = { nav.navigate(MealSlotsRoute) },
            onHealth = { nav.navigate(HealthConnectRoute) },
            onSteps = { nav.navigate(StepsRoute) },
            onAiReview = { nav.navigate(AiReviewSettingsRoute) },
            onSamsung = { nav.navigate(SamsungChecklistRoute) },
            onGpsDiagnostics = { nav.navigate(GpsDiagnosticsRoute) },
            onHealthNotice = { nav.navigate(HealthNoticeRoute) },
        )
    }
}

/** Pages that only need Back. */
private fun androidx.navigation.NavGraphBuilder.settingsPages(nav: NavHostController, back: () -> Unit) {
    bodyGraph(nav, back)
    composable<CardioEntryRoute> { CardioEntryScreen(onBack = back, onSaved = back) }
    composable<SamsungChecklistRoute> { SamsungChecklistScreen(onBack = back) }
    composable<HealthNoticeRoute> { HealthNoticeScreen(onBack = back) }
    composable<GpsDiagnosticsRoute> { GpsDiagnosticsScreen(onBack = back) }
    composable<PlatesRoute> { PlatesScreen(onBack = back) }
    composable<PlateCalculatorRoute> { PlateCalculatorScreen(onBack = back) }
    composable<StepsRoute> { app.ironlog.ui.steps.StepsScreen(onBack = back) }
    composable<HealthConnectRoute> { app.ironlog.ui.settings.HealthConnectScreen(onBack = back) }
    composable<JefitImportRoute> { JefitImportScreen(onBack = back) }
    composable<JefitPlanImportRoute> { app.ironlog.ui.importer.JefitPlanImportScreen(onBack = back) }
    composable<AdidasImportRoute> { app.ironlog.ui.importer.AdidasImportScreen(onBack = back) }
    composable<AiReviewSettingsRoute> { app.ironlog.ui.settings.AiReviewSettingsScreen(onBack = back) }
}

private fun androidx.navigation.NavGraphBuilder.graph(nav: NavHostController) {
    val openWorkout: (Long) -> Unit = { id -> nav.navigate(WorkoutRoute(id)) { launchSingleTop = true } }
    val toHome: () -> Unit = {
        nav.navigate(HomeRoute) {
            popUpTo(nav.graph.id) { inclusive = true }
            launchSingleTop = true
        }
    }
    val back: () -> Unit = { nav.popBackStack() }

    composable<OnboardingRoute> { OnboardingScreen(onDone = toHome) }
    composable<HomeRoute> {
        HomeScreen(
            onOpenWorkout = openWorkout,
            onOpenRoutine = { nav.navigate(RoutinePreviewRoute(it)) },
            onNewRoutine = { nav.navigate(RoutineEditorRoute()) },
            onOpenSettings = { nav.navigate(SettingsRoute) },
            onOpenPrograms = { nav.navigate(ProgramsRoute) },
            onStartRun = { dayId -> nav.navigate(PreRunRoute(dayId ?: 0)) },
            onOpenLiveRun = { nav.navigate(LiveRunRoute) { launchSingleTop = true } },
            onLogCardio = { dayId -> nav.navigate(CardioEntryRoute(dayId ?: 0)) },
            onOpenSteps = { nav.navigate(StepsRoute) { launchSingleTop = true } },
            onOpenFood = { nav.openTab(FoodRoute) },
            onScanFood = { slot, date -> nav.navigate(FoodPickerRoute(slot, "$date", scan = true)) { launchSingleTop = true } },
        )
    }
    composable<HistoryRoute> {
        HistoryScreen(onOpenSession = { nav.navigate(SessionDetailRoute(it)) }, onOpenRun = { nav.navigate(RunDetailRoute(it)) })
    }
    composable<PreRunRoute> {
        PreRunScreen(
            onBack = back,
            onStarted = { nav.navigate(LiveRunRoute) { popUpTo<PreRunRoute> { inclusive = true } } },
            onSamsung = { nav.navigate(SamsungChecklistRoute) },
        )
    }
    composable<LiveRunRoute> {
        LiveRunScreen(
            onBack = back,
            onFinished = { id -> nav.navigate(RunDetailRoute(id, justFinished = true)) { popUpTo<LiveRunRoute> { inclusive = true } } },
            onDiscarded = toHome,
        )
    }
    composable<RunDetailRoute> { RunDetailScreen(onBack = back) }
    composable<ProgressRoute> {
        ProgressScreen(
            onOpenExercise = { nav.navigate(ExerciseDetailRoute(it)) },
            onOpenBody = { nav.navigate(BodyRoute) },
            onOpenNutrition = { nav.navigate(NutritionRoute) },
            onOpenRun = { nav.navigate(RunDetailRoute(it)) },
        )
    }
    foodGraph(nav)
    composable<LibraryRoute> {
        LibraryScreen(onOpenExercise = { nav.navigate(ExerciseDetailRoute(it)) }, onCreate = { nav.navigate(ExerciseEditorRoute()) })
    }
    composable<WorkoutRoute> { entry ->
        val created by createdExerciseFlow(entry).collectAsStateWithLifecycle()
        WorkoutScreen(
            onBack = back,
            onFinish = { nav.navigate(FinishRoute(it)) },
            onDiscarded = toHome,
            onCreateExercise = { nav.navigate(ExerciseEditorRoute(name = it, returnResult = true)) },
            createdExerciseId = created,
            consumeCreated = { consumeCreated(entry) },
        )
    }
    composable<FinishRoute> { FinishScreen(onBack = back, onDone = toHome) }
    composable<RoutinePreviewRoute> { entry ->
        val id = entry.toRoute<RoutinePreviewRoute>().routineId
        RoutinePreviewScreen(onBack = back, onEdit = { nav.navigate(RoutineEditorRoute(id)) }, onStarted = openWorkout)
    }
    composable<RoutineEditorRoute> { entry ->
        val created by createdExerciseFlow(entry).collectAsStateWithLifecycle()
        RoutineEditorScreen(
            onBack = back,
            onCreateExercise = { nav.navigate(ExerciseEditorRoute(name = it, returnResult = true)) },
            createdExerciseId = created,
            consumeCreated = { consumeCreated(entry) },
        )
    }
    composable<ProgramsRoute> { ProgramsScreen(onBack = back, onEdit = { nav.navigate(ProgramEditorRoute(it)) }) }
    composable<ProgramEditorRoute> { ProgramEditorScreen(onBack = back, onNewRoutine = { nav.navigate(RoutineEditorRoute()) }) }
    composable<SessionDetailRoute> { SessionDetailScreen(onBack = back, onStarted = openWorkout) }
    composable<ExerciseDetailRoute> { entry ->
        val id = entry.toRoute<ExerciseDetailRoute>().exerciseId
        ExerciseDetailScreen(
            onBack = back,
            onEdit = { nav.navigate(ExerciseEditorRoute(exerciseId = id)) },
            onOpenSession = { nav.navigate(SessionDetailRoute(it)) },
            onMerged = { into -> nav.navigate(ExerciseDetailRoute(into)) { popUpTo<ExerciseDetailRoute> { inclusive = true } } },
        )
    }
    composable<ExerciseEditorRoute> { entry ->
        val route = entry.toRoute<ExerciseEditorRoute>()
        ExerciseEditorScreen(
            onBack = back,
            onSaved = { id ->
                if (route.returnResult) nav.previousBackStackEntry?.savedStateHandle?.set(CREATED_EXERCISE_KEY, id)
                nav.popBackStack()
            },
        )
    }
    settingsGraph(nav, back)
    settingsPages(nav, back)
    composable<BackupRoute> {
        val go = { route: Any -> nav.navigate(route) }
        BackupScreen(back, { go(JefitImportRoute) }, { go(JefitPlanImportRoute) }, { go(AdidasImportRoute) })
    }
}

/** Shared 1 Hz clock for elapsed times. */
@Composable
fun rememberNow(): Long {
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(1_000)
        }
    }
    return now
}

@Composable
private fun WorkoutMiniBar(active: ActiveWorkout, rest: RestTimerState?, onClick: () -> Unit) {
    val now = rememberNow()
    Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(
            Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.FitnessCenter, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "${active.name} · ${Fmt.duration((now - active.startedAt) / 1000)}",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                active.currentExercise?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (rest != null) {
                Box(contentAlignment = Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Timer, contentDescription = "Rest", tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        // `now` ticks every second, so this recomposes with it.
                        Text(
                            Fmt.duration((rest.remainingMs() + 999) / 1000),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }
        }
    }
}

/** F7.9 "Run interrupted at X km — Resume / Finish / Discard". Discard is destructive, so it confirms. */
@Composable
private fun InterruptedRunDialog(
    a: GpsActivityEntity,
    unit: DistanceUnit,
    onResume: () -> Unit,
    onFinish: () -> Unit,
    onDiscard: () -> Unit
) {
    var confirmDiscard by remember { mutableStateOf(false) }
    if (confirmDiscard) {
        ConfirmDialog(
            title = "Discard this run?",
            text = "The ${Units.formatDistance(a.distanceM, unit, withUnit = true)} recorded so far will be deleted.",
            confirmLabel = "Discard",
            onConfirm = onDiscard,
            onDismiss = { confirmDiscard = false },
        )
        return
    }
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Run interrupted at ${Units.formatDistance(a.distanceM, unit, withUnit = true)}") },
        text = { Text("The app was closed during your ${a.type.label.lowercase()}. Resume recording, or finish it with what was saved.") },
        confirmButton = { TextButton(onClick = onResume, modifier = Modifier.heightIn(min = 48.dp)) { Text("Resume") } },
        dismissButton = {
            Row {
                TextButton(onClick = { confirmDiscard = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Discard", color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = onFinish, modifier = Modifier.heightIn(min = 48.dp)) { Text("Finish") }
            }
        },
    )
}

@Composable
private fun RunMiniBar(run: LiveRun, unit: DistanceUnit, onClick: () -> Unit) {
    val now = rememberNow()
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(
            Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.AutoMirrored.Filled.DirectionsRun, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
            Spacer(Modifier.size(12.dp))
            val status = when (run.status) {
                RunStatus.RECORDING -> run.type.label
                RunStatus.PAUSED -> "Paused"
                RunStatus.AUTO_PAUSED -> "Auto-paused"
            }
            Text(
                "$status · ${Fmt.duration(run.movingSec(now))} · ${Units.formatDistance(run.distanceM, unit, withUnit = true)}",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

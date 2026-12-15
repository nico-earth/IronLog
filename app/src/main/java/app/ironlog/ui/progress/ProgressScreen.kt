package app.ironlog.ui.progress

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.ai.AiReviewRepository
import app.ironlog.data.db.AiReviewEntity
import app.ironlog.data.repo.BodyRepository
import app.ironlog.data.repo.ExerciseRepository
import app.ironlog.data.repo.ProgressRepository
import app.ironlog.data.repo.RunRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.localDateOf
import app.ironlog.data.repo.toLogged
import app.ironlog.domain.calc.Balance
import app.ironlog.domain.calc.BestEfforts
import app.ironlog.domain.calc.DatedValue
import app.ironlog.domain.calc.KeyLifts
import app.ironlog.domain.calc.LiftTrend
import app.ironlog.domain.calc.MuscleSet
import app.ironlog.domain.calc.MuscleVolume
import app.ironlog.domain.calc.Pace
import app.ironlog.domain.calc.PrHit
import app.ironlog.domain.calc.ProgressCalc
import app.ironlog.domain.calc.Records
import app.ironlog.domain.calc.RunEffort
import app.ironlog.domain.calc.RunRecords
import app.ironlog.domain.calc.RunStat
import app.ironlog.domain.calc.RunStats
import app.ironlog.domain.calc.RunningPrs
import app.ironlog.domain.calc.SessionStat
import app.ironlog.domain.calc.Stall
import app.ironlog.domain.calc.Stalls
import app.ironlog.domain.calc.TrainingBalance
import app.ironlog.domain.calc.TrainingSet
import app.ironlog.domain.calc.Units
import app.ironlog.domain.calc.WeekBucket
import app.ironlog.domain.calc.WeekDistance
import app.ironlog.domain.model.ActivityType
import app.ironlog.domain.model.AppSettings
import app.ironlog.domain.model.BodyMetricType
import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.ui.components.ColumnChart
import app.ironlog.ui.components.EmptyState
import app.ironlog.ui.components.LineChart
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.format.MetricText
import app.ironlog.ui.format.PrText
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class RecentPr(val hit: PrHit, val exerciseName: String, val text: String, val date: LocalDate)

data class ProgressUiState(
    val loading: Boolean = true,
    val settings: AppSettings = AppSettings(),
    val totalSessions: Int = 0,
    val streakWeeks: Int = 0,
    val weekSessions: Int = 0,
    val weekSets: Int = 0,
    /** Last [WEEKS] weeks, oldest first. */
    val weeks: List<WeekBucket> = emptyList(),
    val muscles: List<MuscleVolume> = emptyList(),
    /** Body weight (display unit) of the last [BODY_DAYS] days and its 7-day moving average. */
    val bodyWeight: List<DatedValue> = emptyList(),
    val bodyAverage: List<DatedValue> = emptyList(),
    val recentPrs: List<RecentPr> = emptyList(),
    /** Working sets of the last 4 weeks by push / pull / lower body. */
    val balance: Balance = Balance(0, 0, 0),
    val stalls: List<StallUi> = emptyList(),
    val lifts: List<LiftUi> = emptyList(),
)

/** A stalled lift for display: names and weights already in the exercise's unit. */
data class StallUi(val stall: Stall, val exerciseName: String, val best: String, val last: String)

/** Running stats (F9.7, F7.14 subset). Distances in meters, pace in sec/km: converted at display. */
data class RunningUi(
    val weeks: List<WeekDistance> = emptyList(),
    val paceTrend: List<Pair<LocalDate, Double>> = emptyList(),
    val records: RunRecords = RunRecords(null, null, 0.0, 0),
    val hasActivities: Boolean = false,
    /** Fastest run per standard distance (F7.14, M5). */
    val prs: List<RunPr> = emptyList(),
)

data class RunPr(val label: String, val distanceM: Double, val durationSec: Double, val activityId: Long, val date: LocalDate)

private const val WEEKS = 12
private const val BODY_DAYS = 90L
private const val RECENT_PRS = 10
private const val MAX_STALLS = 8
private const val PERCENT = 100

/** Progress tab (SPEC S14, F9.2, F9.4–F9.6): stats, weekly charts, sets per muscle, body weight, recent PRs. */
@HiltViewModel
class ProgressViewModel @Inject constructor(
    progress: ProgressRepository,
    exercises: ExerciseRepository,
    body: BodyRepository,
    settings: SettingsRepository,
    runs: RunRepository,
    private val aiReview: AiReviewRepository,
) : ViewModel() {
    private val today = { body.today() }

    val reviews: StateFlow<List<AiReviewEntity>> =
        aiReview.reviews.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun deleteReview(r: AiReviewEntity) = viewModelScope.launch { aiReview.delete(r.id) }

    fun restoreReview(r: AiReviewEntity) = viewModelScope.launch { aiReview.restore(r) }

    val running: StateFlow<RunningUi> = combine(runs.finished, settings.settings, runs.runEfforts) { list, s, efforts ->
        val stats = list.map {
            RunStat(
                localDateOf(it.startedAt, it.zoneId),
                it.type == ActivityType.RUN,
                it.distanceM,
                it.movingTimeSec,
                it.avgPaceSecPerKm,
                it.bestKmSec,
            )
        }
        RunningUi(
            weeks = RunStats.weeklyDistance(stats, WEEKS, s.firstDayOfWeek, today()),
            paceTrend = RunStats.paceTrend(stats),
            records = RunStats.records(stats),
            hasActivities = stats.isNotEmpty(),
            prs = RunningPrs.best(efforts.map { RunEffort(it.activityId, it.startedAt, it.distanceM, it.durationSec) }).map { b ->
                val row = efforts.first { it.activityId == b.activityId && it.distanceM == b.distanceM }
                RunPr(BestEfforts.label(b.distanceM), b.distanceM, b.durationSec, b.activityId, localDateOf(row.startedAt, row.zoneId))
            },
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RunningUi())

    val state: StateFlow<ProgressUiState> = combine(
        progress.observeCompletedSets(),
        progress.observeSessionVolumes(),
        exercises.exercises,
        body.all,
        settings.settings,
    ) { sets, sessions, infos, metrics, s ->
        val now = today()
        val first = s.firstDayOfWeek
        val stats = sessions.map { SessionStat(localDateOf(it.startedAt, it.zoneId), it.volumeKg ?: 0.0) }
        val weekStart = ProgressCalc.weekStart(now, first)
        val setDates = sets.map { localDateOf(it.startedAt, it.zoneId) }
        val byId = infos.associateBy { it.id }
        val logged = sets.map { it.toLogged() }
        val working = logged.indices.filter { Records.counts(logged[it]) }
        val muscleSets = working.map { MuscleSet(setDates[it], logged[it].exerciseId) }
        val weightPoints = metrics.filter { it.type == BodyMetricType.WEIGHT }.mapNotNull { m ->
            runCatching { LocalDate.parse(m.date) }.getOrNull()
                ?.takeIf { !it.isBefore(now.minusDays(BODY_DAYS)) }
                ?.let { DatedValue(it, MetricText.toDisplay(BodyMetricType.WEIGHT, m.value, s)) }
        }
        val daily = weightPoints.groupBy { it.date }.map { (d, v) -> DatedValue(d, v.map { it.value }.average()) }.sortedBy { it.date }
        val dateOfSession = sets.associate { it.sessionId to localDateOf(it.startedAt, it.zoneId) }
        val training = working.map { i ->
            val l = logged[i]
            TrainingSet(l.exerciseId, l.sessionId, setDates[i], l.weightKg, l.reps ?: 0)
        }
        ProgressUiState(
            loading = false,
            settings = s,
            totalSessions = sessions.size,
            streakWeeks = ProgressCalc.streakWeeks(stats.map { it.date }, s.streakMinSessions, first, now),
            weekSessions = stats.count { !it.date.isBefore(weekStart) },
            weekSets = working.count { !setDates[it].isBefore(weekStart) },
            weeks = ProgressCalc.weeklyBuckets(stats, WEEKS, first, now),
            muscles = ProgressCalc.weeklyMuscleSets(
                muscleSets,
                primary = byId.mapValues { it.value.primaryMuscles },
                secondary = byId.mapValues { it.value.secondaryMuscles },
                secondaryWeight = s.secondaryMuscleSetWeight,
                firstDay = first,
                today = now,
            ),
            bodyWeight = daily,
            bodyAverage = ProgressCalc.movingAverage(daily),
            recentPrs = recentPrs(logged, byId, dateOfSession, s),
            balance = TrainingBalance.compute(training, byId, now),
            stalls = Stalls.find(training, s.e1rmFormula, now).take(MAX_STALLS).mapNotNull { st ->
                val info = byId[st.exerciseId] ?: return@mapNotNull null
                val unit = info.unit(s.unitWeight)
                StallUi(st, info.name, Units.formatWeight(st.bestE1rmKg, unit, withUnit = true), Units.formatWeight(st.lastE1rmKg, unit))
            },
            lifts = KeyLifts.find(training, s.e1rmFormula, now).mapNotNull { l -> byId[l.exerciseId]?.let { lift(l, it, s) } },
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ProgressUiState())

    private fun lift(l: LiftTrend, info: ExerciseInfo, s: AppSettings): LiftUi {
        val unit = info.unit(s.unitWeight)
        val pct = ((l.nowKg / l.beforeKg - 1) * PERCENT).roundToInt()
        return LiftUi(
            l.exerciseId,
            info.name,
            before = Units.formatWeight(l.beforeKg, unit),
            now = Units.formatWeight(l.nowKg, unit, withUnit = true),
            change = if (pct == 0) {
                "same"
            } else if (pct < 0) {
                "−${-pct} %"
            } else {
                "+$pct %"
            },
        )
    }

    private fun recentPrs(
        logged: List<app.ironlog.domain.calc.LoggedSet>,
        byId: Map<Long, ExerciseInfo>,
        dateOf: Map<Long, LocalDate>,
        s: AppSettings,
    ): List<RecentPr> = Records.compute(logged, s.e1rmFormula)
        // one line per exercise and session: the most impressive kind
        .groupBy { it.exerciseId to it.sessionId }.values.map { hits -> hits.minBy { it.kind.ordinal } }
        .sortedByDescending { it.at }
        .take(RECENT_PRS)
        .mapNotNull { hit ->
            val info = byId[hit.exerciseId] ?: return@mapNotNull null
            RecentPr(hit, info.name, PrText.line(hit, info.unit(s.unitWeight)), dateOf[hit.sessionId] ?: return@mapNotNull null)
        }
}

private val WeekFmt = DateTimeFormatter.ofPattern("d MMM")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProgressScreen(
    onOpenExercise: (Long) -> Unit,
    onOpenBody: () -> Unit,
    onOpenRun: (Long) -> Unit,
    onOpenNutrition: () -> Unit,
    vm: ProgressViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()
    val reviews by vm.reviews.collectAsStateWithLifecycle()
    val s = state.settings
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val deleteReview: (AiReviewEntity) -> Unit = { r ->
        vm.deleteReview(r)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            if (snackbar.showSnackbar("Review deleted", "Undo") == SnackbarResult.ActionPerformed) vm.restoreReview(r)
        }
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("Progress") },
                actions = {
                    if (s.food.tabEnabled) {
                        TextButton(onClick = onOpenNutrition, modifier = Modifier.heightIn(min = 48.dp)) { Text("Nutrition") }
                    }
                    TextButton(onClick = onOpenBody, modifier = Modifier.heightIn(min = 48.dp)) { Text("Body") }
                },
            )
        },
    ) { padding ->
        if (!state.loading && state.totalSessions == 0 && state.bodyWeight.isEmpty() && !running.hasActivities) {
            EmptyState(
                "Nothing to chart yet",
                "Finish a workout and your weekly volume, sets per muscle and PRs show up here.",
                Modifier.fillMaxSize().padding(padding),
            ) { TextButton(onClick = onOpenBody) { Text("Log body weight") } }
            return@Scaffold
        }
        // Bounded content (3 charts, ≤ 1 row per muscle, 10 PRs): a plain Column composes the charts once instead of
        // rebuilding them each time they scroll back into a LazyColumn.
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            StatsRow(state)
            AiReviewCard(reviews, deleteReview)
            SectionHeader("Workouts per week")
            ColumnChart(
                values = state.weeks.map { it.sessions.toDouble() },
                xLabel = { i -> state.weeks.getOrNull(i)?.weekStart?.format(WeekFmt).orEmpty() },
                yLabel = { v -> Units.formatDecimals(v, 0) },
                modifier = Modifier.fillMaxWidth().height(160.dp).padding(horizontal = 8.dp),
            )
            SectionHeader("Weekly volume (${s.unitWeight.label})")
            ColumnChart(
                values = state.weeks.map { Units.fromKg(it.volumeKg, s.unitWeight) },
                xLabel = { i -> state.weeks.getOrNull(i)?.weekStart?.format(WeekFmt).orEmpty() },
                yLabel = { v -> compact(v) },
                modifier = Modifier.fillMaxWidth().height(160.dp).padding(horizontal = 8.dp),
            )
            SectionHeader("Sets per muscle this week")
            Text(
                "Primary muscle = 1 set, secondary = ${Units.formatNumber(s.secondaryMuscleSetWeight)}. " +
                    "Band: target ${s.weeklySetTargetMin}–${s.weeklySetTargetMax}. Tick: 4-week average.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            if (state.muscles.isEmpty()) {
                Text("No working sets in the last 5 weeks.", Modifier.padding(16.dp))
            }
            state.muscles.forEach { m -> MuscleBar(m, s.weeklySetTargetMin, s.weeklySetTargetMax) }
            BalanceSection(state.balance)
            StallsSection(state.stalls, onOpenExercise)
            BulkSection(state.bodyWeight, state.bodyAverage, state.lifts, s, onOpenBody, onOpenExercise)
            if (running.hasActivities) RunningSection(running, s, onOpenRun)
            SectionHeader("Recent PRs")
            if (state.recentPrs.isEmpty()) {
                Text(
                    "PRs appear from your second session of an exercise.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            state.recentPrs.forEach { pr ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        onOpenExercise(pr.hit.exerciseId)
                    }.heightIn(min = 56.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(pr.exerciseName, style = MaterialTheme.typography.titleSmall)
                        Text(pr.text, style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        pr.date.format(WeekFmt),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun RunningSection(r: RunningUi, s: AppSettings, onOpenRun: (Long) -> Unit) {
    val unit = s.unitDistance
    SectionHeader("Distance per week (${unit.label})")
    ColumnChart(
        values = r.weeks.map { Units.fromMeters(it.distanceM, unit) },
        xLabel = { i -> r.weeks.getOrNull(i)?.weekStart?.format(WeekFmt).orEmpty() },
        yLabel = { v -> Units.formatDecimals(v, 1) },
        modifier = Modifier.fillMaxWidth().height(160.dp).padding(horizontal = 8.dp),
    )
    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Stat("Runs", "${r.records.runs}", Units.formatDistance(r.records.totalM, unit, withUnit = true), Modifier.weight(1f))
        Stat("Longest", r.records.longestM?.let { Units.formatDistance(it, unit, withUnit = true) } ?: "–", "run", Modifier.weight(1f))
        Stat("Fastest km", r.records.fastestKmSec?.let { Fmt.duration(it.toLong()) } ?: "–", "best split", Modifier.weight(1f))
    }
    if (r.paceTrend.size >= 2) {
        SectionHeader("Pace trend (/${unit.label}, runs ≥ 1 km)")
        val dates = r.paceTrend.map { it.first }
        // Pace per display unit, in minutes for the axis; lower is faster.
        val factor = Units.fromMeters(METERS_PER_KM, unit)
        LineChart(
            values = r.paceTrend.map { it.second / factor / SECONDS_PER_MIN },
            xLabel = { i -> dates.getOrNull(i)?.format(WeekFmt).orEmpty() },
            yLabel = { v -> Units.formatPace(v * SECONDS_PER_MIN * factor, unit, withUnit = false) },
            modifier = Modifier.fillMaxWidth().height(160.dp).padding(horizontal = 8.dp),
        )
    }
    if (r.prs.isNotEmpty()) RunningPrsList(r.prs, unit, onOpenRun)
}

@Composable
private fun RunningPrsList(prs: List<RunPr>, unit: app.ironlog.domain.model.DistanceUnit, onOpenRun: (Long) -> Unit) {
    SectionHeader("Running PRs")
    prs.forEach { pr ->
        Row(
            Modifier.fillMaxWidth().clickable { onOpenRun(pr.activityId) }.heightIn(min = 56.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(pr.label, style = MaterialTheme.typography.titleSmall)
                Text(
                    Units.formatDuration(pr.durationSec.toLong()) + " · " +
                        Units.formatPace(Pace.secPerKm(pr.durationSec, pr.distanceM), unit),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(pr.date.format(PrDateFmt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.padding(start = 8.dp))
        }
    }
}

private val PrDateFmt = DateTimeFormatter.ofPattern("d MMM yyyy")

private const val SECONDS_PER_MIN = 60.0
private const val METERS_PER_KM = 1_000.0

@Composable
private fun StatsRow(state: ProgressUiState) {
    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Stat("Streak", Fmt.count(state.streakWeeks, "week"), "≥ ${state.settings.streakMinSessions}/week", Modifier.weight(1f))
        Stat("This week", "${state.weekSessions}", if (state.weekSessions == 1) "workout" else "workouts", Modifier.weight(1f))
        Stat("Working sets", "${state.weekSets}", "this week", Modifier.weight(1f))
    }
}

@Composable
private fun Stat(title: String, value: String, sub: String?, modifier: Modifier) {
    Card(modifier) {
        Column(Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** Horizontal bar for this week's sets, the target band behind it and a tick at the 4-week average. */
@Composable
private fun MuscleBar(m: MuscleVolume, targetMin: Int, targetMax: Int) {
    val scaleMax = maxOf(targetMax * BAR_HEADROOM, m.thisWeek, m.avg4Weeks, 1.0)
    val inBand = m.thisWeek >= targetMin && m.thisWeek <= targetMax
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(m.muscle.label, Modifier.width(104.dp), style = MaterialTheme.typography.bodyMedium)
        BoxWithConstraints(Modifier.weight(1f).height(20.dp)) {
            val w = maxWidth
            val band = MaterialTheme.colorScheme.secondaryContainer
            Box(
                Modifier.offset(x = w * (targetMin / scaleMax).toFloat())
                    .width(w * ((targetMax - targetMin) / scaleMax).toFloat())
                    .fillMaxHeight()
                    .background(band),
            )
            Box(
                Modifier.width(w * (m.thisWeek / scaleMax).toFloat())
                    .fillMaxHeight()
                    .padding(vertical = 4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (inBand) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary),
            )
            Box(
                Modifier.offset(x = w * (m.avg4Weeks / scaleMax).toFloat())
                    .width(2.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.onSurface),
            )
        }
        Text(
            Units.formatDecimals(m.thisWeek, 1),
            Modifier.width(48.dp).padding(start = 8.dp),
            style = MaterialTheme.typography.titleSmall,
        )
    }
}

private const val BAR_HEADROOM = 1.25
private const val THOUSAND = 1_000.0

private fun compact(v: Double): String = if (v >= THOUSAND) "${Units.formatDecimals(v / THOUSAND, 1)}k" else Units.formatDecimals(v, 0)

@Composable
private fun BalanceSection(b: Balance) {
    SectionHeader("Balance · last 4 weeks")
    if (b.total == 0) {
        Text(
            "No working sets in the last 4 weeks.",
            Modifier.padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    SplitBar("Push", b.push, "Pull", b.pull)
    SplitBar("Upper", b.upper, "Lower", b.lower)
    TrainingBalance.advice(b)?.let {
        Text(
            it,
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.tertiary
        )
    }
}

/** "Push 42 ███████░░░░ 30 Pull": the share of working sets on each side. */
@Composable
private fun SplitBar(left: String, a: Int, right: String, b: Int) {
    val share = if (a + b == 0) 0.5f else a.toFloat() / (a + b)
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$left $a", Modifier.width(88.dp), style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(
            progress = { share },
            modifier = Modifier.weight(1f).height(10.dp),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.secondary,
            drawStopIndicator = {},
        )
        Text("$b $right", Modifier.width(88.dp), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
    }
}

@Composable
private fun StallsSection(stalls: List<StallUi>, onOpenExercise: (Long) -> Unit) {
    SectionHeader("Stalled lifts")
    Text(
        "Trained ${Stalls.MIN_RECENT_SESSIONS}+ times in the last 4 weeks, but no better e1RM than its best of the " +
            "last 12 weeks for ${Stalls.MIN_WEEKS}+ weeks.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    if (stalls.isEmpty()) {
        Text("Nothing stalled. Keep it up!", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    stalls.forEach { st ->
        Row(
            Modifier.fillMaxWidth().clickable { onOpenExercise(st.stall.exerciseId) }.heightIn(min = 56.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(st.exerciseName, style = MaterialTheme.typography.titleSmall)
                Text(
                    "Best e1RM ${st.best} on ${st.stall.bestDate.format(WeekFmt)} · ${st.stall.weeksSinceBest} weeks ago · last ${st.last}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.padding(start = 8.dp))
        }
    }
}

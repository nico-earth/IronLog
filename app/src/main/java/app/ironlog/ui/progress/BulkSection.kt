package app.ironlog.ui.progress

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.NutritionDao
import app.ironlog.data.db.TargetDao
import app.ironlog.data.food.DiaryRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.DatedValue
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.calc.FoodWeeks
import app.ironlog.domain.calc.GoalLine
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.AppSettings
import app.ironlog.domain.model.EnergyUnit
import app.ironlog.domain.model.NutritionGoal
import app.ironlog.ui.components.ColumnChart
import app.ironlog.ui.components.LineChart
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.food.FoodFmt
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn

/** A lift of the "strength" lines: weights already in the exercise's unit. */
data class LiftUi(val exerciseId: Long, val name: String, val before: String, val now: String, val change: String)

data class BulkUiState(
    val today: LocalDate,
    /** % of body weight a week; null without a target, so without a goal to compare with. */
    val ratePct: Double? = null,
    /** Average per logged day, by week, oldest first. */
    val weeks: List<Pair<LocalDate, Double?>> = emptyList(),
    val targetKcal: Double? = null,
)

/** Is the bulk working (N8.3): goal rate and weekly calories for the body weight part of Progress. */
@HiltViewModel
class BulkViewModel @Inject constructor(
    dao: NutritionDao,
    targets: TargetDao,
    diary: DiaryRepository,
    settings: SettingsRepository
) : ViewModel() {
    private val today = diary.today()

    val state: StateFlow<BulkUiState> = combine(
        settings.settings,
        targets.observeTargetOn(today.toString()),
        dao.observeRange(today.minusWeeks(WEEKS.toLong()).toString(), today.toString()),
    ) { s, target, logs ->
        val p = s.food.profile
        val kcal = logs.groupBy { LocalDate.parse(it.date) }.mapValues { (_, l) -> l.sumOf { it.kcal } }
        BulkUiState(
            today,
            if (target == null || !s.food.tabEnabled) {
                null
            } else if (p.goal == NutritionGoal.MAINTAIN) {
                0.0
            } else {
                p.ratePctPerWeek
            },
            if (s.food.tabEnabled) FoodWeeks.weeklyAverages(kcal, WEEKS, s.firstDayOfWeek, today) else emptyList(),
            target?.kcal,
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BulkUiState(today))

    private companion object {
        const val WEEKS = 8
    }
}

private val DateText = DateTimeFormatter.ofPattern("d MMM")

/** Body weight with its goal line, the calories behind it, and the main lifts. */
@Composable
fun BulkSection(
    weight: List<DatedValue>,
    average: List<DatedValue>,
    lifts: List<LiftUi>,
    s: AppSettings,
    onOpenBody: () -> Unit,
    onOpenExercise: (Long) -> Unit,
    vm: BulkViewModel = hiltViewModel(),
) {
    val b by vm.state.collectAsStateWithLifecycle()
    SectionHeader("Body weight (${s.unitBodyWeight.label})") { TextButton(onClick = onOpenBody) { Text("Open") } }
    if (weight.size >= 2) {
        Weight(weight, average, b, s)
    } else {
        Text(
            "Log your weight on two days in the last 90 days to see the trend.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
    if (b.weeks.any { it.second != null }) Calories(b, s.food.energyUnit)
    if (lifts.isNotEmpty()) Lifts(lifts, onOpenExercise)
}

@Composable
private fun Small(text: String) = Text(
    text,
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Weight(weight: List<DatedValue>, average: List<DatedValue>, b: BulkUiState, s: AppSettings) {
    val goal = remember(average, b.ratePct, b.today) {
        b.ratePct?.let { GoalLine.values(average, it, b.today) }?.takeIf { l -> l.count { it != null } >= 2 }
    }
    val unit = s.unitBodyWeight.label
    fun signed(v: Double) = "${if (v < 0) "−" else "+"}${Units.formatDecimals(abs(v), 1)} $unit"
    val actual = remember(weight, b.today) { GoalLine.actualPerWeek(weight, b.today) }
    if (actual != null) {
        val wanted = b.ratePct?.let { " Your goal: ${signed(average.last().value * it / PERCENT)}." }.orEmpty()
        Text("Last 4 weeks: ${signed(actual)} a week.$wanted", Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    }
    LineChart(
        values = weight.map { it.value },
        dashed = average.map { it.value },
        goal = goal,
        xLabel = { i -> weight.getOrNull(i)?.date?.format(DateText).orEmpty() },
        yLabel = { v -> Units.formatDecimals(v, 1) },
        modifier = Modifier.fillMaxWidth().height(180.dp).padding(horizontal = 8.dp),
    )
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Legend("Weigh-ins", MaterialTheme.colorScheme.primary)
        Legend("7-day average (dashed)", MaterialTheme.colorScheme.tertiary)
        if (goal != null) Legend("Goal", MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private const val PERCENT = 100

@Composable
private fun Legend(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.width(16.dp).height(3.dp).background(color))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Calories(b: BulkUiState, energy: EnergyUnit) {
    val scale = if (energy == EnergyUnit.KCAL) 1.0 else FoodUnits.KJ_PER_KCAL
    val values = b.weeks.map { (it.second ?: 0.0) * scale }
    SectionHeader("Calories a day, by week (${energy.label})")
    b.targetKcal?.let { Small("dashed line: your target, ${FoodFmt.energy(it, energy)}") }
    ColumnChart(
        values = values,
        xLabel = { i -> b.weeks.getOrNull(i)?.first?.format(DateText).orEmpty() },
        yLabel = { v -> FoodFmt.grouped(v.roundToInt()) },
        markerLabel = { i ->
            if (b.weeks.getOrNull(i)?.second == null) "nothing logged" else "${FoodFmt.grouped(values[i].roundToInt())} ${energy.label}"
        },
        modifier = Modifier.fillMaxWidth().height(160.dp).padding(horizontal = 8.dp),
        reference = b.targetKcal?.times(scale),
    )
}

@Composable
private fun Lifts(lifts: List<LiftUi>, onOpenExercise: (Long) -> Unit) {
    SectionHeader("Strength, your main lifts")
    Small("Best estimated one-rep max: the 4 weeks before → the last 4 weeks.")
    lifts.forEach { l ->
        Row(
            Modifier.fillMaxWidth().clickable { onOpenExercise(l.exerciseId) }.heightIn(min = 48.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(l.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text("${l.before} → ${l.now}")
            Text(l.change, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

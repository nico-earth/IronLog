package app.ironlog.ui.food

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.MealSlotEntity
import app.ironlog.data.db.NutritionDao
import app.ironlog.data.food.DayTarget
import app.ironlog.data.food.DiaryRepository
import app.ironlog.data.food.TargetRepository
import app.ironlog.data.food.nutrients
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.DayType
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.calc.FoodWeek
import app.ironlog.domain.calc.FoodWeeks
import app.ironlog.domain.calc.MealEntry
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.calc.TrainingDays
import app.ironlog.domain.model.EnergyUnit
import app.ironlog.ui.components.ColumnChart
import app.ironlog.ui.components.EmptyState
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.format.Fmt
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn

data class WeekUiState(
    val days: List<LocalDate>,
    val today: LocalDate,
    val week: FoodWeek,
    val targets: Map<LocalDate, DayTarget>,
    val slots: List<MealSlotEntity>,
    val energy: EnergyUnit,
)

/** Week view of the diary (N8.1). */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class WeekViewModel @Inject constructor(
    dao: NutritionDao,
    diary: DiaryRepository,
    targets: TargetRepository,
    settings: SettingsRepository,
) : ViewModel() {
    private val date = MutableStateFlow(diary.today())

    val state: StateFlow<WeekUiState?> = combine(date, settings.settings) { d, s ->
        TrainingDays.week(d, s.firstDayOfWeek) to s.food.energyUnit
    }.flatMapLatest { (days, energy) ->
        val today = diary.today()
        combine(dao.observeRange("${days.first()}", "${days.last()}"), targets.week(days.first()), diary.slots) { logs, target, slots ->
            val entries = logs.map { MealEntry(LocalDate.parse(it.date), it.mealSlotId, it.foodId, it.templateId, it.nutrients()) }
            val week = FoodWeeks.summary(entries, { target[it]?.target?.proteinG }, today)
            WeekUiState(days, today, week, target, slots.sortedBy { it.sortOrder }, energy)
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun show(d: LocalDate) {
        date.value = d
    }

    fun move(weeks: Long) {
        date.value = date.value.plusWeeks(weeks)
    }
}

private val Short = DateTimeFormatter.ofPattern("d MMM")
private val Weekday = DateTimeFormatter.ofPattern("EEE")
private val Day = DateTimeFormatter.ofPattern("EEE d MMM")

/** Calories and protein per day, averages, and the days themselves; tapping one opens it. */
@Composable
fun WeekPane(date: LocalDate, padding: PaddingValues, onOpenDay: (LocalDate) -> Unit, vm: WeekViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(date) { vm.show(date) }
    val s = state ?: return
    LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { WeekBar(s, vm) }
        if (s.week.days.isEmpty()) {
            item { EmptyState("Nothing logged this week", "Meals you log show up here, day by day.") }
            return@LazyColumn
        }
        item { Averages(s) }
        item {
            val scale = if (s.energy == EnergyUnit.KCAL) 1.0 else FoodUnits.KJ_PER_KCAL
            // Lifting days move the single targets; the line is what they come from.
            DayChart("Calories (${s.energy.label})", s, {
                it.kcal * scale
            }, s.targets[s.days.last()]?.base?.kcal?.times(scale), s.energy.label)
            DayChart("Protein (g)", s, { it.proteinG }, s.targets[s.days.last()]?.base?.proteinG, "g")
        }
        item { SectionHeader("Days") }
        items(s.days, key = { it.toString() }) { d -> DayRow(d, s) { onOpenDay(d) } }
        item { SectionHeader("Average per meal") }
        items(s.slots.filter { it.id in s.week.slots }, key = { it.id }) { slot ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text(slot.name, Modifier.weight(1f))
                Text(FoodFmt.short(s.week.slots.getValue(slot.id), s.energy))
            }
        }
        item {
            Text(
                "Averages count the days with food logged; today joins in tomorrow. A meal's average counts the days you logged it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

@Composable
private fun WeekBar(s: WeekUiState, vm: WeekViewModel) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { vm.move(-1) }, modifier = Modifier.size(56.dp)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous week")
        }
        Text(
            if (s.today in s.days) "This week" else "${s.days.first().format(Short)} – ${s.days.last().format(Short)}",
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = { vm.move(1) }, modifier = Modifier.size(56.dp)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next week")
        }
    }
}

@Composable
private fun Averages(s: WeekUiState) {
    val avg = s.week.average ?: return
    Column(Modifier.padding(16.dp, 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("${FoodFmt.energy(avg.kcal, s.energy)} a day", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(FoodFmt.macros(avg), style = MaterialTheme.typography.bodyLarge)
        val hit = if (s.targets.isEmpty()) "" else " · protein reached on ${Fmt.count(s.week.proteinHit, "day")}"
        Text(
            "average of ${Fmt.count(s.week.averagedDays, "day")}$hit",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DayChart(title: String, s: WeekUiState, value: (Nutrients) -> Double, target: Double?, unit: String) {
    SectionHeader(title)
    if (target != null) {
        Text(
            "dashed line: your target, ${FoodFmt.grouped(target.roundToInt())} $unit",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
    val values = s.days.map { d -> s.week.days[d]?.let(value) ?: 0.0 }
    ColumnChart(
        values,
        xLabel = { i -> s.days.getOrNull(i)?.format(Weekday).orEmpty() },
        yLabel = { FoodFmt.grouped(it.roundToInt()) },
        markerLabel = { i ->
            if (s.days.getOrNull(i) !in s.week.days) "nothing logged" else "${FoodFmt.grouped(values[i].roundToInt())} $unit"
        },
        modifier = Modifier.fillMaxWidth().height(180.dp).padding(horizontal = 8.dp),
        reference = target,
    )
}

@Composable
private fun DayRow(d: LocalDate, s: WeekUiState, onClick: () -> Unit) {
    val n = s.week.days[d]
    val t = s.targets[d]
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Open this day", onClick = onClick).heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(if (d == s.today) "Today" else d.format(Day))
            if (t?.type == DayType.LIFT) {
                Text("Lifting day", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            if (n == null) {
                Text(if (d.isAfter(s.today)) "" else "nothing logged", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text(FoodFmt.ofTarget(n.kcal, t?.target?.kcal, s.energy))
                Text(
                    "${n.proteinG.roundToInt()}${t?.let { " / ${it.target.proteinG.roundToInt()}" }.orEmpty()} g protein",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    HorizontalDivider()
}

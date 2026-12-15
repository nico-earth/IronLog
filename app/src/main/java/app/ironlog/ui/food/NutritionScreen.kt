package app.ironlog.ui.food

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.NutritionDao
import app.ironlog.data.db.NutritionTargetEntity
import app.ironlog.data.db.TargetDao
import app.ironlog.data.food.DiaryRepository
import app.ironlog.data.food.nutrients
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.calc.NutrientStats
import app.ironlog.domain.calc.NutrientTotal
import app.ironlog.domain.calc.NutrientTrend
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.model.EnergyUnit
import app.ironlog.domain.model.Nutrient
import app.ironlog.domain.model.NutrientGroup
import app.ironlog.ui.components.BackTopBar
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class NutritionRange(val days: Int) { WEEK(7), MONTH(30), QUARTER(90) }

data class NutritionUiState(
    val loaded: Boolean = false,
    val range: NutritionRange = NutritionRange.WEEK,
    val selected: Nutrient = Nutrient.KCAL,
    /** Nutrients with at least one known value in the range. */
    val trends: Map<Nutrient, NutrientTrend> = emptyMap(),
    /** An average day: what the pie shows. */
    val perDay: Nutrients = Nutrients(),
    val target: NutritionTargetEntity? = null,
    val energy: EnergyUnit = EnergyUnit.KCAL,
)

/** Nutrition charts: any nutrient per day, its average against the target or daily value, and the macro split. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class NutritionViewModel @Inject constructor(
    dao: NutritionDao,
    targets: TargetDao,
    diary: DiaryRepository,
    settings: SettingsRepository
) : ViewModel() {
    private val range = MutableStateFlow(NutritionRange.WEEK)
    private val selected = MutableStateFlow(Nutrient.KCAL)

    private val data = range.flatMapLatest { r ->
        val today = diary.today()
        val from = today.minusDays(r.days - 1L)
        combine(
            dao.observeRange(from.toString(), today.toString()),
            targets.observeTargetOn(today.toString()),
            settings.settings.map { it.food.energyUnit },
        ) { logs, target, energy ->
            val byDay = logs.groupBy({ LocalDate.parse(it.date) }, { it.nutrients() })
            val trends = Nutrient.entries.associateWith { NutrientStats.trend(byDay, it, from, today) }.filterValues { it.average != null }
            fun avg(n: Nutrient) = trends[n]?.average ?: 0.0
            val perDay = Nutrients(avg(Nutrient.KCAL), avg(Nutrient.PROTEIN), avg(Nutrient.CARBS), avg(Nutrient.FAT))
            NutritionUiState(true, r, Nutrient.KCAL, trends, perDay, target, energy)
        }
    }.flowOn(Dispatchers.Default)

    val state: StateFlow<NutritionUiState> =
        combine(data, selected) { d, s -> d.copy(selected = s.takeIf { it in d.trends } ?: Nutrient.KCAL) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NutritionUiState())

    fun range(r: NutritionRange) {
        range.value = r
    }

    fun select(n: Nutrient) {
        selected.value = n
    }
}

@Composable
fun NutritionScreen(onBack: () -> Unit, vm: NutritionViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    Scaffold(topBar = { BackTopBar("Nutrition charts", onBack) }) { padding ->
        if (!s.loaded) return@Scaffold
        LazyColumn(Modifier.fillMaxSize().padding(padding), state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NutritionRange.entries.forEach { r ->
                        FilterChip(r == s.range, { vm.range(r) }, { Text("${r.days} days") }, Modifier.heightIn(min = 48.dp))
                    }
                }
            }
            if (s.trends.isEmpty()) {
                item { EmptyState("Nothing logged in these ${s.range.days} days", "Log a meal on the Food tab and it shows up here.") }
                return@LazyColumn
            }
            item { Trend(s) }
            item {
                SectionHeader("Macro split, average day")
                MacroPieRow(s.perDay, 112.dp, Modifier.padding(16.dp, 8.dp), surface = MaterialTheme.colorScheme.background)
            }
            item {
                Text(
                    "Daily averages. Tap one to chart it.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp, 16.dp, 16.dp, 0.dp),
                )
            }
            for (g in NutrientGroup.entries) {
                val rows = s.trends.keys.filter { it.group == g }.sortedBy { it.ordinal }
                if (rows.isEmpty()) continue
                item(key = g.name) { SectionHeader(g.label) }
                items(rows, key = { it.name }) { n ->
                    val t = s.trends.getValue(n)
                    NutrientRow(
                        n,
                        NutrientTotal(t.average ?: 0.0, t.coverage),
                        NutrientReference.of(n, s.target),
                        s.energy,
                        selected = n == s.selected,
                        onClick = {
                            vm.select(n)
                            scope.launch { list.animateScrollToItem(0) }
                        },
                    )
                }
            }
            item {
                Text(
                    "≥ means at least: some foods don't state it. Daily values are the ones behind the % on US labels, for an average " +
                        "adult. Built-in USDA foods have the most detail; scanned products only have what their label says.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

private val Day = DateTimeFormatter.ofPattern("EEE d")
private val MonthDay = DateTimeFormatter.ofPattern("MMM d")
private const val PERCENT = 100

@Composable
private fun Trend(s: NutritionUiState) {
    val n = s.selected
    val t = s.trends[n] ?: return
    val ref = NutrientReference.of(n, s.target)
    val scale = if (n == Nutrient.KCAL && s.energy == EnergyUnit.KJ) FoodUnits.KJ_PER_KCAL else 1.0
    val values = remember(t, scale) { t.days.map { (it.total?.value ?: 0.0) * scale } }
    val average = t.average ?: 0.0
    Column(Modifier.fillMaxWidth()) {
        SectionHeader(n.label)
        Text(
            "${nutrientText(n, average, s.energy)} a day",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        val against = ref?.let {
            val what = if (it.isTarget) {
                "your target"
            } else if (n.isLimit) {
                "daily limit"
            } else {
                "daily value"
            }
            "dashed line: $what, ${nutrientText(n, it.value, s.energy)}"
        }
        Text(
            listOfNotNull("average of ${Fmt.count(t.averagedDays, "day")} with food logged", against).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        val label = remember(t, s.range) {
            val format = if (s.range == NutritionRange.WEEK) Day else MonthDay
            { i: Int -> t.days.getOrNull(i)?.date?.format(format).orEmpty() }
        }
        val unit = if (n == Nutrient.KCAL) s.energy.label else n.unit
        ColumnChart(
            values,
            xLabel = label,
            yLabel = { nutrientNumber(it) },
            markerLabel = { i -> if (t.days.getOrNull(i)?.total == null) "no data" else "${nutrientNumber(values[i])} $unit" },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp).height(220.dp),
            reference = ref?.let { it.value * scale },
        )
        if (NutrientTotal(average, t.coverage).isPartial) {
            Text(
                "Only foods making up ${(t.coverage * PERCENT).roundToInt()}% of your calories state this, so the real amount is higher.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }
}

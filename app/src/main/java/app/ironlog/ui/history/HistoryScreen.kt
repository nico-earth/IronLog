package app.ironlog.ui.history

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.GpsActivityEntity
import app.ironlog.data.db.NutritionDao
import app.ironlog.data.db.SessionSummaryRow
import app.ironlog.data.food.nutrients
import app.ironlog.data.repo.BurnRef
import app.ironlog.data.repo.EnergyRepository
import app.ironlog.data.repo.RunRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.WorkoutRepository
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.calc.Pace
import app.ironlog.domain.calc.Polyline
import app.ironlog.domain.calc.TrackPoint
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.ActivityType
import app.ironlog.domain.model.AppSettings
import app.ironlog.domain.model.SessionKind
import app.ironlog.ui.cardio.cardioPaceText
import app.ironlog.ui.components.EmptyState
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.components.text
import app.ironlog.ui.food.FoodFmt
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.run.RouteCanvas
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/** One History row: a gym or cardio session, or a GPS activity (F8.1, M3 history integration). */
sealed interface HistoryItem {
    val key: String
    val startedAt: Long
    val zoneId: String
    val category: HistoryFilter

    data class Session(val row: SessionSummaryRow) : HistoryItem {
        override val key get() = "s${row.id}"
        override val startedAt get() = row.startedAt
        override val zoneId get() = row.zoneId
        override val category get() = if (row.kind == SessionKind.CARDIO) HistoryFilter.CARDIO else HistoryFilter.GYM
    }

    data class Run(val activity: GpsActivityEntity, val route: List<TrackPoint>) : HistoryItem {
        override val key get() = "r${activity.id}"
        override val startedAt get() = activity.startedAt
        override val zoneId get() = activity.zoneId
        override val category get() = HistoryFilter.RUNS
    }
}

enum class HistoryFilter(val label: String) { ALL("All"), GYM("Gym"), CARDIO("Cardio"), RUNS("Runs") }

data class WeekGroup(val weekStart: LocalDate, val items: List<HistoryItem>)

data class HistoryUiState(
    val settings: AppSettings = AppSettings(),
    val calendar: Boolean = false,
    val month: YearMonth = YearMonth.now(),
    val selectedDay: LocalDate? = null,
    val filter: HistoryFilter = HistoryFilter.ALL,
    val weeks: List<WeekGroup> = emptyList(),
    /** Calendar dots: which kinds happened on each day (one colored dot per kind). */
    val days: Map<LocalDate, Set<HistoryFilter>> = emptyMap(),
    val dayItems: List<HistoryItem> = emptyList(),
    /** Calories per [HistoryItem.key], as shown. */
    val burnt: Map<String, String> = emptyMap(),
    /** "2,640 kcal · 160 g P" eaten on [selectedDay] (N8.5). */
    val eaten: String? = null,
    val loading: Boolean = true,
)

private data class HistoryInput(
    val calendar: Boolean = false,
    val month: YearMonth = YearMonth.now(),
    val selectedDay: LocalDate? = null,
    val filter: HistoryFilter = HistoryFilter.ALL,
)

/** History (SPEC F8.1/F8.2, S9): gym sessions, manual cardio and GPS runs, filterable. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HistoryViewModel @Inject constructor(
    workouts: WorkoutRepository,
    runs: RunRepository,
    settings: SettingsRepository,
    energy: EnergyRepository,
    nutrition: NutritionDao,
) : ViewModel() {
    private val input = MutableStateFlow(HistoryInput())

    // Decoding thumbnails is cheap (≤ a few hundred points after Douglas–Peucker) but only redo it when runs change.
    private val runItems = runs.finished.map { list ->
        list.map { a -> HistoryItem.Run(a, a.polylineEncoded?.let(::decodeRoute).orEmpty()) }
    }.flowOn(Dispatchers.Default)

    private val allItems = combine(workouts.observeHistory(), runItems) { rows, r ->
        (rows.map { HistoryItem.Session(it) } + r).sortedByDescending { it.startedAt }
    }

    // The list doesn't wait for the calories: years of history take a moment.
    private val burnt = energy.all.map { all ->
        all.values.mapNotNull { b ->
            val key = when (val r = b.ref) {
                is BurnRef.Session -> "s${r.id}"
                is BurnRef.Activity -> "r${r.id}"
            }
            b.text()?.let { key to it }
        }.toMap()
    }.flowOn(Dispatchers.Default).onStart { emit(emptyMap()) }

    private val eaten = input.map { it.selectedDay }.distinctUntilChanged().flatMapLatest { d ->
        if (d == null) {
            flowOf(null)
        } else {
            combine(nutrition.observeDay("$d"), settings.settings) { logs, s ->
                val total = logs.fold(Nutrients()) { acc, l -> acc + l.nutrients() }
                if (logs.isEmpty() || !s.food.tabEnabled) null else FoodFmt.short(total, s.food.energyUnit)
            }
        }
    }.onStart { emit(null) }

    val state: StateFlow<HistoryUiState> = combine(allItems, settings.settings, input, burnt, eaten) { all, s, inp, kcal, food ->
        val items = if (inp.filter == HistoryFilter.ALL) all else all.filter { it.category == inp.filter }
        HistoryUiState(
            settings = s,
            calendar = inp.calendar,
            month = inp.month,
            selectedDay = inp.selectedDay,
            filter = inp.filter,
            weeks = groupItemsByWeek(items, s.firstDayOfWeek),
            days = items.groupBy { Fmt.localDate(it.startedAt, it.zoneId) }.mapValues { (_, v) -> v.map { it.category }.toSet() },
            dayItems = inp.selectedDay?.let { d -> items.filter { Fmt.localDate(it.startedAt, it.zoneId) == d } }.orEmpty(),
            burnt = kcal,
            eaten = food.takeIf { inp.selectedDay != null },
            loading = false,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HistoryUiState())

    fun toggleCalendar() = input.update { it.copy(calendar = !it.calendar) }

    fun shiftMonth(delta: Long) = input.update { it.copy(month = it.month.plusMonths(delta), selectedDay = null) }

    fun selectDay(d: LocalDate) = input.update { it.copy(selectedDay = if (it.selectedDay == d) null else d) }

    fun setFilter(f: HistoryFilter) = input.update { it.copy(filter = f) }

    companion object {
        fun groupByWeek(rows: List<SessionSummaryRow>, firstDay: DayOfWeek): List<WeekGroup> =
            groupItemsByWeek(rows.map { HistoryItem.Session(it) }, firstDay)

        fun groupItemsByWeek(items: List<HistoryItem>, firstDay: DayOfWeek): List<WeekGroup> =
            items.sortedByDescending { it.startedAt }
                .groupBy { Fmt.localDate(it.startedAt, it.zoneId).with(TemporalAdjusters.previousOrSame(firstDay)) }
                .map { (week, list) -> WeekGroup(week, list) }

        fun decodeRoute(encoded: String): List<TrackPoint> =
            runCatching { Polyline.decode(encoded).map { (lat, lon) -> TrackPoint(0, lat, lon, 0, null) } }.getOrDefault(emptyList())
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(onOpenSession: (Long) -> Unit, onOpenRun: (Long) -> Unit, vm: HistoryViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val open: (HistoryItem) -> Unit = {
        when (it) {
            is HistoryItem.Session -> onOpenSession(it.row.id)
            is HistoryItem.Run -> onOpenRun(it.activity.id)
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("History") },
                actions = {
                    IconButton(onClick = vm::toggleCalendar) {
                        Icon(
                            if (state.calendar) Icons.AutoMirrored.Filled.List else Icons.Default.CalendarMonth,
                            contentDescription = if (state.calendar) "Show list" else "Show calendar",
                        )
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
                // Scrolls sideways when the chips don't fit (narrow phone, large font) instead of wrapping their labels.
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HistoryFilter.entries.forEach { f ->
                        FilterChip(
                            selected = state.filter == f,
                            onClick = { vm.setFilter(f) },
                            label = { Text(f.label, maxLines = 1, softWrap = false) },
                            leadingIcon = if (f != HistoryFilter.ALL) {
                                { Box(Modifier.size(8.dp).clip(CircleShape).background(categoryColor(f))) }
                            } else {
                                null
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
            }
            if (!state.loading && state.weeks.isEmpty()) {
                item { EmptyState("Nothing here yet", "Finished workouts, cardio and runs show up here, grouped by week.") }
            }
            if (state.calendar) {
                item { MonthCalendar(state, vm) }
                state.eaten?.let { item { Text("Food: $it", Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) } }
                items(state.dayItems, key = { it.key }) { item ->
                    HistoryRow(item, state.settings, state.burnt[item.key], onClick = { open(item) })
                    HorizontalDivider()
                }
            } else {
                state.weeks.forEach { week ->
                    item(key = "w${week.weekStart}") {
                        val fmt = DateTimeFormatter.ofPattern("d MMM")
                        val sessions = week.items.filterIsInstance<HistoryItem.Session>()
                        val volume = sessions.sumOf { it.row.volumeKg ?: 0.0 }
                        val distance = sessions.sumOf { it.row.distanceM ?: 0.0 } +
                            week.items.filterIsInstance<HistoryItem.Run>().sumOf { it.activity.distanceM }
                        SectionHeader(
                            listOfNotNull(
                                "Week of ${week.weekStart.format(fmt)}",
                                Fmt.count(week.items.size, "activity", "activities"),
                                volume.takeIf { it > 0 }?.let { Fmt.volume(it, state.settings.unitWeight) },
                                distance.takeIf { it > 0 }?.let { Units.formatDistance(it, state.settings.unitDistance, withUnit = true) },
                            ).joinToString(" · "),
                        )
                    }
                    items(week.items, key = { it.key }) { item ->
                        HistoryRow(item, state.settings, state.burnt[item.key], onClick = { open(item) })
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun categoryColor(f: HistoryFilter): Color = when (f) {
    HistoryFilter.GYM, HistoryFilter.ALL -> MaterialTheme.colorScheme.primary
    HistoryFilter.CARDIO -> MaterialTheme.colorScheme.tertiary
    HistoryFilter.RUNS -> MaterialTheme.colorScheme.secondary
}

@Composable
private fun HistoryRow(item: HistoryItem, settings: AppSettings, burnt: String?, onClick: () -> Unit) {
    when (item) {
        is HistoryItem.Session -> SessionRow(item.row, settings, burnt, onClick)
        is HistoryItem.Run -> RunRow(item, settings, burnt, onClick)
    }
}

@Composable
private fun RunRow(item: HistoryItem.Run, settings: AppSettings, burnt: String?, onClick: () -> Unit) {
    val a = item.activity
    val unit = settings.unitDistance
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (item.route.size >= 2) {
                RouteCanvas(item.route, Modifier.fillMaxSize().padding(6.dp), strokeDp = 2f)
            } else {
                Icon(Icons.AutoMirrored.Filled.DirectionsRun, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(a.type.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(
                    Fmt.shortDate(a.startedAt, a.zoneId),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            val speed = a.type == ActivityType.RIDE
            Text(
                listOfNotNull(
                    Units.formatDistance(a.distanceM, unit, withUnit = true),
                    Fmt.duration(a.movingTimeSec),
                    if (speed) {
                        Units.formatSpeed(Pace.kmh(a.movingTimeSec.toDouble(), a.distanceM), unit)
                    } else {
                        Units.formatPace(a.avgPaceSecPerKm, unit)
                    },
                    burnt,
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
            a.notes?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SessionRow(row: SessionSummaryRow, settings: AppSettings, burnt: String?, onClick: () -> Unit) {
    val cardio = row.kind == SessionKind.CARDIO
    Column(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (cardio) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(categoryColor(HistoryFilter.CARDIO)))
                Spacer(Modifier.size(8.dp))
            }
            Text(
                row.name,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                Fmt.shortDate(row.startedAt, row.zoneId),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        val summary = if (cardio) {
            val name = row.exerciseNames.orEmpty()
            listOfNotNull(
                row.distanceM?.let { Units.formatDistance(it, settings.unitDistance, withUnit = true) },
                row.cardioSec?.let { Fmt.duration(it.toLong()) },
                cardioPaceText(name, row.cardioSec, row.distanceM, settings.unitDistance).ifEmpty { null },
            )
        } else {
            listOfNotNull(
                row.endedAt?.let { Fmt.duration((it - row.startedAt) / 1000) },
                Fmt.count(row.setCount, "set"),
                Fmt.volume(row.volumeKg ?: 0.0, settings.unitWeight),
                row.distanceM?.takeIf { it > 0 }?.let { Units.formatDistance(it, settings.unitDistance, withUnit = true) },
            )
        }
        Text((summary + listOfNotNull(burnt)).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        if (!cardio) {
            row.exerciseNames?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun MonthCalendar(state: HistoryUiState, vm: HistoryViewModel) {
    val month = state.month
    val firstDay = state.settings.firstDayOfWeek
    Column(Modifier.padding(horizontal = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = {
                vm.shiftMonth(-1)
            }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous month") }
            Text(
                month.format(DateTimeFormatter.ofPattern("MMMM yyyy")),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
            )
            IconButton(onClick = {
                vm.shiftMonth(1)
            }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next month") }
        }
        val days = (0 until 7).map { firstDay.plus(it.toLong()) }
        val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
        Row {
            days.forEach { d ->
                Text(
                    d.getDisplayName(java.time.format.TextStyle.NARROW, locale),
                    Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val start = month.atDay(1).with(TemporalAdjusters.previousOrSame(firstDay))
        val cells = generateSequence(start) { it.plusDays(1) }.takeWhile { it <= month.atEndOfMonth() || it.dayOfWeek != firstDay }.toList()
        cells.chunked(7).forEach { week ->
            Row {
                week.forEach { day ->
                    val inMonth = YearMonth.from(day) == month
                    val selected = day == state.selectedDay
                    Box(
                        Modifier.weight(1f).aspectRatio(1f).padding(2.dp).clip(CircleShape)
                            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
                            .clickable(enabled = inMonth) { vm.selectDay(day) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Text(
                                day.dayOfMonth.toString(),
                                color = if (inMonth) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            state.days[day]?.let { kinds ->
                                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    kinds.sortedBy { it.ordinal }.forEach { k ->
                                        Box(Modifier.size(6.dp).clip(CircleShape).background(categoryColor(k)))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (state.selectedDay == null) {
            TextButton(onClick = {}, enabled = false) { Text("Tap a day to see what you did") }
        }
    }
}

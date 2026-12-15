package app.ironlog.ui.steps

import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.health.HealthConnectSteps
import app.ironlog.data.health.StepsStatus
import app.ironlog.data.repo.StepsRepository
import app.ironlog.data.repo.StepsState
import app.ironlog.domain.calc.StepStats
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.ColumnChart
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.food.FoodFmt
import app.ironlog.ui.home.Stat
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class StepsViewModel @Inject constructor(private val steps: StepsRepository) : ViewModel() {
    val state: StateFlow<StepsState?> = steps.state.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    suspend fun sync() = steps.sync()

    fun onPermission(granted: Boolean) = viewModelScope.launch {
        if (granted) steps.setHidden(false)
        steps.sync()
    }

    fun hide() = viewModelScope.launch { steps.setHidden(true) }
}

/** Runs [sync] now and every minute while the screen is in front (the phone writes its count about once a minute). */
@Composable
fun KeepStepsFresh(sync: suspend () -> Unit) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                sync()
                delay(REFRESH_MS)
            }
        }
    }
}

private const val REFRESH_MS = 60_000L

/** Asks for the step permission; calls [onRefused] when it isn't given (Android stops asking after two refusals). */
@Composable
private fun rememberStepPermission(vm: StepsViewModel, onRefused: () -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
        val ok = HealthConnectSteps.PERMISSION in granted
        vm.onPermission(ok)
        if (!ok) onRefused()
    }
    return { launcher.launch(setOf(HealthConnectSteps.PERMISSION)) }
}

/** Home: today's steps, or an offer to count them. Nothing on phones that can't. */
@Composable
fun StepsHomeRow(onOpen: () -> Unit, vm: StepsViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    KeepStepsFresh(vm::sync)
    val ask = rememberStepPermission(vm, onRefused = onOpen)
    val s = state ?: return
    when (s.status) {
        StepsStatus.READY -> Row(
            Modifier.fillMaxWidth().clickable(onClickLabel = "Show steps per day", onClick = onOpen)
                .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Label("Steps today")
                Text(FoodFmt.grouped(s.todaySteps), style = MaterialTheme.typography.titleMedium)
            }
            StepStats.average(s.days, s.today, WEEK)?.let { Label("7-day average ${FoodFmt.grouped(it)}") }
        }
        StepsStatus.NO_PERMISSION -> if (!s.hidden) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Label("Steps")
                Text("Your phone can count your steps all day.", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = ask, modifier = Modifier.heightIn(min = 48.dp)) { Text("Count my steps") }
                    TextButton(onClick = { vm.hide() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Not now") }
                }
            }
        }
        StepsStatus.UNSUPPORTED, StepsStatus.UPDATE_NEEDED, null -> Unit
    }
}

@Composable
private fun Label(text: String) =
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

private const val WEEK = 7
private const val MONTH = 30
private const val QUARTER = 90
private val WeekDay = DateTimeFormatter.ofPattern("EEE d")
private val MonthDay = DateTimeFormatter.ofPattern("MMM d")

/** Steps per day, with averages; also where counting is turned on, or explained when the phone can't. */
@Composable
fun StepsScreen(onBack: () -> Unit, vm: StepsViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    var range by rememberSaveable { mutableIntStateOf(WEEK) }
    KeepStepsFresh(vm::sync)
    Scaffold(topBar = { BackTopBar("Steps", onBack) }) { padding ->
        val s = state ?: return@Scaffold
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (s.status != StepsStatus.READY) item { TurnOn(s.status, vm) }
            if (s.status == StepsStatus.READY || s.days.isNotEmpty()) {
                item { Numbers(s) }
                if (s.days.isEmpty()) {
                    item {
                        Text(
                            "Nothing counted yet. Walk a little with the phone; the first steps can take a few minutes to show.",
                            Modifier.padding(16.dp, 8.dp),
                        )
                    }
                } else {
                    item {
                        Row(Modifier.padding(16.dp, 16.dp, 16.dp, 0.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(WEEK, MONTH, QUARTER).forEach { r ->
                                FilterChip(r == range, { range = r }, { Text("$r days") }, Modifier.heightIn(min = 48.dp))
                            }
                        }
                    }
                    item { DailyChart(s, range) }
                }
                item { Note() }
            }
            if (s.days.isNotEmpty()) item { SectionHeader("Days") }
            items(s.days.entries.sortedByDescending { it.key }, key = { it.key.toString() }) { (date, steps) ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(FoodFmt.day(date, s.today), Modifier.weight(1f))
                    Text(FoodFmt.grouped(steps))
                }
            }
        }
    }
}

@Composable
private fun Numbers(s: StepsState) {
    fun avg(n: Int) = StepStats.average(s.days, s.today, n)?.let(FoodFmt::grouped) ?: "–"
    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Stat("Today", FoodFmt.grouped(s.todaySteps))
        Stat("7-day average", avg(WEEK))
        Stat("30-day average", avg(MONTH))
    }
}

@Composable
private fun DailyChart(s: StepsState, range: Int) {
    val dates = remember(s.today, range) { (range - 1 downTo 0).map { s.today.minusDays(it.toLong()) } }
    val values = remember(dates, s.days) { dates.map { (s.days[it] ?: 0).toDouble() } }
    val format = if (range == WEEK) WeekDay else MonthDay
    ColumnChart(
        values,
        xLabel = remember(dates) { { i: Int -> dates.getOrNull(i)?.format(format).orEmpty() } },
        yLabel = { FoodFmt.grouped(it.roundToInt()) },
        markerLabel = { i -> dates.getOrNull(i)?.let { s.days[it] }?.let { "${FoodFmt.grouped(it)} steps" } ?: "no count" },
        modifier = Modifier.fillMaxWidth().padding(8.dp).height(220.dp),
    )
}

@Composable
private fun Note() = Text(
    "Counted by the phone itself, also while IronLog is closed. Steps without the phone on you aren't counted, and the number can " +
        "run a few minutes behind. Averages use full days only. Steps don't change your calories or your food target.",
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(16.dp, 8.dp),
)

@Composable
private fun TurnOn(status: StepsStatus?, vm: StepsViewModel) {
    val context = LocalContext.current
    var refused by remember { mutableStateOf(false) }
    val ask = rememberStepPermission(vm) { refused = true }
    val text = when (status) {
        null -> return
        StepsStatus.UNSUPPORTED -> "This phone can't count steps for IronLog: that needs Android 14 or newer."
        StepsStatus.UPDATE_NEEDED ->
            "Counting steps needs a newer system update. In your phone's settings, search for \"Google Play system update\", install it " +
                "and restart the phone."
        else ->
            "Your phone can count your steps all day, also while IronLog is closed. It doesn't need a notification, and the count " +
                "stays on your phone. IronLog asks to read your steps, nothing else."
    }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(text)
        if (status == StepsStatus.NO_PERMISSION) {
            BigButton("Count my steps", onClick = ask, modifier = Modifier.fillMaxWidth())
            if (refused) {
                Text("Steps weren't allowed. If Android no longer asks, allow it in Health Connect → App permissions → IronLog → Steps.")
                OutlinedButton(
                    onClick = { runCatching { context.startActivity(HealthConnectClient.getHealthConnectManageDataIntent(context)) } },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text("Open Health Connect") }
            }
        }
    }
}

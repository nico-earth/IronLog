package app.ironlog.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ironlog.data.repo.NextDay
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.BodyMetricType
import app.ironlog.domain.model.DistanceUnit
import app.ironlog.domain.model.ProgramDayType
import app.ironlog.domain.model.ScheduleMode
import app.ironlog.domain.model.WeightUnit
import app.ironlog.ui.body.LogMetricSheet
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.EmptyState
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.food.FoodSnacks
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.format.MetricText
import app.ironlog.ui.settings.QrCodeDialog
import app.ironlog.ui.steps.StepsHomeRow
import app.ironlog.ui.theme.NumberStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenWorkout: (Long) -> Unit,
    onOpenRoutine: (Long) -> Unit,
    onNewRoutine: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPrograms: () -> Unit,
    onStartRun: (programDayId: Long?) -> Unit,
    onOpenLiveRun: () -> Unit,
    onLogCardio: (programDayId: Long?) -> Unit,
    onOpenSteps: () -> Unit,
    onOpenFood: () -> Unit,
    onScanFood: (slotId: Long, date: java.time.LocalDate) -> Unit,
    vm: HomeViewModel = hiltViewModel(),
    food: HomeFoodViewModel = hiltViewModel(),
) {
    val snackbar = remember { SnackbarHostState() }
    FoodSnacks(food.messages, snackbar)
    val state by vm.state.collectAsStateWithLifecycle()
    var loggingWeight by remember { mutableStateOf(false) }
    var showQr by remember { mutableStateOf(false) }
    if (showQr) QrCodeDialog(state.settings.userId, onDismiss = { showQr = false }, onOpenSettings = onOpenSettings)
    if (loggingWeight) {
        LogMetricSheet(
            type = BodyMetricType.WEIGHT,
            settings = state.settings,
            last = state.latestWeight?.value,
            onSave = {
                loggingWeight = false
                vm.logWeight(it)
            },
            onBodyUnit = vm::setBodyUnit,
            onDismiss = { loggingWeight = false },
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("IronLog", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = { showQr = true }) { Icon(Icons.Default.QrCode2, contentDescription = "Show QR code") }
                    IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, contentDescription = "Settings") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)
        ) {
            state.inProgress?.let { s ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                    ) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Workout in progress", style = MaterialTheme.typography.titleMedium)
                                Text("${s.name} · started ${Fmt.time(s.startedAt)}", style = MaterialTheme.typography.bodyMedium)
                            }
                            Button(onClick = { onOpenWorkout(s.id) }, modifier = Modifier.heightIn(min = 56.dp)) { Text("Resume") }
                        }
                    }
                }
            }
            state.run?.let { r ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                    ) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${r.type.label} in progress", style = MaterialTheme.typography.titleMedium)
                                Text("Started ${Fmt.time(r.startedAt)}", style = MaterialTheme.typography.bodyMedium)
                            }
                            Button(onClick = onOpenLiveRun, modifier = Modifier.heightIn(min = 56.dp)) { Text("Open") }
                        }
                    }
                }
            }
            item {
                val next = state.next
                if (next != null) {
                    NextUpCard(
                        next = next,
                        routineName = state.nextRoutineName,
                        onStart = { vm.start(next.day.routineId, next.day.id, onOpenWorkout) },
                        onStartRun = { onStartRun(next.day.id) },
                        onLogCardio = { onLogCardio(next.day.id) },
                        onAdvance = { vm.advance(next.programId) },
                        onPickDay = { vm.pickDay(next.programId, it) },
                        onEditProgram = onOpenPrograms,
                    )
                } else if (!state.loading) {
                    Card(Modifier.fillMaxWidth().padding(16.dp)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("No active program", style = MaterialTheme.typography.titleMedium)
                            Text("Build a rotation of workout, cardio and rest days.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedButton(onClick = onOpenPrograms) { Text("Programs") }
                        }
                    }
                }
            }
            item {
                BigButton(
                    text = if (state.inProgress == null) "Start empty workout" else "Open current workout",
                    icon = Icons.Default.PlayArrow,
                    onClick = { state.inProgress?.let { onOpenWorkout(it.id) } ?: vm.start(null, null, onOpenWorkout) },
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }
            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { if (state.run != null) onOpenLiveRun() else onStartRun(null) },
                        modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.DirectionsRun, contentDescription = null)
                        Spacer(Modifier.size(8.dp))
                        Text(if (state.run != null) "Open run" else "Start run")
                    }
                    OutlinedButton(onClick = { onLogCardio(null) }, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.size(8.dp))
                        Text("Log cardio")
                    }
                }
            }
            item {
                WeekRow(
                    state.week.sessions,
                    state.week.sets,
                    Fmt.volume(state.week.volumeKg, state.settings.unitWeight),
                    Units.formatDistance(state.week.distanceM, state.settings.unitDistance, withUnit = true),
                )
            }
            if (!state.loading && state.settings.food.tabEnabled) {
                item { HomeFoodCard(food, state.settings.food.energyUnit, onOpenFood, onScanFood) }
            }
            item { StepsHomeRow(onOpenSteps) }
            item { BodyWeightRow(state, onLog = { loggingWeight = true }) }
            item {
                SectionHeader("Routines") {
                    TextButton(onClick = onNewRoutine) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Text("New")
                    }
                }
            }
            if (!state.loading && state.routines.isEmpty()) {
                item { EmptyState("No routines yet", "Create one, or start an empty workout and add exercises as you go.") }
            }
            items(state.routines, key = { it.id }) { r ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { onOpenRoutine(r.id) }.padding(start = 16.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(r.name, style = MaterialTheme.typography.titleMedium)
                        val last = r.lastPerformedAt?.let { " · last ${Fmt.ago(it)}" }.orEmpty()
                        Text(
                            "${Fmt.count(r.exerciseCount, "exercise")}$last",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledIconButton(onClick = { vm.start(r.id, null, onOpenWorkout) }, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "Start ${r.name}")
                    }
                }
            }
        }
    }
}

@Composable
private fun NextUpCard(
    next: NextDay,
    routineName: String?,
    onStart: () -> Unit,
    onStartRun: () -> Unit,
    onLogCardio: () -> Unit,
    onAdvance: () -> Unit,
    onPickDay: (Int) -> Unit,
    onEditProgram: () -> Unit,
) {
    var pickOpen by remember { mutableStateOf(false) }
    val day = next.day
    Card(Modifier.fillMaxWidth().padding(16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(next.programName, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            val weekdays = next.mode == ScheduleMode.WEEKDAYS
            Text(
                when {
                    !weekdays -> "Next: ${day.label} · day ${next.index + 1}/${next.count}"
                    next.isToday -> "Today: ${day.label}"
                    else -> "Rest today"
                },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            if (weekdays && !next.isToday) {
                val whenText = if (next.daysUntil == 1) "tomorrow" else "in ${next.daysUntil} days"
                Text("Next: ${day.label} $whenText", color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (day.type == ProgramDayType.ROUTINE && day.routineId != null) {
                    OutlinedButton(onClick = onStart, modifier = Modifier.heightIn(min = 48.dp)) { Text("Start ${day.label} anyway") }
                }
                return@Column
            }
            when (day.type) {
                ProgramDayType.ROUTINE -> {
                    if (day.routineId != null) {
                        routineName?.takeIf { it != day.label }?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        BigButton(
                            "Start ${day.label}",
                            onClick = onStart,
                            icon = Icons.Default.PlayArrow,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        Text("This day has no routine. Pick one in the program editor.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton(onClick = onEditProgram) { Text("Edit program") }
                    }
                }
                ProgramDayType.CARDIO, ProgramDayType.RUN -> {
                    // F3.4a: Start offers a GPS run or a manual cardio entry, both prefilled with the day's plan.
                    // Either one advances the program when it is saved.
                    day.cardioPlan?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    val runFirst = day.type == ProgramDayType.RUN
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (runFirst) {
                            BigButton(
                                "Start run",
                                onClick = onStartRun,
                                icon = Icons.AutoMirrored.Filled.DirectionsRun,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = onLogCardio, modifier = Modifier.weight(1f).heightIn(min = 64.dp)) {
                                Text("Log cardio")
                            }
                        } else {
                            BigButton("Log cardio", onClick = onLogCardio, icon = Icons.Default.Add, modifier = Modifier.weight(1f))
                            OutlinedButton(onClick = onStartRun, modifier = Modifier.weight(1f).heightIn(min = 64.dp)) { Text("Start run") }
                        }
                    }
                }
                ProgramDayType.REST -> {
                    Text("Rest day. Recover well.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!weekdays) BigButton("Mark done", onClick = onAdvance, modifier = Modifier.fillMaxWidth())
                }
            }
            // Weekday mode: the calendar decides the day, so there is no pointer to skip or move.
            if (!weekdays) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (day.type != ProgramDayType.REST) TextButton(onClick = onAdvance) { Text("Skip day") }
                    Box {
                        TextButton(onClick = { pickOpen = true }) { Text("Pick another day") }
                        DropdownMenu(expanded = pickOpen, onDismissRequest = { pickOpen = false }) {
                            next.days.forEachIndexed { i, d ->
                                DropdownMenuItem(
                                    text = { Text("${i + 1}. ${d.label}" + if (i == next.index) "  (current)" else "") },
                                    onClick = {
                                        pickOpen = false
                                        onPickDay(i)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BodyWeightRow(state: HomeUiState, onLog: () -> Unit) {
    val w = state.latestWeight
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Body weight", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                w?.let { "${MetricText.format(BodyMetricType.WEIGHT, it.value, state.settings)} · ${shortDay(it.date)}" }
                    ?: "Not logged yet",
                style = MaterialTheme.typography.titleMedium,
            )
        }
        OutlinedButton(onClick = onLog, modifier = Modifier.heightIn(min = 48.dp)) { Text("Log weight") }
    }
}

@Composable
private fun WeekRow(sessions: Int, sets: Int, volume: String, distance: String) {
    Column(Modifier.padding(top = 8.dp)) {
        SectionHeader("This week")
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Stat("Workouts", sessions.toString())
            Stat("Sets", sets.toString())
            Stat("Volume", volume)
            Stat("Distance", distance)
        }
    }
}

@Composable
fun Stat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = NumberStyle)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun OnboardingScreen(onDone: () -> Unit, vm: OnboardingViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    Scaffold { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Welcome to IronLog", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text("Two quick choices. Everything stays on this phone.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            SectionHeader("Lifting & body weight", Modifier.padding(top = 8.dp))
            UnitChoice(WeightUnit.entries.map { it.label }, state.weight.ordinal) { vm.setWeight(WeightUnit.entries[it]) }
            SectionHeader("Running distance")
            UnitChoice(DistanceUnit.entries.map { it.label }, state.distance.ordinal) { vm.setDistance(DistanceUnit.entries[it]) }
            Spacer(Modifier.weight(1f))
            BigButton(
                "Use starter program (Chest · Back · Cardio · Legs)",
                onClick = { vm.finish(useStarterProgram = true, onDone) },
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                onClick = { vm.finish(useStarterProgram = false, onDone) },
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            ) { Text("Build my own") }
            Text(
                "Coming from Jefit? Import your history in Settings → Backup & import.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun UnitChoice(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        labels.forEachIndexed { i, l ->
            Row(
                Modifier.heightIn(min = 48.dp).selectable(selected = i == selected, onClick = {
                    onSelect(i)
                }, role = Role.RadioButton).padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = i == selected, onClick = null)
                Text(l, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

private fun shortDay(iso: String): String =
    runCatching { java.time.LocalDate.parse(iso).format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM")) }.getOrDefault(iso)

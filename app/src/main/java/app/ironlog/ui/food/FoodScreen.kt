package app.ironlog.ui.food

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ironlog.data.db.FoodLogEntity
import app.ironlog.data.food.typed
import app.ironlog.data.repo.Burn
import app.ironlog.data.repo.BurnRef
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.model.EnergyUnit
import app.ironlog.domain.model.FoodSettings
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.text
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.steps.KeepStepsFresh
import java.time.LocalDate
import kotlin.math.roundToInt

/** Where the diary can go. */
class FoodNav(
    val openPicker: (slotId: Long, date: LocalDate, recipes: Boolean) -> Unit,
    val openFood: (Long) -> Unit,
    val openTemplates: () -> Unit,
    val openTargets: () -> Unit,
    val openSlots: () -> Unit,
    val openCharts: () -> Unit,
    val openExercise: (BurnRef) -> Unit,
    val openSteps: () -> Unit,
    val openPhotoEstimate: (slotId: Long, date: LocalDate) -> Unit,
)

/** Food tab (MEAL-LOGGER-SPEC F-S1): day navigation, rings, one card per meal. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FoodScreen(nav: FoodNav, vm: FoodViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val dialog by vm.dialog.collectAsStateWithLifecycle()
    val photoEstimates by vm.photoEstimates.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf(false) }
    var copyingDay by remember { mutableStateOf(false) }
    var week by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    FoodSnacks(vm.messages, snackbar)
    LifecycleResumeEffect(Unit) {
        vm.resumed()
        onPauseOrDispose {}
    }
    KeepStepsFresh(vm::syncSteps)
    BackHandler(week) { week = false }
    BackHandler(selected.isNotEmpty()) { vm.onEvent(FoodEvent.ClearSelection) }
    Scaffold(
        topBar = {
            if (selected.isEmpty()) {
                TopAppBar(title = { Text("Food") }, actions = {
                    TextButton(onClick = { week = !week }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (week) "Day" else "Week") }
                    IconButton(onClick = nav.openCharts) { Icon(Icons.Default.BarChart, contentDescription = "Nutrition charts") }
                    if (!week) DayMenu(s, nav, vm::onEvent, onCopyFrom = { copyingDay = true })
                })
            } else {
                SelectionBar(selected, vm::onEvent)
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (week) {
            WeekPane(s.date, padding, onOpenDay = {
                vm.onEvent(FoodEvent.ShowDate(it))
                week = false
            })
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 24.dp)) {
            item { DateBar(s, onEvent = vm::onEvent, onPick = { picking = true }) }
            if (s.date == s.today) item(key = "checkin") { CheckInCard() }
            item { Totals(s, nav.openTargets, vm::onEvent) }
            if (s.exercise.isNotEmpty() || s.steps != null) item(key = "exercise") { ExerciseCard(s, nav) }
            items(s.slots, key = { it.slot.id }) { slot ->
                val photo = { nav.openPhotoEstimate(slot.slot.id, s.date) }
                SlotCard(slot, s, selected, nav, photo.takeIf { photoEstimates }, vm::onEvent)
            }
        }
    }
    if (picking) DayPickerDialog(s.date, "Show", { vm.onEvent(FoodEvent.ShowDate(it)) }) { picking = false }
    if (copyingDay) DayPickerDialog(s.date.minusDays(1), "Copy", { vm.onEvent(FoodEvent.CopyDay(it)) }) { copyingDay = false }
    dialog?.let { FoodDialogs(it, s, vm, nav) }
}

@Composable
private fun DayMenu(s: FoodUiState, nav: FoodNav, onEvent: (FoodEvent) -> Unit, onCopyFrom: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Day menu") }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
        @Composable
        fun entry(
            text: String,
            enabled: Boolean = true,
            action: () -> Unit
        ) = DropdownMenuItem(text = { Text(text) }, enabled = enabled, onClick = {
            open = false
            action()
        })
        entry("Copy whole day from the day before") { onEvent(FoodEvent.CopyDay(s.date.minusDays(1))) }
        entry("Copy whole day from a date…") { onCopyFrom() }
        entry("Clear day", enabled = !s.isEmpty) { onEvent(FoodEvent.ClearDay) }
        entry("Nutrition charts") { nav.openCharts() }
        entry(if (s.settings.macroPies) "Hide macro pies" else "Show macro pies") { onEvent(FoodEvent.MacroPies(!s.settings.macroPies)) }
        entry("Templates") { nav.openTemplates() }
        entry("Targets") { nav.openTargets() }
        entry("Meals") { nav.openSlots() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionBar(selected: Set<Long>, onEvent: (FoodEvent) -> Unit) {
    val ids = selected.toList()
    TopAppBar(
        title = { Text("${ids.size}") },
        navigationIcon = {
            IconButton(onClick = { onEvent(FoodEvent.ClearSelection) }) { Icon(Icons.Default.Close, contentDescription = "Stop selecting") }
        },
        actions = {
            @Composable
            fun action(icon: ImageVector, label: String, e: FoodEvent) =
                IconButton(onClick = { onEvent(e) }) { Icon(icon, contentDescription = label) }
            action(Icons.Default.SwapVert, "Move to another meal", FoodEvent.Show(FoodDialog.MoveOrCopy(ids, copy = false)))
            action(Icons.Default.ContentCopy, "Copy", FoodEvent.Show(FoodDialog.MoveOrCopy(ids, copy = true)))
            action(Icons.Default.BookmarkAdd, "Save as template", FoodEvent.Show(FoodDialog.SaveTemplate(ids, null)))
            action(Icons.Default.Delete, "Delete", EntryEvent.Delete(ids))
        },
    )
}

@Composable
private fun DateBar(s: FoodUiState, onEvent: (FoodEvent) -> Unit, onPick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onEvent(FoodEvent.PreviousDay) }, modifier = Modifier.size(56.dp)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous day")
        }
        TextButton(onClick = onPick, modifier = Modifier.weight(1f).height(56.dp)) {
            Text(FoodFmt.day(s.date, s.today), style = MaterialTheme.typography.titleMedium)
        }
        IconButton(onClick = { onEvent(FoodEvent.NextDay) }, modifier = Modifier.size(56.dp)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next day")
        }
    }
    DayTypeChip(s.dayTarget, s.settings.energyUnit, { onEvent(FoodEvent.SetDayType(it)) }, Modifier.padding(start = 16.dp))
}

@Composable
private fun FoodCard(content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) { content() }
}

/** Calories and protein rings, carbs and fat bars (N1.2). Over target stays neutral: a bulk wants to hit or beat it. */
@Composable
private fun Totals(s: FoodUiState, onTargets: () -> Unit, onEvent: (FoodEvent) -> Unit) = FoodCard {
    val t = s.target
    val unit = s.settings.energyUnit
    val scale = if (unit == EnergyUnit.KCAL) 1.0 else FoodUnits.KJ_PER_KCAL
    Row(Modifier.fillMaxWidth().padding(16.dp, 16.dp, 16.dp, 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        Ring("Calories", s.total.kcal * scale, t?.kcal?.times(scale), if (unit == EnergyUnit.KCAL) "" else " kJ")
        Ring("Protein", s.total.proteinG, t?.proteinG, " g")
    }
    Row(Modifier.fillMaxWidth().padding(16.dp, 4.dp, 16.dp, 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Bar("Carbs", s.total.carbsG, t?.carbsG)
        Bar("Fat", s.total.fatG, t?.fatG)
    }
    if (s.settings.showExtraNutrients) {
        val extras = FoodFmt.extras(s.total)
        if (extras.isNotEmpty()) {
            Text(
                extras,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp, 0.dp, 16.dp, 12.dp),
            )
        }
    }
    if (!s.isEmpty) {
        TextButton(
            onClick = { onEvent(FoodEvent.Show(FoodDialog.Nutrition(FoodFmt.day(s.date, s.today), s.slots.flatMap { it.entries }))) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text("All nutrients") }
    }
    if (s.loaded && t == null) {
        Text(
            "No daily targets yet. Answer a few questions and IronLog suggests calories, protein, fat and carbs, with the reasons.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        BigButton("Set targets", onTargets, Modifier.fillMaxWidth().padding(16.dp))
    }
}

/** What was burnt that day. The target doesn't move: it already holds the usual training, spread over the week. */
@Composable
private fun ExerciseCard(s: FoodUiState, nav: FoodNav) = FoodCard {
    val unit = s.settings.energyUnit
    Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp, 16.dp, 4.dp)) {
        Text("Exercise", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        val known = s.exercise.mapNotNull { it.kcal }
        if (known.isNotEmpty()) {
            val about = if (s.exercise.any { it.own == null }) "≈ " else ""
            Text("$about${FoodFmt.energy(known.sum().toDouble(), unit)} burnt", style = MaterialTheme.typography.titleSmall)
        }
    }
    s.exercise.forEach { b -> ExerciseRow(b) { nav.openExercise(b.ref) } }
    s.steps?.let { StepsLine(it, nav.openSteps) }
    val inTarget = s.trainingInTarget
    if (inTarget != null && s.exercise.isNotEmpty()) {
        Text(
            if (inTarget >= MIN_TRAINING_KCAL) {
                val perDay = (inTarget / ROUND_KCAL).roundToInt() * ROUND_KCAL
                "Your target already includes about ${FoodFmt.energy(perDay.toDouble(), unit)} a day for training and " +
                    "moving around, rest days too."
            } else {
                "Your target includes hardly any training. If you train every week, check Activity in Targets."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp, 4.dp, 16.dp, 12.dp),
        )
    }
    val p = s.settings.profile
    if (s.exercise.isNotEmpty() && (p.birthYear == null || p.heightCm == null)) {
        TextButton(onClick = nav.openTargets, modifier = Modifier.heightIn(min = 48.dp).padding(horizontal = 4.dp)) {
            Text("Add your height and birth year for a better estimate")
        }
    }
}

private const val MIN_TRAINING_KCAL = 50.0
private const val ROUND_KCAL = 10

/** Steps have no calories here: walks and runs are counted above, and the target includes everyday moving around. */
@Composable
private fun StepsLine(steps: Int, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Steps", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(FoodFmt.grouped(steps), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ExerciseRow(b: Burn, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(b.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(Fmt.duration(b.seconds), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            b.text() ?: if (b.noWeight) "Log your weight" else "–",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
private fun Ring(label: String, value: Double, target: Double?, suffix: String) {
    val shown = FoodFmt.grouped(value.roundToInt())
    val left = target?.let { it.roundToInt() - value.roundToInt() }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.semantics(mergeDescendants = true) {
            contentDescription = "$label $shown${target?.let { " of ${it.roundToInt()}" }.orEmpty()}$suffix"
        },
    ) {
        Box(contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                progress = { if (target == null || target <= 0) 0f else (value / target).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.size(112.dp),
                strokeWidth = 9.dp,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("$shown$suffix", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                if (target != null) {
                    Text(
                        "of ${FoodFmt.grouped(target.roundToInt())}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.labelLarge)
        if (left != null) {
            Text(
                if (left >= 0) "${FoodFmt.grouped(left)}$suffix left" else "${FoodFmt.grouped(-left)}$suffix over",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RowScope.Bar(label: String, value: Double, target: Double?) {
    Column(Modifier.weight(1f)) {
        Row {
            Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            Text(
                "${value.roundToInt()}${target?.let { " / ${it.roundToInt()}" }.orEmpty()} g",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { if (target == null || target <= 0) 0f else (value / target).toFloat().coerceIn(0f, 1f) },
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
            drawStopIndicator = {},
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** A meal: entries, total, and Copy / Template / Add always in view (N1.3). */
@Composable
private fun SlotCard(
    slot: SlotUi,
    s: FoodUiState,
    selected: Set<Long>,
    nav: FoodNav,
    onPhoto: (() -> Unit)?,
    onEvent: (FoodEvent) -> Unit,
) = FoodCard {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(slot.slot.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        if (slot.entries.isNotEmpty()) {
            Text(
                FoodFmt.short(slot.total, s.settings.energyUnit),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "${slot.slot.name} menu") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                onPhoto?.let {
                    DropdownMenuItem(text = { Text("Estimate from photo") }, onClick = {
                        menu = false
                        it()
                    })
                }
                DropdownMenuItem(text = { Text("Log or create a recipe") }, onClick = {
                    menu = false
                    nav.openPicker(slot.slot.id, s.date, true)
                })
                DropdownMenuItem(text = { Text("All nutrients") }, enabled = slot.entries.isNotEmpty(), onClick = {
                    menu = false
                    onEvent(FoodEvent.Show(FoodDialog.Nutrition(slot.slot.name, slot.entries)))
                })
                DropdownMenuItem(text = { Text("Quick add calories") }, onClick = {
                    menu = false
                    onEvent(FoodEvent.Show(FoodDialog.QuickAdd(slot.slot.id)))
                })
                DropdownMenuItem(text = { Text("Save as template") }, enabled = slot.entries.isNotEmpty(), onClick = {
                    menu = false
                    onEvent(FoodEvent.Show(FoodDialog.SaveTemplate(slot.entries.map { it.id }, slot.slot)))
                })
            }
        }
    }
    if (s.settings.macroPies && slot.entries.isNotEmpty()) {
        MacroPieRow(
            slot.total,
            64.dp,
            Modifier.fillMaxWidth().clickable(onClickLabel = "All nutrients") {
                onEvent(FoodEvent.Show(FoodDialog.Nutrition(slot.slot.name, slot.entries)))
            }.padding(16.dp, 4.dp, 16.dp, 8.dp),
        )
    }
    slot.entries.forEach { e ->
        androidx.compose.runtime.key(e.id) { EntryRow(e, s.settings, e.id in selected, selected.isNotEmpty(), onEvent) }
    }
    slot.usual?.let { u ->
        FilledTonalButton(
            onClick = { onEvent(FoodEvent.LogUsual(slot)) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 56.dp),
        ) {
            Text(
                "Log usual ${slot.slot.name.lowercase()} · ${FoodFmt.short(u.values, s.settings.energyUnit)}",
                textAlign = TextAlign.Center
            )
        }
    }
    Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        slot.copyFrom?.let { from ->
            CardAction(FoodFmt.copyFrom(from, s.date, s.today), 1.3f) { onEvent(FoodEvent.CopySlot(slot)) }
        }
        CardAction("Template", 1f) { onEvent(FoodEvent.Show(FoodDialog.Templates(slot.slot))) }
        Button(
            onClick = { nav.openPicker(slot.slot.id, s.date, false) },
            modifier = Modifier.weight(0.9f).heightIn(min = 56.dp),
            contentPadding = PaddingValues(4.dp),
        ) { Text("+ Add", style = MaterialTheme.typography.titleSmall) }
    }
}

@Composable
private fun RowScope.CardAction(text: String, weight: Float, onClick: () -> Unit) {
    FilledTonalButton(onClick, Modifier.weight(weight).heightIn(min = 56.dp), contentPadding = PaddingValues(4.dp)) {
        Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center, maxLines = 2)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryRow(e: FoodLogEntity, s: FoodSettings, checked: Boolean, selecting: Boolean, onEvent: (FoodEvent) -> Unit) {
    val swipe = rememberSwipeToDismissBoxState()
    LaunchedEffect(swipe.currentValue) {
        if (swipe.currentValue == SwipeToDismissBoxValue.EndToStart) onEvent(EntryEvent.Delete(listOf(e.id)))
    }
    SwipeToDismissBox(
        state = swipe,
        enableDismissFromStartToEnd = false,
        gesturesEnabled = !selecting,
        backgroundContent = {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer).padding(end = 24.dp),
                contentAlignment = Alignment.CenterEnd,
            ) { Icon(Icons.Default.Delete, contentDescription = "Delete", tint = MaterialTheme.colorScheme.onErrorContainer) }
        },
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .background(if (checked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer)
                .combinedClickable(onClick = { onEvent(EntryEvent.TapEntry(e)) }, onLongClick = { onEvent(FoodEvent.ToggleSelect(e.id)) })
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selecting) Checkbox(checked, onCheckedChange = { onEvent(FoodEvent.ToggleSelect(e.id)) })
            Column(Modifier.weight(1f)) {
                Text(e.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    FoodUnits.amountText(e.typed(), e.measureLabel, s.measureSystem),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = 8.dp)) {
                Text(FoodFmt.energy(e.kcal, s.energyUnit), style = MaterialTheme.typography.bodyMedium)
                Text(
                    "${e.proteinG.roundToInt()} g P",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

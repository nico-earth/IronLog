package app.ironlog.ui.food

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.food.CheckInState
import app.ironlog.data.food.DayTarget
import app.ironlog.data.food.DiaryRepository
import app.ironlog.data.food.TargetRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.CheckIn
import app.ironlog.domain.calc.DayType
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.calc.RestingEnergy
import app.ironlog.domain.calc.Units
import app.ironlog.domain.calc.WeeklyCheckIn
import app.ironlog.domain.model.AppSettings
import app.ironlog.domain.model.EnergyUnit
import app.ironlog.domain.model.TargetOrigin
import app.ironlog.domain.model.TrainingDayMode
import app.ironlog.domain.model.WeightUnit
import app.ironlog.ui.components.ChoiceField
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.components.SwitchRow
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Weekly check-in (N7.5) and lifting-day targets (N7.4): the diary's card and the switches on the Targets page. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CheckInViewModel @Inject constructor(
    private val targets: TargetRepository,
    private val diary: DiaryRepository,
    private val settings: SettingsRepository,
    private val messages: FoodMessages,
) : ViewModel() {
    private val today = MutableStateFlow(targets.today())

    private fun <T> keep(flow: kotlinx.coroutines.flow.Flow<T>, first: T): StateFlow<T> =
        flow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), first)

    /** To show on the diary; null = nothing due. */
    val due: StateFlow<CheckInState?> = keep(today.flatMapLatest { targets.dueCheckIn(it) }, null)

    /** The numbers as they are, due or not. */
    val now: StateFlow<CheckInState?> = keep(today.flatMapLatest { targets.checkIn(it) }, null)
    val week: StateFlow<Map<LocalDate, DayTarget>> = keep(today.flatMapLatest { targets.week(it) }, emptyMap())
    val app: StateFlow<AppSettings?> = keep(settings.settings, null)

    fun resumed() {
        today.value = targets.today()
    }

    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    fun tomorrow() = run { targets.remindTomorrow() }

    fun keepTarget(c: CheckInState) = run { targets.answered(c) }

    /** Only here does a check-in change the target, and Undo brings the old one back. */
    fun accept(c: CheckInState, s: CheckIn.Suggestion) = run {
        val b = c.base
        val carbs = (b.carbsG + s.changeKcal / KCAL_G_CARB).coerceAtLeast(0.0)
        val app = settings.current()
        diary.setTarget(
            Nutrients(s.kcal.toDouble(), b.proteinG, carbs, b.fatG, b.fibreG),
            TargetOrigin.CHECK_IN,
            buildJsonObject {
                put("averageKcal", s.averageKcal)
                put("loggedDays", s.loggedDays)
                put("weightKg", s.weightKg)
                put("trendKgPerWeek", s.trendKgPerWeek)
                put("goalKgPerWeek", s.goalKgPerWeek)
                put("tdee", s.burnsKcal)
                resting(app, s.weightKg)?.let { put("bmr", it) }
            }.toString(),
        )
        targets.answered(c)
        messages.show("Target is now ${FoodFmt.energy(s.kcal.toDouble(), app.food.energyUnit)}", "Undo") {
            diary.undoTarget(b)
            targets.askAgain()
        }
    }

    private fun resting(s: AppSettings, kg: Double): Double? {
        val p = s.food.profile
        return RestingEnergy.mifflin(kg, p.heightCm ?: return null, targets.today().year - (p.birthYear ?: return null), p.sex)
    }

    fun liftDays(on: Boolean) = profile {
        if (on) {
            it.copy(
                trainingDayMode = TrainingDayMode.LIFT_DAYS,
                trainingDaySince = targets.today()
            )
        } else {
            it.copy(trainingDayMode = TrainingDayMode.OFF)
        }
    }

    fun boost(pct: Double) = profile { it.copy(trainingDayBoostPct = pct) }

    private fun profile(change: (app.ironlog.domain.model.NutritionProfile) -> app.ironlog.domain.model.NutritionProfile) =
        run { settings.updateFood { it.copy(profile = change(it.profile)) } }

    fun checkIn(on: Boolean) = run { settings.updateFood { it.copy(checkInOn = on) } }

    fun checkInDay(d: DayOfWeek?) = run { settings.updateFood { it.copy(checkInDay = d) } }

    private companion object {
        const val KCAL_G_CARB = 4.0
    }
}

/** Changes smaller than this aren't worth a new target: the scale isn't that precise. */
private const val SMALL_CHANGE = 30

private val CheckIn.Suggestion.isOnTrack: Boolean get() = abs(changeKcal) < SMALL_CHANGE

private fun perWeek(kg: Double, unit: WeightUnit): String {
    val v = Units.fromKg(abs(kg), unit)
    val text = Units.formatDecimals(v, if (unit == WeightUnit.KG) 2 else 1)
    return "${if (kg < 0) "−" else "+"}$text ${unit.label}"
}

/** What was measured and what follows from it, in plain sentences. */
private fun reasons(s: CheckIn.Suggestion, unit: WeightUnit, energy: EnergyUnit): List<String> {
    fun e(v: Double) = FoodFmt.energy((v / TEN).roundToInt() * TEN, energy)
    return listOfNotNull(
        "You ate ${e(s.averageKcal)} a day on average (${s.loggedDays} of the last ${WeeklyCheckIn.INTAKE_DAYS} days).",
        "Your weight moves by ${perWeek(s.trendKgPerWeek, unit)} a week. Your goal is ${perWeek(s.goalKgPerWeek, unit)}.",
        "So your body uses about ${e(s.burnsKcal)} a day, and your goal needs about ${e(s.neededKcal)}.",
        "A check-in changes the target by ${WeeklyCheckIn.MAX_CHANGE.roundToInt()} kcal at most. The rest can follow next week."
            .takeIf { s.isLimited },
    )
}

private const val TEN = 10.0

private fun missing(m: CheckIn.Missing): List<String> = listOfNotNull(
    "Food: ${m.loggedDays} full days logged in the last ${WeeklyCheckIn.INTAKE_DAYS}; ${WeeklyCheckIn.MIN_LOGGED} are needed."
        .takeIf { m.loggedDays < WeeklyCheckIn.MIN_LOGGED },
    (
        "Weight: logged on ${m.weighInsThisWeek} days this week and ${m.weighInsWeekBefore} the week before; " +
            "${WeeklyCheckIn.MIN_WEIGH_INS} each are needed."
        ).takeIf {
        m.weighInsThisWeek < WeeklyCheckIn.MIN_WEIGH_INS || m.weighInsWeekBefore < WeeklyCheckIn.MIN_WEIGH_INS
    },
)

/** The check-in on the diary, from its day until it's answered. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CheckInCard(vm: CheckInViewModel = hiltViewModel()) {
    val c by vm.due.collectAsStateWithLifecycle()
    val app by vm.app.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        vm.resumed()
        onPauseOrDispose {}
    }
    val state = c ?: return
    val s = app ?: return
    val energy = s.food.energyUnit
    fun kcal(v: Double) = FoodFmt.energy(v, energy)
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Weekly check-in", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            when (val r = state.result) {
                is CheckIn.Missing -> {
                    Text("Not enough logged yet to check your target.")
                    missing(r).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    TextButton(onClick = { vm.keepTarget(state) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("OK") }
                }
                is CheckIn.Suggestion -> {
                    Text(
                        if (r.isOnTrack) {
                            "On track: keep ${kcal(state.base.kcal)}"
                        } else {
                            "Suggested: ${kcal(r.kcal.toDouble())} a day (${if (r.changeKcal > 0) "+" else "−"}" +
                                "${kcal(abs(r.changeKcal).toDouble())})"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    reasons(r, s.unitBodyWeight, energy).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    if (r.isOnTrack) {
                        Button(onClick = { vm.keepTarget(state) }, modifier = Modifier.heightIn(min = 56.dp)) { Text("OK") }
                    } else {
                        Text("Only carbs change; protein and fat stay.", style = MaterialTheme.typography.bodySmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Button(onClick = { vm.accept(state, r) }, modifier = Modifier.heightIn(min = 56.dp)) {
                                Text("Use ${kcal(r.kcal.toDouble())}")
                            }
                            OutlinedButton(onClick = { vm.keepTarget(state) }, modifier = Modifier.heightIn(min = 56.dp)) {
                                Text("Keep ${kcal(state.base.kcal)}")
                            }
                            TextButton(onClick = { vm.tomorrow() }, modifier = Modifier.heightIn(min = 56.dp)) { Text("Ask tomorrow") }
                        }
                    }
                }
            }
        }
    }
}

/** "Lifting day · +250 kcal" under the date; tap to choose the kind of day by hand. Nothing while targets are equal. */
@Composable
fun DayTypeChip(t: DayTarget?, energy: EnergyUnit, onPick: (DayType?) -> Unit, modifier: Modifier = Modifier) {
    val type = t?.type ?: return
    var open by remember { mutableStateOf(false) }
    val diff = t.target.kcal - t.base.kcal
    val name = if (type == DayType.LIFT) "Lifting day" else "Other day"
    val change = if (diff == 0.0) "" else " · ${if (diff > 0) "+" else "−"}${FoodFmt.energy(abs(diff), energy)}"
    Box(modifier) {
        SuggestionChip(
            onClick = { open = true },
            label = { Text(name + change + if (t.isOwnChoice) " (your choice)" else "") },
            modifier = Modifier.heightIn(min = 48.dp),
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf(null to "Automatic", DayType.LIFT to "Lifting day", DayType.OTHER to "Other day").forEach { (v, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = {
                    open = false
                    onPick(v)
                })
            }
        }
    }
}

/** Targets page: lifting days and the weekly check-in. Saved at once, unlike the questions above them. */
@Composable
fun TargetExtras(vm: CheckInViewModel = hiltViewModel()) {
    val app by vm.app.collectAsStateWithLifecycle()
    val week by vm.week.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        vm.resumed()
        onPauseOrDispose {}
    }
    val s = app ?: return
    LiftDays(s, week, vm)
    SectionHeader("Weekly check-in")
    SwitchRow(
        "Check my target every week",
        s.food.checkInOn,
        vm::checkIn,
        subtitle = "Compares what you ate with your weight and suggests a target. You decide.",
    )
    if (s.food.checkInOn) {
        ChoiceField("Day", s.food.checkInDay, listOf<DayOfWeek?>(null) + DayOfWeek.entries, { d ->
            if (d == null) "First day of the week (${s.firstDayOfWeek.label()})" else d.label()
        }, vm::checkInDay)
        val lines = when (val r = now?.result) {
            is CheckIn.Missing -> listOf("Not enough logged yet:") + missing(r)
            is CheckIn.Suggestion -> listOf("As of today:") + reasons(r, s.unitBodyWeight, s.food.energyUnit)
            null -> emptyList()
        }
        Column(Modifier.padding(16.dp, 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

private fun DayOfWeek.label() = getDisplayName(TextStyle.FULL, Locale.ENGLISH)

private val Boosts = listOf(5.0, 10.0, 15.0, 20.0)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LiftDays(s: AppSettings, week: Map<LocalDate, DayTarget>, vm: CheckInViewModel) {
    val p = s.food.profile
    val on = p.trainingDayMode == TrainingDayMode.LIFT_DAYS
    SectionHeader("Lifting days")
    SwitchRow(
        "Eat more on lifting days",
        on,
        vm::liftDays,
        subtitle = "Other days get less, so the week stays the same. Only carbs change.",
    )
    if (!on) return
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Boosts.forEach { b ->
            FilterChip(b == p.trainingDayBoostPct, { vm.boost(b) }, { Text("+${b.roundToInt()} %") }, Modifier.heightIn(min = 48.dp))
        }
    }
    fun kcal(type: DayType) = week.values.lastOrNull { it.type == type }?.let { FoodFmt.energy(it.target.kcal, s.food.energyUnit) }
    val lifts = week.values.count { it.type == DayType.LIFT }
    val text = listOfNotNull(
        kcal(DayType.LIFT)?.let { "$lifts lifting × $it" },
        kcal(DayType.OTHER)?.let { "${week.size - lifts} other × $it" },
    ).joinToString(", ")
    Text(
        (if (text.isEmpty()) "" else "This week: $text. ") + "Workouts you log decide, then your active program for the days ahead. " +
            "Tap the kind of day under the date on the Food tab to change one. With 5 or 6 lifting days the extra gets smaller, " +
            "so other days never lose more than 20 %.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(16.dp, 4.dp, 16.dp, 8.dp),
    )
}

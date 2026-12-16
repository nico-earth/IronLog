package app.ironlog.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.BuildConfig
import app.ironlog.data.debug.DebugSeeder
import app.ironlog.data.repo.ProgressRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.model.AppSettings
import app.ironlog.domain.model.DistanceUnit
import app.ironlog.domain.model.E1rmFormula
import app.ironlog.domain.model.EnergyUnit
import app.ironlog.domain.model.FoodRegion
import app.ironlog.domain.model.FoodSettings
import app.ironlog.domain.model.MeasureSystem
import app.ironlog.domain.model.ProgressionRule
import app.ironlog.domain.model.ThemeMode
import app.ironlog.domain.model.WeightUnit
import app.ironlog.service.WorkoutLimitChecker
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.ChoiceField
import app.ironlog.ui.components.LinkRow
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.components.StepperRow
import app.ironlog.ui.components.SwitchRow
import app.ironlog.ui.format.Fmt
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repo: SettingsRepository,
    private val progress: ProgressRepository,
    private val debug: DebugSeeder,
    private val workoutLimit: WorkoutLimitChecker,
) : ViewModel() {
    val settings: StateFlow<AppSettings?> = repo.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    private val _status = MutableStateFlow<String?>(null)

    /** Progress text of long jobs (PR recompute, debug seeding). */
    val status: StateFlow<String?> = _status.asStateFlow()

    private fun set(block: suspend SettingsRepository.() -> Unit) {
        viewModelScope.launch { repo.block() }
    }

    fun weight(v: WeightUnit) = set { setUnitWeight(v) }
    fun distance(v: DistanceUnit) = set { setUnitDistance(v) }
    fun bodyWeight(v: WeightUnit) = set { setUnitBodyWeight(v) }
    fun rpe(v: Boolean) = set { setShowRpe(v) }
    fun restCompound(sec: Int) = set { setRestCompound(sec.coerceIn(0, MAX_REST)) }
    fun restIsolation(sec: Int) = set { setRestIsolation(sec.coerceIn(0, MAX_REST)) }
    fun sound(v: Boolean) = set { setRestSound(v) }
    fun vibrate(v: Boolean) = set { setRestVibrate(v) }
    fun keepOn(v: Boolean) = set { setKeepScreenOn(v) }
    fun maxWorkout(min: Int) = set {
        setMaxWorkoutMin(min.coerceIn(0, MAX_WORKOUT_MIN))
        // A workout open in the background gets its auto-finish moved to the new limit now.
        workoutLimit.schedule()
    }
    fun userId(v: String) = set { setUserId(v.take(MAX_USER_ID)) }
    fun holdToLog(sec: Int) = set { setHoldToLogSec(sec.coerceIn(0, MAX_HOLD)) }
    fun firstDay(v: DayOfWeek) = set { setFirstDayOfWeek(v) }
    fun progression(v: ProgressionRule) = set { setProgressionDefault(v) }
    fun food(transform: (FoodSettings) -> FoodSettings) = set { updateFood(transform) }

    /** e1RM PRs depend on the formula: recompute every flag after a change (F9.1). */
    fun e1rm(v: E1rmFormula) {
        if (v == settings.value?.e1rmFormula) return
        job("Recomputing PRs…") {
            repo.setE1rmFormula(v)
            progress.recomputeAll()
            "PRs recomputed with ${v.label()}"
        }
    }

    fun targets(min: Int, max: Int) = set {
        setWeeklySetTargets(min.coerceIn(1, MAX_TARGET), max.coerceIn(min.coerceAtLeast(1), MAX_TARGET))
    }
    fun streakMin(v: Int) = set { setStreakMinSessions(v.coerceIn(1, DAYS_IN_WEEK)) }
    fun secondaryWeight(v: Double) = set { setSecondaryWeight(v) }

    fun seedDebug() = job("Seeding 2 years of synthetic data…") {
        val r = debug.seedTwoYears()
        "Added ${r.sessions} workouts, ${r.sets} sets, ${r.bodyMetrics} weigh-ins"
    }

    fun clearDebug() = job("Removing synthetic data…") {
        debug.clear()
        "Synthetic data removed"
    }

    private fun job(label: String, block: suspend () -> String) {
        if (_status.value?.endsWith("…") == true) return
        _status.value = label
        viewModelScope.launch { _status.value = block() }
    }
    fun theme(v: ThemeMode) = set { setTheme(v) }
    fun autoPause(v: Boolean) = set { setGpsAutoPause(v) }
    fun audioCues(v: Boolean) = set { setGpsAudioCues(v) }
    fun mapTiles(v: Boolean) = set { setMapTiles(v) }
    fun gpsPlayback(v: Boolean) = set { setDebugGpsPlayback(v) }

    companion object {
        const val MAX_REST = 900
        const val REST_STEP = 15
        const val MAX_HOLD = 10
        const val MAX_USER_ID = 64
        const val MAX_WORKOUT_MIN = 360
        const val WORKOUT_STEP_MIN = 30
        const val MAX_TARGET = 40
        const val DAYS_IN_WEEK = 7
        val SECONDARY_WEIGHTS = listOf(0.0, 0.25, 0.5, 1.0)
    }
}

/** Settings (SPEC F14 basics, S22). */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onPrograms: () -> Unit,
    onPlates: () -> Unit,
    onCalculator: () -> Unit,
    onBackup: () -> Unit,
    onTargets: () -> Unit,
    onMeals: () -> Unit,
    onHealth: () -> Unit,
    onSteps: () -> Unit,
    onAiReview: () -> Unit,
    onSamsung: () -> Unit,
    onGpsDiagnostics: () -> Unit,
    onHealthNotice: () -> Unit,
    vm: SettingsViewModel = hiltViewModel(),
) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    Scaffold(topBar = { BackTopBar("Settings", onBack) }) { padding ->
        val st = s ?: return@Scaffold
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            SectionHeader("Units")
            ChoiceField("Lifting weight", st.unitWeight, WeightUnit.entries, { it.label }, vm::weight)
            ChoiceField("Body weight", st.unitBodyWeight, WeightUnit.entries, { it.label }, vm::bodyWeight)
            ChoiceField("Running distance", st.unitDistance, DistanceUnit.entries, { it.label }, vm::distance)
            SectionHeader("Workout")
            SwitchRow("Show RPE column", st.showRpeColumn, vm::rpe, subtitle = "Always optional; blank never blocks logging")
            ChoiceField("Progression in routines", st.progressionDefault, ProgressionRule.entries, { it.label }, vm::progression)
            Text(
                "Used by every routine that doesn't pick its own (routine editor → Progression for all exercises). Exercises added " +
                    "during a workout aren't affected: they start from last time's numbers.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            StepperRow(
                "Rest · compound",
                Fmt.duration(st.defaultRestCompoundSec.toLong()),
                onMinus = { vm.restCompound(st.defaultRestCompoundSec - SettingsViewModel.REST_STEP) },
                onPlus = { vm.restCompound(st.defaultRestCompoundSec + SettingsViewModel.REST_STEP) },
            )
            StepperRow(
                "Rest · isolation",
                Fmt.duration(st.defaultRestIsolationSec.toLong()),
                onMinus = { vm.restIsolation(st.defaultRestIsolationSec - SettingsViewModel.REST_STEP) },
                onPlus = { vm.restIsolation(st.defaultRestIsolationSec + SettingsViewModel.REST_STEP) },
            )
            SwitchRow("Rest timer vibration", st.restTimerVibrate, vm::vibrate)
            SwitchRow("Rest timer sound", st.restTimerSound, vm::sound)
            StepperRow(
                "Hold ✓ to log a set",
                if (st.holdToLogSec == 0) "Off" else "${st.holdToLogSec} s",
                onMinus = { vm.holdToLog(st.holdToLogSec - 1) },
                onPlus = { vm.holdToLog(st.holdToLogSec + 1) },
            )
            Text(
                "How long ✓ must be held during a workout so a set isn't logged by accident. Off: a tap logs. " +
                    "Done on the keypad's last value always logs.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            SwitchRow("Keep screen on during workouts", st.keepScreenOnDuringWorkout, vm::keepOn)
            StepperRow(
                "Max workout duration",
                maxWorkoutText(st.maxWorkoutMin),
                onMinus = { vm.maxWorkout(st.maxWorkoutMin - SettingsViewModel.WORKOUT_STEP_MIN) },
                onPlus = { vm.maxWorkout(st.maxWorkoutMin + SettingsViewModel.WORKOUT_STEP_MIN) },
            )
            Text(
                "A workout still open after this is closed by itself: saved, ending at its last logged set, or " +
                    "discarded if nothing was logged. Off: never.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            SectionHeader("QR code")
            QrSection(st.userId, vm::userId)
            LinkRow("Programs", onPrograms, "Rotation of workout, cardio, run and rest days")
            LinkRow("Plates & bars", onPlates, "Inventory used by the plate calculator")
            LinkRow("Plate calculator", onCalculator)
            SectionHeader("Food")
            val food = st.food
            SwitchRow("Food tab", food.tabEnabled, { v ->
                vm.food { it.copy(tabEnabled = v) }
            }, subtitle = "Meal logger: calories, protein, macros")
            LinkRow("Daily targets", onTargets, "Calories, protein, fat and carbs, with the reasons")
            LinkRow("Meals", onMeals, "Rename, reorder, hide or add meals")
            ChoiceField("Energy", food.energyUnit, EnergyUnit.entries, { it.label }, { v -> vm.food { it.copy(energyUnit = v) } })
            ChoiceField("Measures shown first", food.measureSystem, MeasureSystem.entries, { it.label }, { v ->
                vm.food { it.copy(measureSystem = v) }
            })
            Text(
                "Every entry keeps its own unit (100 g, 1 cup, 0.5 lb in the same meal). This only orders the unit " +
                    "buttons and decides what a plain “cup” or “fl oz” means.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            SwitchRow(
                "Online food lookups",
                food.onlineLookups,
                { v -> vm.food { it.copy(onlineLookups = v) } },
                subtitle = "Barcodes and searches ask Open Food Facts; only the barcode or the search words are sent",
            )
            ChoiceField("Food region", food.region, FoodRegion.entries, { it.label }, { v -> vm.food { it.copy(region = v) } })
            Text(
                "Products of this country come first in online searches. Barcodes are always looked up worldwide.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            SwitchRow("Show extra nutrients", food.showExtraNutrients, { v ->
                vm.food { it.copy(showExtraNutrients = v) }
            }, subtitle = "Fibre, sugar, saturated fat and salt under the day's totals and in the amount sheet")
            SwitchRow("Macro pie on each meal", food.macroPies, { v ->
                vm.food { it.copy(macroPies = v) }
            }, subtitle = "Where each meal's calories come from: protein, carbs, fat")
            SectionHeader("Runs & GPS")
            SwitchRow(
                "Auto-pause",
                st.gpsAutoPause,
                vm::autoPause,
                subtitle = "Pauses when you stop moving for 10 s; resumes when you move again"
            )
            SwitchRow("Audio cues", st.gpsAudioCues, vm::audioCues, subtitle = "Spoken split every km/mi: time and pace (ducks your music)")
            SwitchRow(
                "Map tiles",
                st.mapTiles,
                vm::mapTiles,
                subtitle = "Downloads OpenFreeMap tiles; off = route on a blank background, zero network",
            )
            LinkRow("Samsung battery checklist", onSamsung, "Settings that stop One UI from killing a run")
            LinkRow("GPS diagnostics", onGpsDiagnostics, "Run starts, pauses, GPS stalls and recoveries")
            SectionHeader("Stats")
            ChoiceField("First day of week", st.firstDayOfWeek, DayOfWeek.entries, {
                it.getDisplayName(TextStyle.FULL, Locale.getDefault())
            }, vm::firstDay)
            ChoiceField("e1RM formula", st.e1rmFormula, E1rmFormula.entries, { it.label() }, vm::e1rm)
            StepperRow(
                "Weekly sets target · min",
                "${st.weeklySetTargetMin}",
                onMinus = { vm.targets(st.weeklySetTargetMin - 1, st.weeklySetTargetMax) },
                onPlus = { vm.targets(st.weeklySetTargetMin + 1, maxOf(st.weeklySetTargetMax, st.weeklySetTargetMin + 1)) },
            )
            StepperRow(
                "Weekly sets target · max",
                "${st.weeklySetTargetMax}",
                onMinus = { vm.targets(minOf(st.weeklySetTargetMin, st.weeklySetTargetMax - 1), st.weeklySetTargetMax - 1) },
                onPlus = { vm.targets(st.weeklySetTargetMin, st.weeklySetTargetMax + 1) },
            )
            ChoiceField(
                "Secondary muscle counts as",
                st.secondaryMuscleSetWeight,
                (SettingsViewModel.SECONDARY_WEIGHTS + st.secondaryMuscleSetWeight).distinct().sorted(),
                { "${Fmt.rpe(it).ifEmpty { "0" }} set" },
                vm::secondaryWeight,
            )
            StepperRow(
                "Streak goal · workouts per week",
                "${st.streakMinSessions}",
                onMinus = { vm.streakMin(st.streakMinSessions - 1) },
                onPlus = { vm.streakMin(st.streakMinSessions + 1) },
            )
            status?.let {
                Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
            SectionHeader("Data")
            LinkRow("Backup & import", onBackup, "Backup, auto-backup, CSV export, Jefit import")
            LinkRow("Steps", onSteps, "Count your steps through the day")
            LinkRow("Health Connect", onHealth, "Send workouts and runs to Samsung Health, Fit, Fitbit")
            LinkRow("Claude (AI)", onAiReview, "Optional, with your own API key: weekly review, meals from photos")
            if (BuildConfig.DEBUG) {
                SectionHeader("Debug")
                LinkRow("Seed 2 years of synthetic data", vm::seedDebug, "Tagged rows; for chart performance checks")
                LinkRow("Remove synthetic data", vm::clearDebug, "Deletes only the seeded rows, never real workouts")
                SwitchRow(
                    "Simulated GPS (GPX playback)",
                    st.debugGpsPlayback,
                    vm::gpsPlayback,
                    subtitle = "Runs replay a 5 km track at 1 Hz instead of real GPS. Stall: GPS diagnostics",
                )
            }
            SectionHeader("Appearance")
            ChoiceField("Theme", st.themeMode, ThemeMode.entries, { it.name.lowercase().replaceFirstChar(Char::uppercase) }, vm::theme)
            SectionHeader("About")
            LinkRow("Health and safety", onHealthNotice, "What the app's numbers are, and aren't")
            Text(
                listOf(
                    "IronLog ${BuildConfig.VERSION_NAME}",
                    "No account, no ads, no analytics. The only network use is map tiles, Open Food Facts lookups (barcode or " +
                        "search words only), and Claude if you turn it on: the weekly review, and photos you choose to send.",
                    "Label reading on the phone: PP-OCRv5 by PaddlePaddle (Apache 2.0), ONNX Runtime by Microsoft (MIT).",
                    "Exercise library and photos: free-exercise-db (The Unlicense, public domain).",
                    "Maps: OpenFreeMap © OpenMapTiles, data © OpenStreetMap contributors. Rendering: MapLibre.",
                    "Food data © Open Food Facts contributors, ODbL.",
                    "Generic foods: USDA FoodData Central (public domain).",
                ).joinToString(System.lineSeparator()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
            HorizontalDivider()
        }
    }
}

private fun E1rmFormula.label(): String = name.lowercase().replaceFirstChar(Char::uppercase)

private fun maxWorkoutText(min: Int): String = when {
    min <= 0 -> "Off"
    min < 60 -> "$min min"
    min % 60 == 0 -> "${min / 60} h"
    else -> "${min / 60} h ${min % 60}"
}

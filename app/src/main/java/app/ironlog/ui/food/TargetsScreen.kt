package app.ironlog.ui.food

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import app.ironlog.data.db.NutritionTargetEntity
import app.ironlog.data.food.DiaryRepository
import app.ironlog.data.repo.BodyRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.calc.TargetCalculator
import app.ironlog.domain.calc.TargetSuggestion
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.ActivityLevel
import app.ironlog.domain.model.BodyMetricType
import app.ironlog.domain.model.EnergyUnit
import app.ironlog.domain.model.FormulaSex
import app.ironlog.domain.model.NutritionGoal
import app.ironlog.domain.model.NutritionProfile
import app.ironlog.domain.model.TargetOrigin
import app.ironlog.domain.model.WeightUnit
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.ChoiceField
import app.ironlog.ui.components.SectionHeader
import java.time.LocalDate
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

enum class TargetField { BIRTH_YEAR, HEIGHT, WEIGHT, KCAL, PROTEIN, CARBS, FAT, FIBRE }

data class TargetsUiState(
    val profile: NutritionProfile = NutritionProfile(),
    val text: Map<TargetField, String> = emptyMap(),
    val weightUnit: WeightUnit = WeightUnit.LB,
    val energyUnit: EnergyUnit = EnergyUnit.KCAL,
    val trainingDaysPerWeek: Double = 0.0,
    val year: Int = 0,
    /** Typing own numbers instead of accepting the suggestion. */
    val editing: Boolean = false,
    val loaded: Boolean = false,
) {
    fun number(f: TargetField): Double? = text[f]?.toDoubleOrNull()?.takeIf { it > 0 }

    val weightKg: Double? get() = number(TargetField.WEIGHT)?.let { Units.toKg(it, weightUnit) }?.takeIf { it in WEIGHTS }
    val age: Int? get() = number(TargetField.BIRTH_YEAR)?.let { year - it.toInt() }?.takeIf { it in AGES }
    val heightCm: Double? get() = number(TargetField.HEIGHT)?.takeIf { it in HEIGHTS }

    val suggestion: TargetSuggestion?
        get() {
            val w = weightKg ?: return null
            val a = age ?: return null
            return TargetCalculator.suggest(profile.copy(heightCm = heightCm), w, a, trainingDaysPerWeek)
        }

    private companion object {
        val WEIGHTS = 30.0..300.0
        val AGES = 14..100
        val HEIGHTS = 120.0..230.0
    }
}

/** Targets wizard and history (F-S8, N7). One page: the suggestion and its reasons follow every answer. */
@HiltViewModel
class TargetsViewModel @Inject constructor(
    private val diary: DiaryRepository,
    private val body: BodyRepository,
    private val settings: SettingsRepository,
    private val messages: FoodMessages,
) : ViewModel() {
    private val _state = MutableStateFlow(TargetsUiState())
    val state: StateFlow<TargetsUiState> = _state.asStateFlow()

    val history: StateFlow<List<NutritionTargetEntity>> =
        diary.targets.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Weight as prefilled from the last weigh-in: saved again only if changed. */
    private var knownWeight = ""

    init {
        viewModelScope.launch {
            val s = settings.current()
            val p = s.food.profile
            knownWeight = body.latestWeight.first()?.let { Units.formatWeight(it.value, s.unitBodyWeight) }.orEmpty()
            _state.value = TargetsUiState(
                profile = p,
                text = mapOf(
                    TargetField.BIRTH_YEAR to p.birthYear?.toString().orEmpty(),
                    TargetField.HEIGHT to p.heightCm?.let { FoodUnits.qtyText(it) }.orEmpty(),
                    TargetField.WEIGHT to knownWeight,
                ),
                weightUnit = s.unitBodyWeight,
                energyUnit = s.food.energyUnit,
                trainingDaysPerWeek = diary.trainingDaysPerWeek(),
                year = diary.today().year,
                loaded = true,
            )
        }
    }

    fun profile(transform: (NutritionProfile) -> NutritionProfile) = _state.update { it.copy(profile = transform(it.profile)) }

    fun goal(g: NutritionGoal) = profile { it.copy(goal = g, ratePctPerWeek = TargetCalculator.defaultRate(g)) }

    fun type(f: TargetField, v: String) = _state.update { it.copy(text = it.text + (f to v)) }

    private fun energyScale(s: TargetsUiState) = if (s.energyUnit == EnergyUnit.KCAL) 1.0 else FoodUnits.KJ_PER_KCAL

    /** Own numbers start from the suggestion, else from the targets in force. */
    fun edit() = _state.update { s ->
        val now = history.value.firstOrNull()
        val n = s.suggestion?.nutrients() ?: now?.let { Nutrients(it.kcal, it.proteinG, it.carbsG, it.fatG, it.fibreG) } ?: Nutrients()
        fun t(v: Double?) = v?.takeIf { it > 0 }?.roundToInt()?.toString().orEmpty()
        s.copy(
            editing = true,
            text = s.text + mapOf(
                TargetField.KCAL to t(n.kcal * energyScale(s)),
                TargetField.PROTEIN to t(n.proteinG),
                TargetField.CARBS to t(n.carbsG),
                TargetField.FAT to t(n.fatG),
                TargetField.FIBRE to t(n.fibreG),
            ),
        )
    }

    fun accept(onDone: () -> Unit) {
        val s = _state.value
        val suggested = s.suggestion
        val n = if (s.editing) {
            fun v(f: TargetField) = s.number(f) ?: 0.0
            Nutrients(
                v(TargetField.KCAL) / energyScale(s),
                v(TargetField.PROTEIN),
                v(TargetField.CARBS),
                v(TargetField.FAT),
                s.number(TargetField.FIBRE),
            )
        } else {
            suggested?.nutrients() ?: return
        }
        viewModelScope.launch {
            settings.updateFood { f ->
                f.copy(
                    profile = s.profile.copy(
                        birthYear = s.birthYear(),
                        heightCm = s.heightCm,
                        // Saved on their own, and maybe changed since this page opened.
                        trainingDayMode = f.profile.trainingDayMode,
                        trainingDayBoostPct = f.profile.trainingDayBoostPct,
                        trainingDaySince = f.profile.trainingDaySince,
                    ),
                )
            }
            val kg = s.weightKg
            if (kg != null && s.text[TargetField.WEIGHT] != knownWeight) body.add(BodyMetricType.WEIGHT, kg)
            diary.setTarget(n, if (s.editing) TargetOrigin.MANUAL else TargetOrigin.WIZARD, s.inputs(suggested))
            messages.show("Targets saved, from today on")
            onDone()
        }
    }

    private fun TargetsUiState.birthYear() = if (age == null) null else number(TargetField.BIRTH_YEAR)?.toInt()

    private fun TargetSuggestion.nutrients() =
        Nutrients(kcal.toDouble(), proteinG.toDouble(), carbsG.toDouble(), fatG.toDouble(), fibreG.toDouble())

    private fun TargetsUiState.inputs(t: TargetSuggestion?): String? = t?.let {
        buildJsonObject {
            put("goal", profile.goal.name)
            put("ratePctPerWeek", profile.ratePctPerWeek)
            put("weightKg", weightKg)
            put("heightCm", heightCm)
            put("age", age)
            put("sex", profile.sex.name)
            put("activity", profile.activity.name)
            put("trainingDaysPerWeek", trainingDaysPerWeek)
            put("bmr", it.bmr)
            put("tdee", it.tdee)
            put("surplus", it.surplus)
        }.toString()
    }
}

@Composable
fun TargetsScreen(onBack: () -> Unit, vm: TargetsViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val history by vm.history.collectAsStateWithLifecycle()
    val pad = rememberPad<TargetField>()
    val order = if (s.editing) TargetField.entries.drop(EDIT_FROM) else TargetField.entries.take(EDIT_FROM)
    Scaffold(
        topBar = { BackTopBar("Daily targets", onBack) },
        bottomBar = {
            DockedPad(pad, order, { s.text[it].orEmpty() }, vm::type, decimal = {
                it == TargetField.HEIGHT ||
                    it == TargetField.WEIGHT
            })
        },
    ) { padding ->
        if (!s.loaded) return@Scaffold
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            Questions(s, vm, pad)
            SectionHeader(if (s.editing) "Your numbers" else "Suggested")
            if (s.editing) {
                OwnNumbers(s, pad)
            } else {
                Suggested(s)
            }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BigButton(
                    if (s.editing) "Save my numbers" else "Accept",
                    onClick = { vm.accept(onBack) },
                    enabled = if (s.editing) s.number(TargetField.KCAL) != null else s.suggestion != null,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!s.editing) {
                    OutlinedButton(onClick = vm::edit, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Edit numbers") }
                }
            }
            if (history.isNotEmpty()) {
                TargetExtras()
                History(history, s.energyUnit)
            }
        }
    }
}

private const val EDIT_FROM = 3

@Composable
private fun Questions(s: TargetsUiState, vm: TargetsViewModel, pad: PadState<TargetField>) {
    val p = s.profile
    SectionHeader("Goal")
    Chips(NutritionGoal.entries, p.goal, { it.label }, vm::goal)
    if (p.goal != NutritionGoal.MAINTAIN) {
        val rates = if (p.goal == NutritionGoal.BULK) BulkRates else CutRates
        Label("${if (p.goal == NutritionGoal.BULK) "Gain" else "Lose"} per week, % of body weight")
        Chips(rates, p.ratePctPerWeek, { "${FoodUnits.number(abs(it))} %" }) { r -> vm.profile { it.copy(ratePctPerWeek = r) } }
    }
    Label("Protein, g per kg of body weight")
    Chips(Proteins, p.proteinGPerKg, { FoodUnits.number(it) }) { v -> vm.profile { it.copy(proteinGPerKg = v) } }
    SectionHeader("You")
    Label("Sex used by the formula")
    Chips(FormulaSex.entries, p.sex, { it.label }) { v -> vm.profile { it.copy(sex = v) } }
    Row(Modifier.padding(16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NumberField("Birth year", TargetField.BIRTH_YEAR, s.text[TargetField.BIRTH_YEAR].orEmpty(), pad, Modifier.weight(1f))
        NumberField("Height", TargetField.HEIGHT, s.text[TargetField.HEIGHT].orEmpty(), pad, Modifier.weight(1f), "cm")
        NumberField("Weight", TargetField.WEIGHT, s.text[TargetField.WEIGHT].orEmpty(), pad, Modifier.weight(1f), s.weightUnit.label)
    }
    ChoiceField("Activity", p.activity, ActivityLevel.entries, { a ->
        if (a == ActivityLevel.AUTO) "${a.label}: ${TargetCalculator.autoActivity(s.trainingDaysPerWeek).label.lowercase()}" else a.label
    }, { v -> vm.profile { it.copy(activity = v) } })
}

private val BulkRates = listOf(0.1, 0.2, 0.25, 0.3, 0.4, 0.5)
private val CutRates = listOf(-0.25, -0.5, -0.75, -1.0)
private val Proteins = listOf(1.6, 1.8, 2.0, 2.2)

@Composable
private fun Label(text: String) = Text(
    text,
    style = MaterialTheme.typography.labelLarge,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(16.dp, 8.dp, 16.dp, 0.dp),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(options: List<T>, value: T, label: (T) -> String, onPick: (T) -> Unit) {
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o -> FilterChip(o == value, { onPick(o) }, { Text(label(o)) }, Modifier.heightIn(min = 48.dp)) }
    }
}

@Composable
private fun Suggested(s: TargetsUiState) {
    val t = s.suggestion
    if (t == null) {
        Text(
            "Fill in birth year, height and weight to get a suggestion, or tap Edit numbers to type your own.",
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        return
    }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(FoodFmt.energy(t.kcal.toDouble(), s.energyUnit), style = MaterialTheme.typography.headlineMedium)
            Text(
                "Protein ${t.proteinG} g · Carbs ${t.carbsG} g · Fat ${t.fatG} g · Fibre ${t.fibreG} g",
                style = MaterialTheme.typography.titleSmall
            )
            Text("Why", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            t.why.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun OwnNumbers(s: TargetsUiState, pad: PadState<TargetField>) {
    @Composable
    fun field(label: String, f: TargetField, modifier: Modifier, unit: String = "g") =
        NumberField(label, f, s.text[f].orEmpty(), pad, modifier, unit)
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        field("Calories", TargetField.KCAL, Modifier.fillMaxWidth(), s.energyUnit.label)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            field("Protein", TargetField.PROTEIN, Modifier.weight(1f))
            field("Carbs", TargetField.CARBS, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            field("Fat", TargetField.FAT, Modifier.weight(1f))
            field("Fibre", TargetField.FIBRE, Modifier.weight(1f))
        }
    }
}

@Composable
private fun History(list: List<NutritionTargetEntity>, energy: EnergyUnit) {
    SectionHeader("History")
    list.forEach { t ->
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            val how = when (t.origin) {
                TargetOrigin.MANUAL -> "your numbers"
                TargetOrigin.WIZARD -> "suggested"
                TargetOrigin.CHECK_IN -> "weekly check-in"
            }
            Text(
                "From ${FoodFmt.day(LocalDate.parse(t.effectiveFrom), LocalDate.now())} · $how",
                style = MaterialTheme.typography.labelMedium
            )
            Text(
                "${FoodFmt.energy(t.kcal, energy)} · ${FoodFmt.macros(Nutrients(t.kcal, t.proteinG, t.carbsG, t.fatG))}",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

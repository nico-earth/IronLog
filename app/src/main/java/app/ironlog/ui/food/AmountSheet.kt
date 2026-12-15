package app.ironlog.ui.food

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.FoodLogEntity
import app.ironlog.data.db.MealSlotEntity
import app.ironlog.data.food.DiaryRepository
import app.ironlog.data.food.FoodDetail
import app.ironlog.data.food.FoodRepository
import app.ironlog.data.food.asLogged
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.AmountInput
import app.ironlog.domain.calc.AmountText
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.calc.ParsedServing
import app.ironlog.domain.calc.TypedAmount
import app.ironlog.domain.model.FoodBasis
import app.ironlog.domain.model.FoodDimension
import app.ironlog.domain.model.FoodSettings
import app.ironlog.domain.model.FoodSource
import app.ironlog.domain.model.FoodUnit
import app.ironlog.domain.model.MeasureSystem
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.theme.BigNumberStyle
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What the sheet opens with. [slotId] / [date] null = not for the diary (recipe ingredient, template item). */
data class AmountRequest(
    val food: FoodDetail,
    val amount: TypedAmount,
    val slotId: Long? = null,
    val date: LocalDate? = null,
    /** The diary entry being edited. */
    val entry: FoodLogEntity? = null,
    val confirm: String = "Add",
)

data class AmountResult(val amount: TypedAmount, val slotId: Long?, val date: LocalDate?)

/** The day's kcal without the edited entry, and its target. */
data class DayEffect(val kcal: Double = 0.0, val target: Double? = null)

@HiltViewModel
class AmountViewModel @Inject constructor(
    private val foods: FoodRepository,
    private val diary: DiaryRepository,
    settings: SettingsRepository,
) : ViewModel() {
    val settings: StateFlow<FoodSettings> =
        settings.settings.map { it.food }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FoodSettings())
    val slots: StateFlow<List<MealSlotEntity>> =
        diary.activeSlots.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun today(): LocalDate = diary.today()

    suspend fun day(date: LocalDate, without: Long?): DayEffect = diary.dayEffect(date, without).let { (k, t) -> DayEffect(k, t) }

    suspend fun similar(d: FoodDetail, unit: FoodUnit): List<Pair<String, Int>> = foods.similarWeights(d, unit)

    /** Saves the answer to "how much does 1 cup weigh?" and returns the food with it. */
    suspend fun weigh(d: FoodDetail, unit: FoodUnit, measureId: Long?, value: Double): FoodDetail {
        val m = d.measures.firstOrNull { it.id == measureId }
        if (m != null) {
            val liquid = d.food.basis == FoodBasis.PER_100ML
            val s = ParsedServing(m.label, m.kind, m.unit, m.unitQty, if (liquid) m.grams else value, if (liquid) value else m.ml)
            foods.saveMeasure(d.id, m.id, s)
        } else {
            foods.setVolumeWeight(d.id, unit, value)
        }
        return foods.detail(d.id) ?: d
    }

    suspend fun waterLike(d: FoodDetail): FoodDetail {
        foods.setWaterLike(d.id)
        return foods.detail(d.id) ?: d
    }
}

/** Amount sheet (F-S4, N4): big number, unit chips, fraction keys, live macros, meal and day. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AmountSheet(
    request: AmountRequest,
    onConfirm: (AmountResult) -> Unit,
    onDismiss: () -> Unit,
    onDetail: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    vm: AmountViewModel = hiltViewModel(),
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val slots by vm.slots.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    fun view(d: FoodDetail) = request.entry?.let { d.asLogged(it) } ?: d
    var food by remember(request) { mutableStateOf(view(request.food)) }
    var input by remember(request) { mutableStateOf(AmountInput.of(food.spec, request.amount)) }
    var slotId by remember(request) { mutableStateOf(request.slotId) }
    var date by remember(request) { mutableStateOf(request.date) }
    val day by produceState(DayEffect(), date, request) {
        date?.let { value = vm.day(it, request.entry?.id) }
    }
    fun learned(d: FoodDetail) {
        food = view(d)
        input = input.withFood(food.spec)
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding()
                .padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Header(food, onDetail)
            Units(food, input, request.amount, settings.measureSystem) { u, m -> input = input.pickUnit(u, m) }
            if (input.needsWeight) {
                WeightPrompt(
                    food,
                    input,
                    settings.measureSystem,
                    similar = { vm.similar(food, it) },
                    onAnswer = { unit, v -> scope.launch { learned(vm.weigh(food, unit, input.measureId, v)) } },
                    onWater = { scope.launch { learned(vm.waterLike(food)) } },
                )
            } else {
                Amount(food, input, settings, day.takeIf { date != null }, portions = { input = input.set(it) })
                NumPad(
                    onDigit = { input = input.digit(it) },
                    onBackspace = { input = input.backspace() },
                    onFraction = { input = input.fraction(it) },
                )
            }
            if (date != null) SlotAndDate(slots, slotId, date!!, vm.today(), onSlot = { slotId = it }, onDate = { date = it })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onDelete != null) {
                    OutlinedButton(onClick = onDelete, modifier = Modifier.height(64.dp)) {
                        Text("Delete", color = MaterialTheme.colorScheme.error)
                    }
                }
                BigButton(
                    request.confirm,
                    onClick = { input.amount?.let { onConfirm(AmountResult(it, slotId, date)) } },
                    enabled = input.amount != null && !input.needsWeight,
                    icon = Icons.Default.Check,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun Header(food: FoodDetail, onDetail: (() -> Unit)?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(food.food.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            food.food.brand?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
        if (onDetail != null) {
            IconButton(onClick = onDetail) { Icon(Icons.Outlined.Info, contentDescription = "Food details") }
        }
    }
}

private fun unitText(food: FoodDetail, a: TypedAmount, system: MeasureSystem): String =
    if (a.unit == FoodUnit.MEASURE) food.measureLabel(a.measureId) ?: "serving" else FoodUnits.label(a.unit, system)

/** Chips in the order of N13.5; units whose weight isn't known for this food yet carry a "?". */
@Composable
private fun Units(food: FoodDetail, input: AmountInput, last: TypedAmount, system: MeasureSystem, onPick: (FoodUnit, Long?) -> Unit) {
    var more by remember { mutableStateOf(false) }
    val chips = remember(food, last, system) { FoodUnits.chips(food.spec, last, system) }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val shown = if (chips.any { it.unit == input.unit && it.measureId == input.measureId }) {
            chips
        } else {
            listOf(TypedAmount(1.0, input.unit, input.measureId)) + chips
        }
        shown.forEach { c ->
            val unknown = FoodUnits.resolve(food.spec, c) == null
            FilterChip(
                selected = c.unit == input.unit && c.measureId == input.measureId,
                onClick = { onPick(c.unit, c.measureId) },
                label = { Text(unitText(food, c, system) + if (unknown) " ?" else "") },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
        Box {
            AssistChip(onClick = { more = true }, label = { Text("More units") }, modifier = Modifier.heightIn(min = 48.dp))
            DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                FoodUnits.grouped().forEach { (group, units) ->
                    Text(
                        group,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(12.dp, 8.dp),
                    )
                    units.forEach { u ->
                        DropdownMenuItem(text = { Text(FoodUnits.label(u, system)) }, onClick = {
                            more = false
                            onPick(u, null)
                        })
                    }
                }
            }
        }
    }
}

private val Portions = listOf(0.5, 1.0, 1.5, 2.0)

@Composable
private fun Amount(food: FoodDetail, input: AmountInput, s: FoodSettings, day: DayEffect?, portions: (Double) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val unit = unitText(food, TypedAmount(1.0, input.unit, input.measureId), s.measureSystem)
    val measured = input.unit == FoodUnit.MEASURE && input.amount != null
    Text(
        when {
            measured -> FoodUnits.amountText(input.amount!!, unit, s.measureSystem)
            else -> "${input.text.ifEmpty { "–" }} $unit"
        },
        style = BigNumberStyle,
        color = if (input.fresh) colors.onSurfaceVariant else colors.onSurface,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth(),
    )
    if (food.food.source == FoodSource.RECIPE && input.unit == FoodUnit.MEASURE) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            Portions.forEach { p ->
                FilterChip(input.qty == p, { portions(p) }, { Text(FoodUnits.number(p)) }, Modifier.heightIn(min = 48.dp))
            }
        }
    }
    val n = input.nutrients ?: Nutrients()
    Text(
        "${FoodFmt.energy(n.kcal, s.energyUnit)}  ·  ${FoodFmt.macros(n)}",
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
    val note = input.amount?.let { FoodUnits.resolve(food.spec, it)?.note }
    val extras = if (s.showExtraNutrients) FoodFmt.extras(n).ifEmpty { null } else null
    val effect = day?.let { d ->
        val total = FoodUnits.energy(d.kcal + n.kcal, s.energyUnit)
        val of = d.target?.let { " / ${FoodFmt.grouped(FoodUnits.energy(it, s.energyUnit))}" }.orEmpty()
        "→ ${FoodFmt.grouped(total)}$of ${s.energyUnit.label} that day"
    }
    listOfNotNull(extras, effect, note).forEach {
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** "How much does 1 cup of Basmati rice weigh?", asked once per food (N13.4). Never assumes 1 g = 1 ml. */
@Composable
private fun WeightPrompt(
    food: FoodDetail,
    input: AmountInput,
    system: MeasureSystem,
    similar: suspend (FoodUnit) -> List<Pair<String, Int>>,
    onAnswer: (FoodUnit, Double) -> Unit,
    onWater: () -> Unit,
) {
    val liquid = food.food.basis == FoodBasis.PER_100ML
    // A drink typed in grams needs its density too: ask for a cup of it.
    val unit = if (input.unit.dimension == FoodDimension.MASS) cupOf(system) else input.unit
    val isMeasure = input.unit == FoodUnit.MEASURE
    var text by remember(input.unit, input.measureId) { mutableStateOf("") }
    var fresh by remember(input.unit, input.measureId) { mutableStateOf(true) }
    val hints by produceState(emptyList<Pair<String, Int>>(), unit, food.id) { if (!isMeasure && !liquid) value = similar(unit) }
    val what = if (isMeasure) food.measureLabel(input.measureId) ?: "1 serving" else "1 ${FoodUnits.label(unit, system)}"
    val answer = if (isMeasure && liquid) "ml" else "g"
    Text(
        if (answer == "ml") "How many ml is “$what” of ${food.food.name}?" else "How much does “$what” of ${food.food.name} weigh?",
        style = MaterialTheme.typography.titleMedium,
    )
    Text(
        "Weigh it once; it's saved for this food and never asked again.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text("${text.ifEmpty { "–" }} $answer", style = BigNumberStyle, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        hints.forEach { (name, g) ->
            AssistChip(onClick = {
                text = "$g"
                fresh = true
            }, label = { Text("$g g · ${name.take(HINT_CHARS)}") }, modifier = Modifier.heightIn(min = 48.dp))
        }
        if (liquid && !isMeasure) {
            AssistChip(onClick = onWater, label = { Text("Like water (1 ml = 1 g)") }, modifier = Modifier.heightIn(min = 48.dp))
        }
    }
    NumPad(
        onDigit = {
            text = AmountText.type(text, it, fresh)
            fresh = false
        },
        onBackspace = { text = text.dropLast(1) },
    )
    val value = text.toDoubleOrNull()?.takeIf { it > 0 }
    TextButton(onClick = { value?.let { onAnswer(unit, it) } }, enabled = value != null, modifier = Modifier.fillMaxWidth().height(56.dp)) {
        Text("Save: $what = ${text.ifEmpty { "–" }} $answer", style = MaterialTheme.typography.titleMedium)
    }
}

private const val HINT_CHARS = 28

private fun cupOf(s: MeasureSystem) = when (s) {
    MeasureSystem.METRIC -> FoodUnit.CUP_METRIC
    MeasureSystem.US -> FoodUnit.CUP_US
    MeasureSystem.IMPERIAL -> FoodUnit.CUP_IMP
}

@Composable
fun SlotAndDate(
    slots: List<MealSlotEntity>,
    slotId: Long?,
    date: LocalDate,
    today: LocalDate,
    onSlot: (Long) -> Unit,
    onDate: (LocalDate) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AssistChip(
            onClick = { picking = true },
            label = { Text(FoodFmt.day(date, today)) },
            leadingIcon = { Icon(Icons.Default.CalendarMonth, contentDescription = "Day") },
            modifier = Modifier.heightIn(min = 48.dp),
        )
        slots.forEach { s ->
            FilterChip(s.id == slotId, { onSlot(s.id) }, { Text(s.name) }, Modifier.heightIn(min = 48.dp))
        }
    }
    if (picking) DayPickerDialog(date, "Use", onDate) { picking = false }
}

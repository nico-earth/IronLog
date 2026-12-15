package app.ironlog.ui.food

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.ai.PhotoAi
import app.ironlog.data.ai.PhotoAnswer
import app.ironlog.data.food.FoodDraft
import app.ironlog.data.food.FoodRepository
import app.ironlog.data.food.per100
import app.ironlog.data.ocr.LabelScanner
import app.ironlog.data.off.OffProduct
import app.ironlog.data.photo.PhotoFiles
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.Barcodes
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.calc.LabelAmount
import app.ironlog.domain.calc.LabelMath
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.calc.ParsedServing
import app.ironlog.domain.calc.ocr.LabelScan
import app.ironlog.domain.calc.saltFromSodiumMg
import app.ironlog.domain.calc.sodiumMg
import app.ironlog.domain.model.EnergyUnit
import app.ironlog.domain.model.FoodBasis
import app.ironlog.domain.model.FoodDimension
import app.ironlog.domain.model.FoodUnit
import app.ironlog.domain.model.MeasureSystem
import app.ironlog.domain.model.Nutrient
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.ChoiceField
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.components.rememberPhotoSource
import app.ironlog.ui.format.Fmt
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How the form opens: empty, with a name, with a scanned barcode, from an incomplete product, or for an existing food. */
data class FoodFormInit(val foodId: Long = 0, val name: String = "", val barcode: String? = null, val product: OffProduct? = null)

/** A number of the form: one of the main ones, or a vitamin, mineral… */
sealed interface FormKey

enum class LabelField : FormKey { PER, METRIC, KCAL, PROTEIN, CARBS, FAT, FIBRE, SUGAR, SAT_FAT, SALT }

data class MicroKey(val nutrient: Nutrient) : FormKey

data class FoodFormState(
    val id: Long = 0,
    val name: String = "",
    val brand: String = "",
    val barcode: String = "",
    val text: Map<FormKey, String> = mapOf(LabelField.PER to "100"),
    /** Full precision of the values the form opened with, for the ones that aren't retyped. */
    val exact: Map<FormKey, Pair<String, Double>> = emptyMap(),
    val unit: FoodUnit = FoodUnit.G,
    /** Name of a serving / scoop / bar when [unit] is MEASURE. */
    val servingName: String = "serving",
    val metricIsMl: Boolean = false,
    /** The product's own serving, kept when the form completes OFF data. */
    val offServing: ParsedServing? = null,
    val energyUnit: EnergyUnit = EnergyUnit.KCAL,
    val system: MeasureSystem = MeasureSystem.US,
    /** Values the product page lacked: shown in red until filled in (N3.4). */
    val missing: Set<LabelField> = emptySet(),
    val error: String? = null,
    /** After an edit: entries of the last 7 days that don't match any more. */
    val outdated: Int = 0,
    val loaded: Boolean = false,
    val label: LabelUi = LabelUi(),
) {
    /** US labels print sodium in mg, the others salt in g. */
    val asSodium: Boolean get() = system == MeasureSystem.US

    fun number(f: FormKey): Double? {
        val t = text[f] ?: return null
        return exact[f]?.takeIf { it.first == t }?.second ?: FoodUnits.parseQty(t)
    }
}

/** The form with the label's numbers; what the label doesn't say is emptied, so old numbers never mix with new ones. */
internal fun FoodFormState.fill(scan: LabelScan): FoodFormState {
    if (!scan.useful) return this
    val values = scan.values.map { (n, v) ->
        when (n) {
            Nutrient.KCAL -> LabelField.KCAL to if (energyUnit == EnergyUnit.KCAL) v else v * FoodUnits.KJ_PER_KCAL
            Nutrient.SODIUM -> LabelField.SALT to if (asSodium) v else saltFromSodiumMg(v)
            else -> (FIELD_OF[n] ?: MicroKey(n)) to v
        }
    }.toMap<FormKey, Double>()
    val per = scan.per
    val amount = buildMap<FormKey, String> {
        put(LabelField.PER, FoodUnits.qtyText(per?.qty ?: 1.0))
        per?.metric?.let { put(LabelField.METRIC, FoodUnits.qtyText(it)) }
    }
    val shown = values.mapValues { (k, v) -> if (k is MicroKey) nutrientNumber(v).replace(",", "") else FoodUnits.qtyText(v) }
    return copy(
        text = amount + shown,
        exact = values.mapValues { (k, v) -> shown.getValue(k) to v },
        unit = per?.unit ?: FoodUnit.MEASURE,
        servingName = per?.name ?: "serving",
        metricIsMl = per?.metricIsMl ?: false,
        missing = (scan.missing + scan.doubtful).mapNotNull { FIELD_OF[it] }.toSet(),
    )
}

private val FIELD_OF = mapOf(
    Nutrient.KCAL to LabelField.KCAL,
    Nutrient.PROTEIN to LabelField.PROTEIN,
    Nutrient.CARBS to LabelField.CARBS,
    Nutrient.FAT to LabelField.FAT,
    Nutrient.FIBRE to LabelField.FIBRE,
    Nutrient.SUGAR to LabelField.SUGAR,
    Nutrient.SAT_FAT to LabelField.SAT_FAT,
    Nutrient.SODIUM to LabelField.SALT,
)

@HiltViewModel
class FoodFormViewModel @Inject constructor(
    private val foods: FoodRepository,
    private val settings: SettingsRepository,
    private val photos: PhotoFiles,
    private val scanner: LabelScanner,
    private val ai: PhotoAi,
) : ViewModel() {
    /** "Ask Claude" for labels: only with a key and the switch on. */
    val canAsk: StateFlow<Boolean> = ai.enabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    private var labelJob: Job? = null
    private val _state = MutableStateFlow(FoodFormState())
    val state: StateFlow<FoodFormState> = _state.asStateFlow()
    private var savedId = 0L

    override fun onCleared() = photos.forgetCapture()

    fun open(init: FoodFormInit) {
        labelJob?.cancel()
        _state.value = FoodFormState()
        viewModelScope.launch {
            val s = settings.current().food
            val base = FoodFormState(energyUnit = s.energyUnit, system = s.measureSystem, loaded = true)
            val food = if (init.foodId == 0L) null else foods.detail(init.foodId)?.food
            val p = init.product
            _state.value = when {
                food != null -> base.copy(
                    id = food.id,
                    name = food.name,
                    brand = food.brand.orEmpty(),
                    barcode = food.barcode.orEmpty(),
                    unit = if (food.basis == FoodBasis.PER_100G) FoodUnit.G else FoodUnit.ML,
                ).with(food.per100())
                p != null -> base.copy(
                    name = p.name,
                    brand = p.brand.orEmpty(),
                    barcode = p.code,
                    unit = if (p.basis == FoodBasis.PER_100G) FoodUnit.G else FoodUnit.ML,
                    offServing = p.serving,
                    missing = p.missing(),
                ).with(p.per100).let { it.copy(text = it.text - p.missing()) }
                else -> base.copy(name = init.name, barcode = init.barcode.orEmpty())
            }
        }
    }

    private fun OffProduct.missing(): Set<LabelField> = buildSet {
        if (kcal == null) add(LabelField.KCAL)
        if (proteinG == null) add(LabelField.PROTEIN)
        if (carbsG == null) add(LabelField.CARBS)
        if (fatG == null) add(LabelField.FAT)
    }

    private fun FoodFormState.with(n: Nutrients): FoodFormState {
        val values = buildMap<FormKey, Double> {
            fun set(f: FormKey, v: Double?) = v?.let { put(f, it) }
            set(LabelField.KCAL, if (energyUnit == EnergyUnit.KCAL) n.kcal else n.kcal * FoodUnits.KJ_PER_KCAL)
            set(LabelField.PROTEIN, n.proteinG)
            set(LabelField.CARBS, n.carbsG)
            set(LabelField.FAT, n.fatG)
            set(LabelField.FIBRE, n.fibreG)
            set(LabelField.SUGAR, n.sugarG)
            set(LabelField.SAT_FAT, n.satFatG)
            set(LabelField.SALT, if (asSodium) n.sodiumMg() else n.saltG)
            n.micros.forEach { (k, v) -> set(MicroKey(k), v) }
        }
        val shown = values.mapValues { (k, v) -> if (k is MicroKey) nutrientNumber(v).replace(",", "") else FoodUnits.qtyText(v) }
        return copy(text = text + shown, exact = values.mapValues { (k, v) -> shown.getValue(k) to v })
    }

    fun cameraUri(): Uri = photos.cameraUri()

    /** Fills the form from a photo of the label, read on the phone. */
    fun readLabel(uri: Uri) = label("Reading the label…") {
        val photo = photos.load(uri, PhotoFiles.LABEL_LONG_SIDE)
        photos.forgetCapture()
        if (photo == null) return@label LabelUi(note = "That photo couldn't be opened.")
        _state.update { it.copy(label = it.label.copy(photo = photo)) }
        val scan = scanner.read(photo)
        _state.update { it.fill(scan) }
        LabelUi(photo, note = labelNote(scan))
    }

    /** Shows what would go out; nothing is sent before [sendLabel]. */
    fun askClaude() {
        val photo = _state.value.label.photo ?: return
        viewModelScope.launch {
            val jpeg = withContext(Dispatchers.Default) { Jpeg(PhotoFiles.forSending(photo)) }
            _state.update { it.copy(label = it.label.copy(sending = jpeg)) }
        }
    }

    fun dontSend() = _state.update { it.copy(label = it.label.copy(sending = null)) }

    fun sendLabel() {
        val jpeg = _state.value.label.sending ?: return
        dontSend()
        label("Claude is reading the label…") {
            val photo = _state.value.label.photo
            when (val a = ai.label(jpeg.bytes)) {
                is PhotoAnswer.Problem -> LabelUi(photo, note = a.message)
                is PhotoAnswer.Ok -> {
                    _state.update { it.fill(a.value) }
                    LabelUi(photo, note = labelNote(a.value))
                }
            }
        }
    }

    private fun label(busy: String, work: suspend () -> LabelUi) {
        labelJob?.cancel()
        labelJob = viewModelScope.launch {
            _state.update { it.copy(label = it.label.copy(busy = busy, note = null), error = null) }
            val done = work()
            _state.update { it.copy(label = done) }
        }
    }

    fun edit(transform: (FoodFormState) -> FoodFormState) = _state.update { transform(it).copy(error = null) }

    fun type(f: FormKey, v: String) = edit {
        it.copy(text = it.text + (f to v), missing = if (f is LabelField) it.missing - f else it.missing)
    }

    fun barcode(raw: String, upcE: Boolean): Boolean {
        val code = Barcodes.normalise(raw, upcE) ?: return false
        edit { it.copy(barcode = code) }
        return true
    }

    fun save(onSaved: (Long) -> Unit) {
        val s = _state.value
        val energy = s.number(LabelField.KCAL)
        val values = Nutrients(
            (energy ?: 0.0) / if (s.energyUnit == EnergyUnit.KCAL) 1.0 else FoodUnits.KJ_PER_KCAL,
            s.number(LabelField.PROTEIN) ?: 0.0,
            s.number(LabelField.CARBS) ?: 0.0,
            s.number(LabelField.FAT) ?: 0.0,
            s.number(LabelField.FIBRE),
            s.number(LabelField.SUGAR),
            s.number(LabelField.SAT_FAT),
            s.number(LabelField.SALT)?.let { if (s.asSodium) saltFromSodiumMg(it) else it },
            buildMap { for (n in Nutrient.MICROS) s.number(MicroKey(n))?.let { put(n, it) } },
        )
        val amount = LabelAmount(s.number(LabelField.PER) ?: 0.0, s.unit, s.servingName, s.number(LabelField.METRIC), s.metricIsMl)
        val label = LabelMath.toPer100(values, amount)
        viewModelScope.launch {
            val owner = if (s.barcode.isBlank()) null else foods.byBarcode(s.barcode)
            val error = when {
                s.name.isBlank() -> "Give it a name"
                energy == null -> "Type the calories (0 is fine)"
                label == null -> "Type how many g or ml the ${s.servingName.ifBlank { "serving" }} is"
                label.basis == FoodBasis.PER_100G && label.per100.run { proteinG + carbsG + fatG } > MAX_MACROS_G ->
                    "That's more than 100 g of nutrients in 100 g of food. Check the numbers."
                owner != null && owner.id != s.id -> "“${owner.name}” already has this barcode"
                else -> null
            }
            if (error != null || label == null) {
                _state.update { it.copy(error = error) }
                return@launch
            }
            val servings = listOfNotNull(label.serving, s.offServing)
            savedId = foods.save(FoodDraft(s.id, s.name, s.brand, s.barcode, label.basis, label.per100, servings))
            val outdated = if (s.id == 0L) 0 else foods.outdatedLogs(savedId)
            if (outdated > 0) _state.update { it.copy(outdated = outdated) } else onSaved(savedId)
        }
    }

    /** Answer to "Also update entries from the last 7 days?" (N5.4). */
    fun finish(updateRecent: Boolean, onSaved: (Long) -> Unit) {
        viewModelScope.launch {
            if (updateRecent) foods.updateRecentLogs(savedId)
            _state.update { it.copy(outdated = 0) }
            onSaved(savedId)
        }
    }
}

/** A little over 100: labels round. */
private const val MAX_MACROS_G = 105.0

private val LabelUnits = listOf(
    FoodUnit.G, FoodUnit.ML, FoodUnit.MEASURE, FoodUnit.OZ, FoodUnit.CUP_US, FoodUnit.TBSP_US, FoodUnit.TSP_US, FoodUnit.FLOZ_US,
    FoodUnit.CUP_METRIC, FoodUnit.TBSP_METRIC, FoodUnit.TSP_METRIC, FoodUnit.CUP_IMP, FoodUnit.FLOZ_IMP,
)

/** Custom food form (F-S5, N5.1): numbers as printed on the label, for any amount in any unit. */
@Composable
fun FoodFormScreen(init: FoodFormInit, onBack: () -> Unit, onSaved: (Long) -> Unit, vm: FoodFormViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val pad = rememberPad<FormKey>()
    var more by remember(init) { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var scan by remember { mutableStateOf(ScanUi()) }
    val canAsk by vm.canAsk.collectAsStateWithLifecycle()
    val source = rememberPhotoSource(vm::cameraUri) { uri, _ -> vm.readLabel(uri) }
    LaunchedEffect(init) { vm.open(init) }
    if (scanning) {
        BackHandler { scanning = false }
        ScannerScreen(scan, onCode = { code, upcE ->
            if (vm.barcode(code, upcE)) scanning = false else scan = ScanUi(message = "$code isn't a valid product barcode.")
        }, onClose = { scanning = false }, onAgain = { scan = ScanUi() })
        return
    }
    val simple = s.unit == FoodUnit.G || s.unit == FoodUnit.ML
    val order: List<FormKey> =
        LabelField.entries.filter { it != LabelField.METRIC || !simple } + if (more) Nutrient.MICROS.map { MicroKey(it) } else emptyList()
    Scaffold(
        topBar = { BackTopBar(if (s.id == 0L) "New food" else "Edit food", onBack) },
        bottomBar = { DockedPad(pad, order, { s.text[it].orEmpty() }, vm::type) },
    ) { padding ->
        if (!s.loaded) return@Scaffold
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val words = Modifier.fillMaxWidth().padding(horizontal = 16.dp).onFocusChanged { if (it.isFocused) pad.close() }
            WordField("Name", s.name, words) { v -> vm.edit { it.copy(name = v) } }
            WordField("Brand (optional)", s.brand, words) { v -> vm.edit { it.copy(brand = v) } }
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (s.barcode.isEmpty()) "No barcode" else "Barcode ${s.barcode}", Modifier.weight(1f))
                if (s.barcode.isNotEmpty()) TextButton(onClick = { vm.edit { it.copy(barcode = "") } }) { Text("Remove") }
                OutlinedButton(onClick = {
                    scan = ScanUi()
                    scanning = true
                }) {
                    Icon(Icons.Default.QrCodeScanner, contentDescription = null)
                    Text(" Scan")
                }
            }
            LabelSection(s.label, source, canAsk, vm::askClaude)
            SectionHeader("The label's numbers are for")
            PerAmount(s, vm, pad, simple, words)
            if (s.missing.isNotEmpty() && s.label.note == null) {
                Text(
                    "The fields in red are missing in Open Food Facts. Type them from the label.",
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            LabelNumbers(s, pad)
            val known = Nutrient.MICROS.count { !s.text[MicroKey(it)].isNullOrEmpty() }
            TextButton({ more = !more }, Modifier.padding(horizontal = 8.dp).height(48.dp)) {
                Text((if (more) "Hide vitamins and minerals" else "Vitamins, minerals and more") + if (known > 0) " ($known)" else "")
            }
            if (more) MicroNumbers(s, pad)
            s.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp)) }
            BigButton("Save", { vm.save(onSaved) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        }
    }
    s.label.sending?.let { SendLabelDialog(it, vm::sendLabel, vm::dontSend) }
    if (s.outdated > 0) {
        AlertDialog(
            onDismissRequest = { vm.finish(false, onSaved) },
            title = { Text("Food saved") },
            text = {
                Text(
                    "Past entries keep the values they had. Also update ${Fmt.count(s.outdated, "entry", "entries")} from the last 7 days?"
                )
            },
            confirmButton = { TextButton(onClick = { vm.finish(true, onSaved) }) { Text("Update them") } },
            dismissButton = { TextButton(onClick = { vm.finish(false, onSaved) }) { Text("Leave them") } },
        )
    }
}

@Composable
internal fun WordField(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) = OutlinedTextField(
    value,
    onChange,
    label = { Text(label) },
    singleLine = true,
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    modifier = modifier,
)

@Composable
private fun PerAmount(s: FoodFormState, vm: FoodFormViewModel, pad: PadState<FormKey>, simple: Boolean, modifier: Modifier = Modifier) {
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        NumberField("Amount", LabelField.PER, s.text[LabelField.PER].orEmpty(), pad, Modifier.weight(1f))
        ChoiceField("Unit", s.unit, LabelUnits, { u ->
            if (u == FoodUnit.MEASURE) "serving, scoop, bar…" else FoodUnits.label(u, s.system)
        }, { u ->
            // "100" only makes sense for g and ml.
            val per = if (u == FoodUnit.G || u == FoodUnit.ML) "100" else "1"
            vm.edit {
                it.copy(
                    unit = u,
                    text = it.text + (LabelField.PER to per),
                    metricIsMl =
                        u == FoodUnit.FLOZ_US || u == FoodUnit.FLOZ_IMP
                )
            }
        }, Modifier.weight(1.3f))
    }
    if (simple) return
    if (s.unit ==
        FoodUnit.MEASURE
    ) {
        WordField("Name of one (scoop, slice, bar…)", s.servingName, modifier) { v -> vm.edit { it.copy(servingName = v) } }
    }
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        val optional = if (s.unit == FoodUnit.MEASURE) "" else " (optional)"
        NumberField("Weighs$optional", LabelField.METRIC, s.text[LabelField.METRIC].orEmpty(), pad, Modifier.weight(1.3f))
        val units = if (s.unit.dimension == FoodDimension.MASS) listOf(false) else listOf(false, true)
        ChoiceField("", s.metricIsMl, units, { if (it) "ml" else "g" }, { v -> vm.edit { it.copy(metricIsMl = v) } }, Modifier.weight(1f))
    }
    Text(
        "Example: “2 tbsp (32 g)”. With the weight, IronLog also learns what a spoon or cup of this food weighs.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

@Composable
private fun LabelNumbers(s: FoodFormState, pad: PadState<FormKey>) {
    val fields = listOf(
        LabelField.KCAL to "Energy",
        LabelField.PROTEIN to "Protein",
        LabelField.CARBS to "Carbs",
        LabelField.FAT to "Fat",
        LabelField.FIBRE to "Fibre (optional)",
        LabelField.SUGAR to "Sugar (optional)",
        LabelField.SAT_FAT to "Saturated fat (optional)",
        LabelField.SALT to if (s.asSodium) "Sodium (optional)" else "Salt (optional)",
    )
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        fields.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (f, label) ->
                    val unit = when {
                        f == LabelField.KCAL -> s.energyUnit.label
                        f == LabelField.SALT && s.asSodium -> "mg"
                        else -> "g"
                    }
                    NumberField(label, f, s.text[f].orEmpty(), pad, Modifier.weight(1f).height(64.dp), unit, missing = f in s.missing)
                }
            }
        }
    }
}

/** Amounts as on the label (US labels print them in mg or mcg next to the %). */
@Composable
private fun MicroNumbers(s: FoodFormState, pad: PadState<FormKey>) {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Nutrient.MICROS.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { n ->
                    val key = MicroKey(n)
                    NumberField(n.label, key, s.text[key].orEmpty(), pad, Modifier.weight(1f).height(64.dp), n.unit)
                }
            }
        }
    }
}

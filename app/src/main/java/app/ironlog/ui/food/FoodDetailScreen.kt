package app.ironlog.ui.food

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.FoodMeasureEntity
import app.ironlog.data.food.FoodDetail
import app.ironlog.data.food.FoodRepository
import app.ironlog.data.food.label
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.AmountText
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.calc.ServingParser
import app.ironlog.domain.calc.TypedAmount
import app.ironlog.domain.model.DataQuality
import app.ironlog.domain.model.FoodBasis
import app.ironlog.domain.model.FoodSettings
import app.ironlog.domain.model.FoodSource
import app.ironlog.domain.model.FoodUnit
import app.ironlog.domain.model.MeasureSource
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.theme.BigNumberStyle
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class FoodDetailViewModel @Inject constructor(
    private val foods: FoodRepository,
    private val sharer: FoodSharer,
    settings: SettingsRepository,
    val messages: FoodMessages,
) : ViewModel() {
    private val id = MutableStateFlow(0L)
    val food: StateFlow<FoodDetail?> =
        id.flatMapLatest { foods.observeDetail(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val settings: StateFlow<FoodSettings> =
        settings.settings.map { it.food }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FoodSettings())

    /** Null for foods that aren't recipes. */
    val archived: StateFlow<Boolean?> =
        combine(id, foods.index) { i, l -> l.firstOrNull { it.id == i && it.source == FoodSource.RECIPE }?.archived }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun open(foodId: Long) {
        id.value = foodId
    }

    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    fun favourite(d: FoodDetail) = run { foods.setFavourite(d.id, !d.food.isFavorite) }

    fun archive(d: FoodDetail, on: Boolean) = run {
        foods.setArchived(d.id, on)
        val text = if (on) "Archived. Find it under Recipes → Show archived." else "Back in your recipes"
        messages.show(text, "Undo") { foods.setArchived(d.id, !on) }
    }

    fun share(context: android.content.Context, d: FoodDetail) = run { sharer.recipe(context, d.id) }

    fun refresh(d: FoodDetail) = run { messages.show(foods.refresh(d.id)) }

    fun delete(d: FoodDetail, onDone: () -> Unit) = run {
        foods.delete(d.id)
        messages.show("${d.food.name} deleted. Past entries stay.", "Undo") { foods.restore(d.id) }
        onDone()
    }

    /** "1 cup" typed as a name becomes a real volume, so it also gives the food's density. */
    fun saveMeasure(d: FoodDetail, m: FoodMeasureEntity?, label: String, value: Double, isMl: Boolean) = run {
        val p = ServingParser.parse(label.trim().ifEmpty { "1 serving" })
        val s = if (isMl) p.copy(label = label.trim(), ml = value) else p.copy(label = label.trim(), grams = value)
        foods.saveMeasure(d.id, m?.id, s)
    }

    fun deleteMeasure(d: FoodDetail, m: FoodMeasureEntity) = run { foods.deleteMeasure(d.id, m.id) }
}

/** Food detail (F-S5): values, measures, source, favourite, edit, refresh. */
@Composable
fun FoodDetailScreen(
    foodId: Long,
    onBack: () -> Unit,
    /** Opens the recipe editor; null inside the editors. */
    onRecipe: ((foodId: Long, copy: Boolean) -> Unit)? = null,
    vm: FoodDetailViewModel = hiltViewModel(),
) {
    val d by vm.food.collectAsStateWithLifecycle()
    val s by vm.settings.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(foodId) { vm.open(foodId) }
    FoodSnacks(vm.messages, snackbar)
    val food = d?.takeIf { it.id == foodId }
    if (editing) {
        BackHandler { editing = false }
        FoodFormScreen(remember { FoodFormInit(foodId) }, onBack = { editing = false }, onSaved = { editing = false })
        return
    }
    Scaffold(
        topBar = {
            BackTopBar("Food", onBack) {
                if (food != null) {
                    IconButton(onClick = { vm.favourite(food) }) {
                        val on = food.food.isFavorite
                        Icon(
                            if (on) Icons.Filled.Star else Icons.Outlined.StarOutline,
                            if (on) "Remove from favourites" else "Add to favourites"
                        )
                    }
                    IconButton(onClick = { vm.delete(food, onBack) }) { Icon(Icons.Default.Delete, contentDescription = "Delete food") }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (food == null) return@Scaffold
        val f = food.food
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(f.name, style = MaterialTheme.typography.headlineSmall)
                f.brand?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                Text(source(food), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SectionHeader("Nutrition")
            Values(if (f.basis == FoodBasis.PER_100G) "100 g" else "100 ml", food.spec.per100, s)
            val serving = FoodUnits.defaultAmount(food.spec)
            if (serving.unit == FoodUnit.MEASURE) {
                FoodUnits.nutrients(food.spec, serving)?.let { Values(food.measureLabel(serving.measureId) ?: "1 serving", it, s) }
            }
            AllNutrients(food, s)
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val wide = Modifier.fillMaxWidth().height(56.dp)
                if (f.source != FoodSource.RECIPE) {
                    OutlinedButton({ editing = true }, wide) { Text("Edit values") }
                } else if (onRecipe != null) {
                    OutlinedButton({ onRecipe(f.id, false) }, wide) { Text("Edit recipe") }
                    OutlinedButton({ onRecipe(f.id, true) }, wide) { Text("Duplicate recipe") }
                    ShareAndArchive(food, vm, wide)
                }
                if (f.source == FoodSource.OFF && s.onlineLookups) {
                    OutlinedButton({ vm.refresh(food) }, wide) { Text("Refresh from Open Food Facts") }
                }
            }
            Measures(food, vm)
        }
    }
}

@Composable
private fun ShareAndArchive(food: FoodDetail, vm: FoodDetailViewModel, modifier: Modifier) {
    val archived by vm.archived.collectAsStateWithLifecycle()
    val context = LocalContext.current
    OutlinedButton({ vm.share(context, food) }, modifier) { Text("Share recipe") }
    archived?.let { on ->
        OutlinedButton({ vm.archive(food, !on) }, modifier) { Text(if (on) "Take out of the archive" else "Archive recipe") }
    }
}

private fun source(d: FoodDetail): String {
    val f = d.food
    return listOfNotNull(
        when (f.source) {
            FoodSource.OFF -> "© Open Food Facts contributors, ODbL"
            FoodSource.GENERIC -> "USDA FoodData Central"
            else -> f.source.label
        },
        "edited by you".takeIf { f.isUserEdited },
        "calories computed".takeIf { f.dataQuality == DataQuality.COMPUTED_KCAL },
        f.barcode?.let { "barcode $it" },
    ).joinToString(" · ")
}

@Composable
private fun Values(per: String, n: Nutrients, s: FoodSettings) {
    Column(Modifier.fillMaxWidth().padding(16.dp, 6.dp)) {
        Text(per, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            "${FoodFmt.energy(n.kcal, s.energyUnit)} · P ${FoodUnits.number(n.proteinG)} g · C ${FoodUnits.number(n.carbsG)} g · " +
                "F ${FoodUnits.number(n.fatG)} g",
            style = MaterialTheme.typography.titleMedium,
        )
        val extras = FoodFmt.extras(n)
        if (extras.isNotEmpty()) Text(extras, style = MaterialTheme.typography.bodySmall)
    }
}

/** Pie, vitamins, minerals and the rest, for a serving (or 100 g / ml when the food has none). */
@Composable
private fun AllNutrients(d: FoodDetail, s: FoodSettings) {
    var open by remember(d.id) { mutableStateOf(false) }
    TextButton({ open = !open }, Modifier.padding(horizontal = 4.dp).heightIn(min = 48.dp)) {
        Text(if (open) "Hide vitamins and minerals" else "Vitamins, minerals and more")
    }
    if (!open) return
    val amount = FoodUnits.defaultAmount(d.spec)
    val n = FoodUnits.nutrients(d.spec, amount) ?: return
    Text(
        "In ${FoodUnits.amountText(amount, d.measureLabel(amount.measureId), s.measureSystem)}",
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    MacroPieRow(n, 96.dp, Modifier.padding(16.dp, 8.dp), surface = MaterialTheme.colorScheme.background)
    NutrientList(listOf(n), null, s.energyUnit, skipMain = true)
}

@Composable
private fun Measures(d: FoodDetail, vm: FoodDetailViewModel) {
    var open by remember { mutableStateOf(false) }
    var edited by remember { mutableStateOf<FoodMeasureEntity?>(null) }
    SectionHeader("Measures")
    d.measures.forEach { m ->
        val fixed = m.source == MeasureSource.RECIPE_PORTION
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = !fixed) {
                edited = m
                open = true
            }.padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val size = listOfNotNull(m.grams?.let { "${FoodUnits.number(it)} g" }, m.ml?.let { "${FoodUnits.number(it)} ml" })
            Text(m.label, Modifier.weight(1f))
            Text(size.joinToString(" · ").ifEmpty { "weight unknown" }, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!fixed) {
                IconButton(onClick = { vm.deleteMeasure(d, m) }) { Icon(Icons.Default.Delete, contentDescription = "Delete ${m.label}") }
            }
        }
        HorizontalDivider()
    }
    ActionRow(Icons.Default.Add, "Add a measure (1 cup, 1 slice, 1 scoop…)") {
        edited = null
        open = true
    }
    if (open) {
        MeasureSheet(d, edited, onSave = { label, v, ml ->
            vm.saveMeasure(d, edited, label, v, ml)
            open = false
        }, onDismiss = { open = false })
    }
}

/** "1 cup" = 250 g. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MeasureSheet(d: FoodDetail, m: FoodMeasureEntity?, onSave: (String, Double, Boolean) -> Unit, onDismiss: () -> Unit) {
    val liquid = d.food.basis == FoodBasis.PER_100ML
    var label by remember { mutableStateOf(m?.label ?: "1 ") }
    var ml by remember { mutableStateOf(if (m == null) liquid else m.grams == null && m.ml != null) }
    var text by remember { mutableStateOf((if (ml) m?.ml else m?.grams)?.let { FoodUnits.qtyText(it) }.orEmpty()) }
    var fresh by remember { mutableStateOf(true) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WordField("Measure, with its number (1 cup, 1 slice)", label, Modifier.fillMaxWidth()) { label = it }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("= ${text.ifEmpty { "–" }}", style = BigNumberStyle, modifier = Modifier.weight(1f))
                FilterChip(!ml, { ml = false }, { Text("g") }, Modifier.heightIn(min = 48.dp))
                FilterChip(ml, { ml = true }, { Text("ml") }, Modifier.heightIn(min = 48.dp))
            }
            NumPad(onDigit = {
                text = AmountText.type(text, it, fresh)
                fresh = false
            }, onBackspace = {
                text = if (fresh) "" else text.dropLast(1)
                fresh = false
            })
            val v = text.toDoubleOrNull()?.takeIf { it > 0 }
            BigButton("Save", { v?.let { onSave(label, it, ml) } }, Modifier.fillMaxWidth(), enabled = v != null && label.isNotBlank())
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
        }
    }
}

/** kcal of an item list row; 0 while its weight is unknown. */
internal fun FoodDetail.kcalOf(a: TypedAmount): Double = FoodUnits.nutrients(spec, a)?.kcal ?: 0.0

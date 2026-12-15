package app.ironlog.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.BarEntity
import app.ironlog.data.db.PlateEntity
import app.ironlog.data.repo.PlateRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.WeightUnit
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.KeypadMode
import app.ironlog.ui.components.KeypadRequest
import app.ironlog.ui.components.KeypadSheet
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.components.StepperRow
import app.ironlog.ui.format.PlateText
import app.ironlog.ui.theme.BigNumberStyle
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class PlatesViewModel @Inject constructor(private val repo: PlateRepository, settings: SettingsRepository) : ViewModel() {
    val plates: StateFlow<List<PlateEntity>> = repo.plates.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val bars: StateFlow<List<BarEntity>> = repo.bars.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val unit: StateFlow<WeightUnit?> = kotlinx.coroutines.flow.flow { emit(settings.current().unitWeight) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun addPlate(weight: Double, unit: WeightUnit) {
        viewModelScope.launch { repo.addPlate(weight, unit, pairs = 2) }
    }

    fun pairs(p: PlateEntity, delta: Int) {
        viewModelScope.launch { repo.updatePlate(p.copy(pairs = (p.pairs + delta).coerceIn(0, MAX_PAIRS))) }
    }

    fun deletePlate(p: PlateEntity) {
        viewModelScope.launch { repo.deletePlate(p.id) }
    }

    fun addBar(name: String, weight: Double, unit: WeightUnit) {
        viewModelScope.launch { repo.addBar(name, weight, unit) }
    }

    fun deleteBar(b: BarEntity) {
        viewModelScope.launch { repo.deleteBar(b.id) }
    }

    /** One default bar per unit. */
    fun makeDefault(b: BarEntity) {
        viewModelScope.launch {
            bars.value.filter { it.nominalUnit == b.nominalUnit }.forEach { repo.updateBar(it.copy(isDefault = it.id == b.id)) }
        }
    }

    companion object {
        const val MAX_PAIRS = 20
    }
}

/** Plates & bars (SPEC F11.2). Each keeps its nominal unit. */
@Composable
fun PlatesScreen(onBack: () -> Unit, vm: PlatesViewModel = hiltViewModel()) {
    val plates by vm.plates.collectAsStateWithLifecycle()
    val bars by vm.bars.collectAsStateWithLifecycle()
    var addPlate by remember { mutableStateOf<WeightUnit?>(null) }
    var addBar by remember { mutableStateOf<WeightUnit?>(null) }
    Scaffold(topBar = { BackTopBar("Plates & bars", onBack) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            WeightUnit.entries.forEach { unit ->
                SectionHeader("${unit.label} plates (pairs)") {
                    IconButton(onClick = { addPlate = unit }) { Icon(Icons.Default.Add, contentDescription = "Add ${unit.label} plate") }
                }
                plates.filter { it.nominalUnit == unit }.sortedByDescending { it.weight }.forEach { p ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            StepperRow("${Units.formatNumber(p.weight)} ${unit.label}", "${p.pairs}", onMinus = {
                                vm.pairs(p, -1)
                            }, onPlus = { vm.pairs(p, 1) })
                        }
                        IconButton(onClick = { vm.deletePlate(p) }) { Icon(Icons.Default.Close, contentDescription = "Delete plate") }
                    }
                }
            }
            WeightUnit.entries.forEach { unit ->
                SectionHeader("${unit.label} bars") {
                    IconButton(onClick = { addBar = unit }) { Icon(Icons.Default.Add, contentDescription = "Add ${unit.label} bar") }
                }
                bars.filter { it.nominalUnit == unit }.forEach { b ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = b.isDefault, onClick = { vm.makeDefault(b) })
                        Text("${b.name} · ${Units.formatNumber(b.weight)} ${unit.label}", Modifier.weight(1f))
                        IconButton(onClick = { vm.deleteBar(b) }) { Icon(Icons.Default.Close, contentDescription = "Delete bar") }
                    }
                }
            }
        }
    }
    addPlate?.let { unit ->
        WeightDialog("Add ${unit.label} plate", withName = false, onDismiss = { addPlate = null }) { _, w ->
            vm.addPlate(w, unit)
            addPlate = null
        }
    }
    addBar?.let { unit ->
        WeightDialog("Add ${unit.label} bar", withName = true, onDismiss = { addBar = null }) { name, w ->
            vm.addBar(name.ifBlank { "Bar" }, w, unit)
            addBar = null
        }
    }
}

@Composable
private fun WeightDialog(title: String, withName: Boolean, onDismiss: () -> Unit, onSave: (String, Double) -> Unit) {
    var name by remember { mutableStateOf("") }
    var weight by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (withName) OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(
                    weight,
                    { weight = it.filter { c -> c.isDigit() || c == '.' } },
                    label = { Text("Weight") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { weight.toDoubleOrNull()?.takeIf { it > 0 }?.let { onSave(name, it) } }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Standalone plate calculator (SPEC F11.1, S23). */
@Composable
fun PlateCalculatorScreen(onBack: () -> Unit, vm: PlatesViewModel = hiltViewModel()) {
    val plates by vm.plates.collectAsStateWithLifecycle()
    val bars by vm.bars.collectAsStateWithLifecycle()
    val defaultUnit by vm.unit.collectAsStateWithLifecycle()
    var unit by remember { mutableStateOf<WeightUnit?>(null) }
    LaunchedEffect(defaultUnit) { if (unit == null) unit = defaultUnit }
    var target by remember { mutableStateOf("") }
    var keypad by remember { mutableStateOf(false) }
    var barId by remember { mutableStateOf<Long?>(null) }
    Scaffold(topBar = { BackTopBar("Plate calculator", onBack) }) { padding ->
        val u = unit ?: return@Scaffold
        val unitBars = bars.filter { it.nominalUnit == u }
        val bar = unitBars.firstOrNull { it.id == barId } ?: PlateText.barFor(bars, u)
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WeightUnit.entries.forEach { w -> FilterChip(selected = u == w, onClick = { unit = w }, label = { Text(w.label) }) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                unitBars.forEach { b ->
                    FilterChip(selected = bar?.id == b.id, onClick = {
                        barId = b.id
                    }, label = { Text("${b.name} ${Units.formatNumber(b.weight)}") })
                }
            }
            TextButton(onClick = { keypad = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp)) {
                Text(
                    if (target.isEmpty()) "Tap to enter weight" else "$target ${u.label}",
                    style = BigNumberStyle,
                    textAlign = TextAlign.Center
                )
            }
            val t = target.toDoubleOrNull()
            when {
                bar == null -> Text("Add a ${u.label} bar in Plates & bars.")
                t != null -> Text(
                    PlateText.describe(PlateRepository.calculate(t, bar, plates, u), u),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
    if (keypad) {
        // Built once per opening: the sheet resets its text whenever the request changes.
        val request = remember {
            KeypadRequest(
                "Target weight",
                KeypadMode.WEIGHT,
                target,
                increment = if (unit ==
                    WeightUnit.KG
                ) {
                    2.5
                } else {
                    5.0
                },
                unitLabel = unit?.label.orEmpty()
            )
        }
        KeypadSheet(
            request,
            onChange = { target = it },
            onDone = { keypad = false },
        )
    }
}

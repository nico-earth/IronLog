package app.ironlog.ui.food

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ironlog.data.db.FoodLogEntity
import app.ironlog.data.db.TemplateWithItems
import app.ironlog.data.food.nutrients
import app.ironlog.domain.calc.AmountText
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.model.EnergyUnit
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.EmptyState
import app.ironlog.ui.format.Fmt

/** Sheets and dialogs of the diary. */
@Composable
fun FoodDialogs(d: FoodDialog, s: FoodUiState, vm: FoodViewModel, nav: FoodNav) {
    val close = { vm.onEvent(FoodEvent.Show(null)) }
    val templates by vm.templates.collectAsStateWithLifecycle()
    when (d) {
        is FoodDialog.EditEntry -> AmountSheet(
            d.request,
            onConfirm = { vm.onEvent(EntryEvent.SaveEntry(d.log, it)) },
            onDismiss = close,
            onDetail = {
                close()
                nav.openFood(d.request.food.id)
            },
            onDelete = { vm.onEvent(EntryEvent.Delete(listOf(d.log.id))) },
        )
        is FoodDialog.Nutrition ->
            NutritionSheet(d.title, remember(d) { d.entries.map { it.nutrients() } }, s.target, s.settings.energyUnit, close)
        is FoodDialog.QuickAdd -> QuickAddSheet(
            d.entry,
            s.settings.energyUnit,
            onSave = { name, n -> vm.onEvent(FoodEvent.QuickAdd(d.slotId, name, n, d.entry)) },
            onDismiss = close,
        )
        is FoodDialog.Templates -> TemplateSheet(
            d.slot.name,
            remember(templates, d.slot.id) { templates.forSlot(d.slot.id) },
            onPick = { vm.onEvent(FoodEvent.ApplyTemplate(it, d.slot.id)) },
            onAdjust = { vm.onEvent(FoodEvent.AdjustTemplate(it, d.slot.id)) },
            onManage = {
                close()
                nav.openTemplates()
            },
            onDismiss = close,
        )
        is FoodDialog.Adjust -> Adjust(d, vm::onEvent, close)
        is FoodDialog.SaveTemplate -> {
            val slot = d.slot ?: s.slots.firstOrNull { x -> x.entries.any { it.id in d.ids } }?.slot
            NameDialog("Save as template", "Usual ${slot?.name?.lowercase() ?: "meal"}", close) {
                vm.onEvent(FoodEvent.SaveTemplate(d.ids, it, slot?.id))
            }
        }
        is FoodDialog.MoveOrCopy -> MoveOrCopyDialog(d, s, vm::onEvent, close)
    }
}

/** One amount sheet per food of the template; closing any of them logs nothing. */
@Composable
private fun Adjust(d: FoodDialog.Adjust, onEvent: (FoodEvent) -> Unit, onDismiss: () -> Unit) {
    val n = d.done.size
    val item = d.items.getOrNull(n) ?: return
    val last = n == d.items.lastIndex
    val confirm = if (last) "Log ${Fmt.count(d.items.size, "food")}" else "Next (${n + 1} of ${d.items.size})"
    AmountSheet(
        remember(d) { AmountRequest(item.food, item.amount, confirm = confirm) },
        onConfirm = { r ->
            val done = d.done + r.amount
            onEvent(if (last) FoodEvent.ApplyTemplate(d.template, d.slotId, done) else FoodEvent.Show(d.copy(done = done)))
        },
        onDismiss = onDismiss,
    )
}

/** Templates made for this meal first, then by use (N6.4). */
fun List<TemplateWithItems>.forSlot(slotId: Long?): List<TemplateWithItems> =
    sortedWith(compareBy({ if (it.template.defaultMealSlotId == slotId) 0 else 1 }, { -it.template.useCount }, { it.template.name }))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TemplateSheet(
    slot: String,
    templates: List<TemplateWithItems>,
    onPick: (TemplateWithItems) -> Unit,
    onAdjust: (TemplateWithItems) -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text("Log a template to $slot", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp))
        if (templates.isEmpty()) {
            EmptyState("No templates yet", "Log a meal, then ⋮ → Save as template on its card.")
        }
        LazyColumn(Modifier.weight(1f, fill = false)) {
            items(templates, key = { it.template.id }) { t ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(
                        Modifier.weight(1f).heightIn(min = 64.dp).clickable { onPick(t) }.padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Text(t.template.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            Fmt.count(t.items.size, "food"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { onAdjust(t) }, modifier = Modifier.heightIn(min = 56.dp)) { Text("Adjust") }
                }
                HorizontalDivider()
            }
        }
        TextButton(onClick = onManage, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).navigationBarsPadding()) {
            Text("Create or edit templates")
        }
    }
}

@Composable
fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, confirm: String = "Save", onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                name,
                { name = it },
                label = { Text("Name") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(name.trim()) }, enabled = name.isNotBlank()) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun MoveOrCopyDialog(d: FoodDialog.MoveOrCopy, s: FoodUiState, onEvent: (FoodEvent) -> Unit, onDismiss: () -> Unit) {
    var date by remember { mutableStateOf(if (d.copy) s.today else s.date) }
    var slotId by remember { mutableStateOf(s.slots.firstOrNull { x -> x.entries.any { it.id in d.ids } }?.slot?.id) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (d.copy) "Copy to" else "Move to") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (d.copy) {
                    SlotAndDate(emptyList(), null, date, s.today, onSlot = {}, onDate = { date = it })
                }
                s.slots.forEach { x ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { slotId = x.slot.id },
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.RadioButton(slotId == x.slot.id, onClick = { slotId = x.slot.id })
                        Text(x.slot.name)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                slotId?.let { onEvent(if (d.copy) EntryEvent.Copy(d.ids, it, date) else EntryEvent.Move(d.ids, it)) }
            }) { Text(if (d.copy) "Copy" else "Move") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private enum class Quick(val label: String) { ENERGY("Calories"), PROTEIN("Protein"), CARBS("Carbs"), FAT("Fat") }

/** Quick add (N1.6): calories and protein, the rest optional. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickAddSheet(entry: FoodLogEntity?, energy: EnergyUnit, onSave: (String, Nutrients) -> Unit, onDismiss: () -> Unit) {
    val toKcal = if (energy == EnergyUnit.KCAL) 1.0 else 1 / FoodUnits.KJ_PER_KCAL
    val values = remember(entry) {
        mutableStateMapOf<Quick, String>().apply {
            entry?.nutrients()?.let { n ->
                put(Quick.ENERGY, FoodUnits.qtyText(n.kcal / toKcal))
                put(Quick.PROTEIN, FoodUnits.qtyText(n.proteinG))
                put(Quick.CARBS, FoodUnits.qtyText(n.carbsG))
                put(Quick.FAT, FoodUnits.qtyText(n.fatG))
            }
        }
    }
    var name by remember(entry) { mutableStateOf(entry?.name.orEmpty()) }
    val pad = rememberPad<Quick>()
    if (pad.active == null) pad.open(Quick.ENERGY)
    val focus = LocalFocusManager.current
    fun v(q: Quick) = values[q]?.toDoubleOrNull() ?: 0.0
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(if (entry == null) "Quick add" else "Edit quick add", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                name,
                { name = it },
                label = { Text("Name (optional)") },
                placeholder = { Text("Restaurant pasta") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions { focus.clearFocus() },
                modifier = Modifier.fillMaxWidth(),
            )
            Quick.entries.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { q ->
                        val unit = if (q == Quick.ENERGY) energy.label else "g"
                        NumberField(q.label, q, values[q].orEmpty(), pad, Modifier.weight(1f), unit)
                    }
                }
            }
            val active = pad.active ?: Quick.ENERGY
            NumPad(
                onDigit = {
                    values[active] = AmountText.type(values[active].orEmpty(), it, pad.fresh)
                    pad.fresh = false
                },
                onBackspace = {
                    values[active] = if (pad.fresh) "" else values[active].orEmpty().dropLast(1)
                    pad.fresh = false
                },
            )
            BigButton(
                if (entry == null) "Add" else "Save",
                onClick = { onSave(name, Nutrients(v(Quick.ENERGY) * toKcal, v(Quick.PROTEIN), v(Quick.CARBS), v(Quick.FAT))) },
                enabled = v(Quick.ENERGY) > 0 || v(Quick.PROTEIN) > 0,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
        }
    }
}

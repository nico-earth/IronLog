package app.ironlog.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.ironlog.data.repo.Burn
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.model.EnergyUnit
import java.util.Locale
import kotlin.math.roundToInt

/** "≈ 290 kcal" for an estimate, "290 kcal" for the user's own number. Null when there is neither. */
fun Burn.text(): String? = kcal?.let { (if (own == null) "≈ " else "") + energyText(it, unit) }

private fun energyText(kcal: Int, unit: EnergyUnit) =
    "${String.format(Locale.getDefault(), "%,d", FoodUnits.energy(kcal.toDouble(), unit))} ${unit.label}"

/** The calories of a session as a button; opens the reasons and "use my own number". */
@Composable
fun BurnButton(burn: Burn?, onOwn: (Int?) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    if (burn == null) return
    TextButton(onClick = { open = true }, modifier = modifier.heightIn(min = 48.dp)) {
        Text(burn.text()?.let { "$it burnt" } ?: "Calories burnt: add")
    }
    if (open) BurnSheet(burn, onOwn) { open = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BurnSheet(burn: Burn, onOwn: (Int?) -> Unit, onDismiss: () -> Unit) {
    var typing by remember { mutableStateOf(false) }
    if (typing) {
        OwnNumber(burn, onOwn, onDismiss)
        return
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(burn.text()?.let { "$it burnt" } ?: "Calories burnt", style = MaterialTheme.typography.headlineSmall)
            if (burn.own != null) {
                Text(
                    listOfNotNull(
                        "Your own number.",
                        burn.estimate?.let {
                            "The estimate is ${energyText(it.kcal, burn.unit)}."
                        }
                    ).joinToString(" ")
                )
            }
            if (burn.estimate == null) {
                Text(
                    if (burn.noWeight) {
                        "No estimate yet: log your body weight first (Progress → Body)."
                    } else {
                        "No estimate: this session has no completed sets, time or distance."
                    },
                )
            }
            burn.estimate?.why?.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
            Text(
                "Active calories: without what your body burns at rest anyway. Watches and machines often show the total, " +
                    "which is higher. Expect about 10–15 % error for runs and walks, 30 % or more for lifting.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            BigButton("Use my own number", onClick = { typing = true }, modifier = Modifier.fillMaxWidth())
            if (burn.own != null) {
                OutlinedButton(
                    onClick = {
                        onOwn(null)
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                ) { Text("Back to the estimate") }
            }
        }
    }
}

@Composable
private fun OwnNumber(burn: Burn, onOwn: (Int?) -> Unit, onDismiss: () -> Unit) {
    val scale = if (burn.unit == EnergyUnit.KCAL) 1.0 else FoodUnits.KJ_PER_KCAL
    var text by remember { mutableStateOf(burn.kcal?.let { (it * scale).roundToInt().toString() }.orEmpty()) }
    val request = remember {
        KeypadRequest(title = "Active calories", mode = KeypadMode.REPS, initial = text, increment = STEP, unitLabel = burn.unit.label)
    }
    KeypadSheet(
        request = request,
        onChange = { text = it },
        onDone = {
            text.toDoubleOrNull()?.let { onOwn((it / scale).roundToInt()) }
            onDismiss()
        },
        onDismiss = onDismiss,
        doneLabel = "Save",
    )
}

private const val STEP = 10.0

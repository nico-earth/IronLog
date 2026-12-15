package app.ironlog.ui.cardio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.ironlog.data.db.SetLogEntity
import app.ironlog.domain.calc.CardioCalc
import app.ironlog.domain.calc.Pace
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.DistanceUnit
import app.ironlog.ui.components.KeypadMode
import app.ironlog.ui.components.KeypadRequest
import app.ironlog.ui.components.KeypadSheet
import app.ironlog.ui.theme.NumberStyle

/** Optional manual-cardio fields (SPEC F6.1). Ints are stored as Int columns, the others as Double. */
enum class CardioExtra(val label: String, val unit: String, val decimal: Boolean) {
    CALORIES("Calories", "kcal", false),
    AVG_HR("Avg heart rate", "bpm", false),
    MAX_HR("Max heart rate", "bpm", false),
    INCLINE("Incline", "%", true),
    LEVEL("Level", "", true),
}

fun SetLogEntity.extra(e: CardioExtra): Double? = when (e) {
    CardioExtra.CALORIES -> calories?.toDouble()
    CardioExtra.AVG_HR -> avgHr?.toDouble()
    CardioExtra.MAX_HR -> maxHr?.toDouble()
    CardioExtra.INCLINE -> inclinePct
    CardioExtra.LEVEL -> level
}

fun SetLogEntity.withExtra(e: CardioExtra, v: Double?): SetLogEntity = when (e) {
    CardioExtra.CALORIES -> copy(calories = v?.toInt())
    CardioExtra.AVG_HR -> copy(avgHr = v?.toInt())
    CardioExtra.MAX_HR -> copy(maxHr = v?.toInt())
    CardioExtra.INCLINE -> copy(inclinePct = v)
    CardioExtra.LEVEL -> copy(level = v)
}

fun formatExtra(e: CardioExtra, v: Double?): String =
    v?.let { "${Units.formatDecimals(it, if (e.decimal) 1 else 0)} ${e.unit}".trim() } ?: "–"

/** F6.2: pace for running-type machines, speed for bikes; "" until both distance and time are in. */
fun cardioPaceText(exerciseName: String, durationSec: Int?, distanceM: Double?, unit: DistanceUnit): String {
    if (durationSec == null || distanceM == null || durationSec <= 0 || distanceM <= 0) return ""
    return if (CardioCalc.usesSpeed(exerciseName)) {
        Units.formatSpeed(Pace.kmh(durationSec.toDouble(), distanceM), unit)
    } else {
        Units.formatPace(Pace.secPerKm(durationSec.toDouble(), distanceM), unit)
    }
}

/** Tappable rows for the extras; each opens [CardioExtraKeypad]. */
@Composable
fun CardioExtraRows(value: (CardioExtra) -> Double?, onEdit: (CardioExtra) -> Unit) {
    Column {
        CardioExtra.entries.forEach { e ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { onEdit(e) }.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(e.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Text(formatExtra(e, value(e)), style = NumberStyle)
            }
            HorizontalDivider()
        }
    }
}

/** Keypad for one extra; Done with an empty value clears it. */
@Composable
fun CardioExtraKeypad(e: CardioExtra, current: Double?, onDone: (Double?) -> Unit, onDismiss: () -> Unit) {
    var text by remember(e) { mutableStateOf(current?.let { Units.formatDecimals(it, if (e.decimal) 1 else 0) }.orEmpty()) }
    val request = remember(e) {
        KeypadRequest(
            title = "${e.label} (optional)",
            mode = if (e.decimal) KeypadMode.WEIGHT else KeypadMode.REPS,
            initial = text,
            increment = if (e.decimal) 0.5 else 1.0,
            unitLabel = e.unit,
        )
    }
    KeypadSheet(request = request, onChange = { text = it }, onDone = { onDone(text.toDoubleOrNull()) }, onDismiss = onDismiss)
}

/** In-workout extras for one cardio set (long-press on its row). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CardioExtrasSheet(set: SetLogEntity, onSave: (CardioExtra, Double?) -> Unit, onNotes: () -> Unit, onDismiss: () -> Unit) {
    var editing by remember { mutableStateOf<CardioExtra?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text("Cardio details", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp))
            CardioExtraRows(value = { set.extra(it) }, onEdit = { editing = it })
            TextButton(onClick = onNotes, modifier = Modifier.padding(8.dp).heightIn(min = 48.dp)) { Text("Set notes…") }
        }
    }
    editing?.let { e ->
        CardioExtraKeypad(e, set.extra(e), onDone = {
            onSave(e, it)
            editing = null
        }, onDismiss = { editing = null })
    }
}

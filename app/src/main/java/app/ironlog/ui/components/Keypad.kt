package app.ironlog.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.ironlog.domain.calc.Units
import app.ironlog.ui.theme.BigNumberStyle
import kotlin.math.max

enum class KeypadMode(val decimal: Boolean) {
    WEIGHT(true),
    REPS(false),
    RPE(true),
    DURATION(false),
    DISTANCE(true),

    /** Per-side reps for exercises logged left/right (M5). */
    REPS_LEFT(false),
    REPS_RIGHT(false),

    /** Per-side weights (Dec 2026): a lighter dumbbell on one side. */
    WEIGHT_LEFT(true),
    WEIGHT_RIGHT(true),

    /** Per-side times (Dec 2026): left and right side plank. */
    DURATION_LEFT(false),
    DURATION_RIGHT(false),
    ;

    /** Typed as m:ss digits. */
    val isTime: Boolean get() = this == DURATION || this == DURATION_LEFT || this == DURATION_RIGHT
}

/** What the keypad edits. [initial] is display text (weight in display unit, duration as m:ss digits). */
data class KeypadRequest(
    val title: String,
    val mode: KeypadMode,
    val initial: String,
    val increment: Double = 1.0,
    val unitLabel: String = "",
    val sameAsPrevious: String? = null,
    val hasNext: Boolean = false,
    val showPlates: Boolean = false,
)

/** Text editing rules of the keypad (pure, unit-tested). */
object KeypadLogic {
    private const val MAX_LEN = 7

    /** [fresh]: the first key replaces the prefilled value instead of appending to it. */
    fun type(text: String, key: Char, mode: KeypadMode, fresh: Boolean): String {
        val base = if (fresh) "" else text
        return when {
            key == '.' && (!mode.decimal || '.' in base) -> base
            key == '.' && base.isEmpty() -> "0."
            base.length >= MAX_LEN -> base
            base == "0" && key != '.' -> key.toString()
            else -> base + key
        }
    }

    fun backspace(text: String): String = text.dropLast(1)

    fun step(text: String, mode: KeypadMode, delta: Double): String = when (mode) {
        KeypadMode.DURATION, KeypadMode.DURATION_LEFT, KeypadMode.DURATION_RIGHT -> {
            val sec = max(0, (digitsToSeconds(text) ?: 0) + delta.toInt())
            secondsToDigits(sec)
        }
        else -> Units.formatNumber(max(0.0, (text.toDoubleOrNull() ?: 0.0) + delta))
    }

    /** "130" -> 1:30 -> 90 s. Last two digits are seconds. */
    fun digitsToSeconds(digits: String): Int? {
        val n = digits.toIntOrNull() ?: return null
        return (n / 100) * 60 + n % 100
    }

    fun secondsToDigits(sec: Int): String = if (sec <= 0) "" else ((sec / 60) * 100 + sec % 60).toString()

    fun durationLabel(digits: String): String {
        val n = digits.toIntOrNull() ?: 0
        return "%d:%02d".format(n / 100, n % 100)
    }
}

private val RpeValues = listOf("6", "6.5", "7", "7.5", "8", "8.5", "9", "9.5", "10")

/**
 * Custom numeric keypad bottom sheet (SPEC S7, F4.2): big keys, ± increment, "same as previous",
 * inline plate calculator, RPE quick row. Every change is reported through [onChange] so the caller
 * persists it immediately (debounced).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeypadSheet(
    request: KeypadRequest,
    onChange: (String) -> Unit,
    onDone: () -> Unit,
    onNext: () -> Unit = onDone,
    plates: (Double?) -> String? = { null },
    /** Swipe-away / back. Defaults to [onDone] (the live logger persists as you type). */
    onDismiss: () -> Unit = onDone,
    doneLabel: String = "Done",
    /** Extra controls under the title (e.g. the weigh-in unit toggle). */
    header: @Composable () -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var text by remember(request) { mutableStateOf(request.initial) }
    var fresh by remember(request) { mutableStateOf(true) }
    fun update(t: String) {
        text = t
        fresh = false
        onChange(t)
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(request.title, style = MaterialTheme.typography.titleMedium)
            header()
            val shown = if (request.mode.isTime) KeypadLogic.durationLabel(text) else text.ifEmpty { "–" }
            FitText(
                "$shown ${request.unitLabel}".trim(),
                style = BigNumberStyle,
                color = if (fresh) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
            if (request.showPlates) {
                plates(text.toDoubleOrNull())?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center
                    )
                }
            }
            if (request.mode == KeypadMode.RPE) {
                RpeGrid(onPick = {
                    update(it)
                    onDone()
                })
            } else {
                DigitPad(request, text, onText = ::update, fresh = fresh)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                if (request.sameAsPrevious != null) {
                    OutlinedButton(onClick = {
                        update(request.sameAsPrevious)
                    }, modifier = Modifier.weight(1f).height(56.dp), contentPadding = TightPadding) {
                        FitText("Same as previous")
                    }
                }
                FilledTonalButton(
                    onClick = if (request.hasNext) onNext else onDone,
                    modifier = Modifier.weight(1f).height(56.dp),
                    contentPadding = TightPadding
                ) {
                    FitText(if (request.hasNext) "Next" else doneLabel, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun RpeGrid(onPick: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RpeValues.chunked(5).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { v -> KeyButton(v, onClick = { onPick(v) }) }
                if (row.size < 5) KeyButton("Clear", onClick = { onPick("") })
            }
        }
    }
}

@Composable
private fun DigitPad(request: KeypadRequest, text: String, fresh: Boolean, onText: (String) -> Unit) {
    val inc = request.increment
    val incLabel = if (request.mode.isTime) "${inc.toInt()}s" else Units.formatNumber(inc)
    val rows = listOf(listOf('1', '2', '3'), listOf('4', '5', '6'), listOf('7', '8', '9'))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEachIndexed { i, keys ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                keys.forEach { k -> KeyButton(k.toString(), onClick = { onText(KeypadLogic.type(text, k, request.mode, fresh)) }) }
                when (i) {
                    0 -> KeyButton("+$incLabel", tonal = true, onClick = { onText(KeypadLogic.step(text, request.mode, inc)) })
                    1 -> KeyButton("−$incLabel", tonal = true, onClick = { onText(KeypadLogic.step(text, request.mode, -inc)) })
                    else -> KeyButton("Clear", tonal = true, onClick = { onText("") })
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            KeyButton(if (request.mode.decimal) "." else "", enabled = request.mode.decimal, onClick = {
                onText(KeypadLogic.type(text, '.', request.mode, fresh))
            })
            KeyButton("0", onClick = { onText(KeypadLogic.type(text, '0', request.mode, fresh)) })
            KeyButton("⌫", icon = true, onClick = { onText(KeypadLogic.backspace(text)) })
            KeyButton("", enabled = false, onClick = {})
        }
    }
}

/** Keys are narrow: the buttons' usual side padding would leave too little room for "Clear" with a large font. */
private val TightPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)

@Composable
private fun RowScope.KeyButton(label: String, onClick: () -> Unit, tonal: Boolean = false, enabled: Boolean = true, icon: Boolean = false) {
    val mod = Modifier.weight(1f).height(64.dp)
    if (!enabled && label.isEmpty()) {
        TextButton(onClick = {}, enabled = false, modifier = mod) {}
        return
    }
    if (tonal) {
        FilledTonalButton(onClick = onClick, enabled = enabled, modifier = mod, contentPadding = TightPadding) {
            FitText(label, style = MaterialTheme.typography.titleMedium)
        }
    } else {
        OutlinedButton(onClick = onClick, enabled = enabled, modifier = mod, contentPadding = TightPadding) {
            if (icon) {
                Icon(Icons.AutoMirrored.Filled.Backspace, contentDescription = "Backspace")
            } else {
                FitText(label, style = MaterialTheme.typography.titleLarge, modifier = Modifier.align(Alignment.CenterVertically))
            }
        }
    }
}

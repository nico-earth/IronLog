package app.ironlog.ui.food

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.ironlog.di.AppScope
import app.ironlog.domain.calc.AmountText
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.model.EnergyUnit
import app.ironlog.ui.components.ConfirmDialog
import app.ironlog.ui.theme.NumberStyle
import app.ironlog.ui.workout.Snack
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** Snackbars of the food screens: the picker logs and closes, its "Undo" then shows on the diary. */
@Singleton
class FoodMessages @Inject constructor(@AppScope private val scope: CoroutineScope) {
    private val channel = Channel<Snack>(Channel.BUFFERED)
    val flow: Flow<Snack> = channel.receiveAsFlow()

    /** Food id of a recipe just created, for the picker it was opened from. */
    val savedRecipe = MutableStateFlow<Long?>(null)

    /** [onAction] runs in the app's scope: the screen that offered the Undo may be gone by then. */
    fun show(message: String, action: String? = null, onAction: (suspend () -> Unit)? = null) {
        channel.trySend(Snack(message, action, onAction = onAction?.let { undo -> { scope.launch { undo() } } }))
    }

    /** The screen showing [s] closed right away: the next one shows it. */
    fun again(s: Snack) {
        channel.trySend(s)
    }
}

/** Longer than a page transition, shorter than reading a message. */
private const val SEEN_MS = 2_500L

@Composable
fun FoodSnacks(messages: FoodMessages, host: SnackbarHostState) {
    LaunchedEffect(messages) {
        val screen = currentCoroutineContext().job
        // Latest: a new message replaces the old one, so "Undo" always belongs to what was just done.
        messages.flow.collectLatest { s ->
            val duration = if (s.action == null) SnackbarDuration.Short else SnackbarDuration.Long
            val since = SystemClock.elapsedRealtime()
            try {
                if (host.showSnackbar(s.message, s.action, duration = duration) == SnackbarResult.ActionPerformed) s.onAction?.invoke()
            } catch (e: CancellationException) {
                if (!screen.isActive && SystemClock.elapsedRealtime() - since < SEEN_MS) messages.again(s)
                throw e
            }
        }
    }
}

/** Back for an editor: asks first when something would be lost. */
@Composable
fun guardedBack(dirty: Boolean, onBack: () -> Unit): () -> Unit {
    var asking by remember { mutableStateOf(false) }
    BackHandler(dirty) { asking = true }
    if (asking) {
        ConfirmDialog("Leave without saving?", "Your changes will be lost.", "Leave", onBack, { asking = false })
    }
    return { if (dirty) asking = true else onBack() }
}

/** Food texts. */
object FoodFmt {
    fun grouped(v: Int): String = String.format(Locale.getDefault(), "%,d", v)

    fun energy(kcal: Double, unit: EnergyUnit): String = "${grouped(FoodUnits.energy(kcal, unit))} ${unit.label}"

    fun short(n: Nutrients, unit: EnergyUnit): String = "${energy(n.kcal, unit)} · ${n.proteinG.roundToInt()} g P"

    fun macros(n: Nutrients): String = "P ${n.proteinG.roundToInt()} g · C ${n.carbsG.roundToInt()} g · F ${n.fatG.roundToInt()} g"

    /** "1,840 / 2,750 kcal". */
    fun ofTarget(kcal: Double, target: Double?, unit: EnergyUnit): String =
        if (target == null) energy(kcal, unit) else "${grouped(FoodUnits.energy(kcal, unit))} / ${energy(target, unit)}"

    fun extras(n: Nutrients): String = listOfNotNull(
        n.fibreG?.let { "Fibre ${FoodUnits.number(it)} g" },
        n.sugarG?.let { "Sugar ${FoodUnits.number(it)} g" },
        n.satFatG?.let { "Sat. fat ${FoodUnits.number(it)} g" },
        n.saltG?.let { "Salt ${FoodUnits.number(it)} g" },
    ).joinToString(" · ")

    fun day(d: LocalDate, today: LocalDate): String = when (d) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        today.plusDays(1) -> "Tomorrow"
        else -> d.format(DateTimeFormatter.ofPattern(if (d.year == today.year) "EEE, MMM d" else "EEE, MMM d, yyyy"))
    }

    /** "yesterday" / "Tue" for the copy button. */
    fun copyFrom(d: LocalDate, viewed: LocalDate, today: LocalDate): String = when {
        d == today -> "Copy today"
        d == today.minusDays(1) -> "Copy yesterday"
        d.isAfter(viewed.minusDays(7)) -> "Copy from ${d.format(DateTimeFormatter.ofPattern("EEE"))}"
        else -> "Copy from ${d.format(DateTimeFormatter.ofPattern("MMM d"))}"
    }
}

/** Fraction keys (N4.1); thirds stay exact. */
private val Fractions = listOf("¼" to 0.25, "⅓" to 1.0 / 3, "½" to 0.5, "⅔" to 2.0 / 3, "¾" to 0.75)

/** Number pad without the system keyboard. With [onFraction] it gets a row of ¼ ⅓ ½ ⅔ ¾. */
@Composable
fun NumPad(
    onDigit: (Char) -> Unit,
    onBackspace: () -> Unit,
    modifier: Modifier = Modifier,
    decimal: Boolean = true,
    onFraction: ((Double) -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (onFraction != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Fractions.forEach { (label, v) -> Key(label, tonal = true) { onFraction(v) } }
            }
        }
        listOf("123", "456", "789").forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { row.forEach { c -> Key("$c") { onDigit(c) } } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Key(".", enabled = decimal) { onDigit('.') }
            Key("0") { onDigit('0') }
            Key("⌫") { onBackspace() }
        }
    }
}

@Composable
private fun RowScope.Key(label: String, tonal: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val mod = Modifier.weight(1f).height(if (tonal) 48.dp else 54.dp)
    if (tonal) {
        FilledTonalButton(onClick, mod, enabled, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            Text(label, style = MaterialTheme.typography.titleLarge)
        }
    } else {
        OutlinedButton(onClick, mod, enabled) {
            if (label == "⌫") {
                Icon(Icons.AutoMirrored.Filled.Backspace, contentDescription = "Backspace")
            } else {
                Text(label, style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

/** Which number field of a form the docked pad edits. */
class PadState<K : Any> {
    var active by mutableStateOf<K?>(null)
        private set
    var fresh by mutableStateOf(true)

    fun open(key: K) {
        active = key
        fresh = true
    }

    fun close() {
        active = null
    }
}

@Composable
fun <K : Any> rememberPad(): PadState<K> = remember { PadState() }

private const val PAD_OPENS_MS = 100L

/** A number in a form. Tapping it opens the docked pad instead of the system keyboard. */
@Composable
fun <K : Any> NumberField(
    label: String,
    key: K,
    value: String,
    pad: PadState<K>,
    modifier: Modifier = Modifier,
    unit: String = "",
    missing: Boolean = false,
) {
    val focus = LocalFocusManager.current
    val active = pad.active == key
    val colors = MaterialTheme.colorScheme
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(active) {
        if (active) {
            delay(PAD_OPENS_MS) // the pad shrinks the page first
            view.bringIntoView()
        }
    }
    Surface(
        color = if (active) colors.surfaceContainerHighest else colors.surfaceContainer,
        shape = RoundedCornerShape(8.dp),
        border = when {
            active -> BorderStroke(2.dp, colors.primary)
            missing -> BorderStroke(2.dp, colors.error)
            else -> null
        },
        modifier = modifier.heightIn(min = 60.dp).bringIntoViewRequester(view).clickable {
            focus.clearFocus()
            pad.open(key)
        },
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = if (missing) colors.error else colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                value.ifEmpty { "–" } + if (unit.isEmpty() || value.isEmpty()) "" else " $unit",
                style = NumberStyle,
                color = if (active && pad.fresh) colors.onSurfaceVariant else colors.onSurface,
                maxLines = 1,
            )
        }
    }
}

/** Bottom bar of a form with [NumberField]s: pad + Next / Done. Shows nothing while no field is active. */
@Composable
fun <K : Any> DockedPad(
    pad: PadState<K>,
    order: List<K>,
    value: (K) -> String,
    onValue: (K, String) -> Unit,
    decimal: (K) -> Boolean = { true }
) {
    val key = pad.active ?: return
    BackHandler { pad.close() }
    val next = order.getOrNull(order.indexOf(key) + 1)
    Surface(tonalElevation = 3.dp) {
        Column(
            Modifier.fillMaxWidth().padding(12.dp, 8.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            NumPad(
                onDigit = { c ->
                    onValue(key, AmountText.type(value(key), c, pad.fresh))
                    pad.fresh = false
                },
                onBackspace = {
                    onValue(key, if (pad.fresh) "" else value(key).dropLast(1))
                    pad.fresh = false
                },
                decimal = decimal(key),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = pad::close, modifier = Modifier.weight(1f).height(52.dp)) { Text("Done") }
                if (next != null) {
                    FilledTonalButton(onClick = { pad.open(next) }, modifier = Modifier.weight(1f).height(52.dp)) { Text("Next") }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DayPickerDialog(date: LocalDate, confirm: String, onPick: (LocalDate) -> Unit, onDismiss: () -> Unit) {
    val picker = rememberDatePickerState(initialSelectedDateMillis = date.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                picker.selectedDateMillis?.let { ms -> onPick(Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()) }
                onDismiss()
            }) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    ) { DatePicker(picker) }
}

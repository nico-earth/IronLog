package app.ironlog.ui.food

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.ironlog.data.db.NutritionTargetEntity
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.calc.MacroSplit
import app.ironlog.domain.calc.NutrientStats
import app.ironlog.domain.calc.NutrientTotal
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.model.EnergyUnit
import app.ironlog.domain.model.Nutrient
import app.ironlog.domain.model.NutrientGroup
import app.ironlog.ui.components.SectionHeader
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Protein, carbs, fat: always in this order and these colours. Checked for colour-blind separation on both themes'
 * cards; the legend beside every pie names them anyway.
 */
@Composable
private fun macroColors(): List<Color> = if (MaterialTheme.colorScheme.surface.luminance() < HALF) {
    listOf(Color(0xFF338CED), Color(0xFFE76624), Color(0xFF00A888))
} else {
    listOf(Color(0xFF257DE0), Color(0xFFF47230), Color(0xFF00B894))
}

private const val HALF = 0.5f
private const val TURN = 360f
private const val TOP = -90f
private const val HALF_TURN = 180f
private const val PERCENT = 100

/** What [n] is measured against: the user's own target where there is one, else the US Daily Value. */
data class NutrientReference(val value: Double, val isTarget: Boolean) {
    companion object {
        fun of(n: Nutrient, t: NutritionTargetEntity?): NutrientReference? {
            val own = when (n) {
                Nutrient.KCAL -> t?.kcal
                Nutrient.PROTEIN -> t?.proteinG
                Nutrient.CARBS -> t?.carbsG
                Nutrient.FAT -> t?.fatG
                Nutrient.FIBRE -> t?.fibreG
                else -> null
            }?.takeIf { it > 0 }
            // Without a target, 50 g of protein "daily value" would be a misleading goal for someone who lifts.
            val general = if (n.group == NutrientGroup.MAIN) null else n.dailyValue
            return own?.let { NutrientReference(it, true) } ?: general?.let { NutrientReference(it, false) }
        }
    }
}

/** "1,240 mg", "0.85 mg", "2,310 kcal". */
internal fun nutrientText(n: Nutrient, v: Double, energy: EnergyUnit): String =
    if (n == Nutrient.KCAL) FoodFmt.energy(v, energy) else "${nutrientNumber(v)} ${n.unit}"

private const val BIG = 100
private const val DIGITS = 3

/** Three significant digits, so 0.037 mg of copper doesn't read as 0.04 or 0. */
internal fun nutrientNumber(v: Double): String = when {
    v >= BIG -> FoodFmt.grouped(v.roundToInt())
    v == 0.0 -> "0"
    else -> BigDecimal(v).round(MathContext(DIGITS, RoundingMode.HALF_UP)).setScale(DIGITS, RoundingMode.HALF_UP)
        .stripTrailingZeros().toPlainString()
}

@Composable
fun MacroPie(split: MacroSplit, size: Dp, modifier: Modifier = Modifier, surface: Color = MaterialTheme.colorScheme.surfaceContainer) {
    val colors = macroColors()
    Canvas(modifier.size(size)) {
        var start = TOP
        val edges = mutableListOf<Float>()
        split.parts.forEachIndexed { i, pct ->
            if (pct == 0) return@forEachIndexed
            val sweep = pct * TURN / PERCENT
            drawArc(colors[i], start, sweep, useCenter = true)
            edges += start
            start += sweep
        }
        // A sliver of the card's own colour between slices.
        if (edges.size > 1) {
            val r = this.size.minDimension / 2
            edges.forEach { a ->
                val rad = a * PI.toFloat() / HALF_TURN
                drawLine(surface, center, Offset(center.x + r * cos(rad), center.y + r * sin(rad)), strokeWidth = 2.dp.toPx())
            }
        }
    }
}

/** Pie with its legend: share of calories and grams. */
@Composable
fun MacroPieRow(n: Nutrients, size: Dp, modifier: Modifier = Modifier, surface: Color = MaterialTheme.colorScheme.surfaceContainer) {
    val split = MacroSplit.of(n) ?: return
    val colors = macroColors()
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        MacroPie(split, size, surface = surface)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val grams = listOf(n.proteinG, n.carbsG, n.fatG)
            listOf("Protein", "Carbs", "Fat").forEachIndexed { i, label ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).background(colors[i], CircleShape))
                    Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp).weight(1f))
                    Text("${split.parts[i]}%", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "${grams[i].roundToInt()} g",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.End,
                        modifier = Modifier.widthIn(min = 64.dp),
                    )
                }
            }
        }
    }
}

/** One nutrient: amount, share of the target or daily value, and a meter. */
@Composable
fun NutrientRow(
    n: Nutrient,
    total: NutrientTotal,
    ref: NutrientReference?,
    energy: EnergyUnit,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier.fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick).heightIn(min = 56.dp) else Modifier)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row {
            Text(n.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text((if (total.isPartial) "≥ " else "") + nutrientText(n, total.value, energy), style = MaterialTheme.typography.bodyLarge)
        }
        if (ref != null) {
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { (total.value / ref.value).toFloat().coerceIn(0f, 1f) },
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                drawStopIndicator = {},
                modifier = Modifier.fillMaxWidth(),
            )
            val of = nutrientText(n, ref.value, energy)
            val what = if (ref.isTarget) {
                "your target, $of"
            } else if (n.isLimit) {
                "the daily limit, $of"
            } else {
                "the daily value, $of"
            }
            Text(
                "${(total.value * PERCENT / ref.value).roundToInt()}% of $what",
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
        }
    }
}

/** Every known nutrient of these foods, grouped. [entries] of one food = that food's own values. */
@Composable
fun NutrientList(entries: List<Nutrients>, target: NutritionTargetEntity?, energy: EnergyUnit, skipMain: Boolean = false) {
    val totals = Nutrient.entries.associateWith { NutrientStats.total(entries, it) }
    for (g in NutrientGroup.entries) {
        if (skipMain && g == NutrientGroup.MAIN) continue
        val rows = totals.entries.filter { it.key.group == g && it.value != null }
        if (rows.isEmpty()) continue
        SectionHeader(g.label)
        rows.forEach { (n, t) -> if (t != null) NutrientRow(n, t, NutrientReference.of(n, target), energy) }
    }
    val unknown = totals.filter { it.value == null }.keys
    val notes = listOfNotNull(
        "≥ means at least: some of these foods don't state it.".takeIf { totals.values.any { it?.isPartial == true } },
        "Daily values are the ones behind the % on US labels, for an average adult.",
        unknown.takeIf { it.isNotEmpty() }?.joinToString(", ", "Not stated: ", ".") { it.label },
    )
    Text(
        notes.joinToString("\n\n"),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(16.dp),
    )
}

/** Pie and all nutrients of a meal or a day. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NutritionSheet(
    title: String,
    entries: List<Nutrients>,
    target: NutritionTargetEntity?,
    energy: EnergyUnit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            val total = entries.fold(Nutrients()) { acc, n -> acc + n }
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 16.dp))
            Text(
                "${FoodUnits.energy(total.kcal, energy).let(FoodFmt::grouped)} ${energy.label}. The pie shows where they come from.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            MacroPieRow(total, 120.dp, Modifier.padding(16.dp), surface = MaterialTheme.colorScheme.surfaceContainerLow)
            NutrientList(entries, target, energy)
        }
    }
}

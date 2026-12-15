package app.ironlog.ui.workout

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ironlog.data.db.SetLogEntity
import app.ironlog.domain.calc.BodySide
import app.ironlog.domain.calc.SideTimes
import app.ironlog.domain.calc.Sides
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.DistanceUnit
import app.ironlog.domain.model.PastSet
import app.ironlog.domain.model.SetType
import app.ironlog.domain.model.TrackingType
import app.ironlog.domain.model.WeightUnit
import app.ironlog.ui.components.KeypadMode
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.theme.NumberStyle
import kotlinx.coroutines.launch

/** Which value columns a set row shows, from the exercise's tracking type and the RPE setting (F4.1, 10c). */
data class SetColumns(
    val weight: Boolean,
    val reps: Boolean,
    val distance: Boolean,
    val duration: Boolean,
    val rpe: Boolean,
    /** Read-only pace/speed for distance + time cardio (F6.2). */
    val pace: Boolean = false,
    /** Reps logged left and right (unilateral exercises, M5): two cells instead of one. */
    val perSide: Boolean = false,
    /** Weight and reps per side (Dec 2026): each set on two lines, L and R. */
    val sideWeights: Boolean = false,
    /** Time per side (side plank): each set on two lines, L and R. */
    val sideTimes: Boolean = false,
) {
    /** One line per side, one ✓ for both. */
    val twoLines: Boolean get() = sideWeights || sideTimes

    companion object {
        fun of(t: TrackingType, showRpe: Boolean, unilateral: Boolean = false) = SetColumns(
            t.usesWeight,
            t.usesReps,
            t.usesDistance,
            t.usesDuration,
            showRpe && !t.usesDuration,
            pace = t.usesDistance && t.usesDuration,
            perSide = unilateral && t.usesReps,
            sideWeights = unilateral && t.usesReps && t.usesWeight,
            sideTimes = unilateral && t == TrackingType.DURATION,
        )
    }
}

@Composable
fun SetHeader(cols: SetColumns, unit: WeightUnit, distance: DistanceUnit, showCheck: Boolean = true, paceLabel: String = "Pace") {
    if (cols.twoLines) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            HeaderCell("Set", Modifier.width(44.dp))
            HeaderCell("", Modifier.width(SIDE_LABEL_DP.dp))
            HeaderCell("Previous", Modifier.weight(1.2f))
            if (cols.sideTimes) {
                HeaderCell("Time", Modifier.weight(2f))
            } else {
                HeaderCell(unit.label, Modifier.weight(1f))
                HeaderCell("Reps", Modifier.weight(1f))
            }
            if (showCheck) HeaderCell("✓", Modifier.width(56.dp))
        }
        return
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        HeaderCell("Set", Modifier.width(44.dp))
        HeaderCell("Previous", Modifier.weight(1.2f))
        if (cols.weight) HeaderCell(unit.label, Modifier.weight(1f))
        if (cols.distance) HeaderCell(distance.label, Modifier.weight(1f))
        if (cols.duration) HeaderCell("Time", Modifier.weight(1f))
        if (cols.reps && cols.perSide) {
            HeaderCell("L", Modifier.weight(0.75f))
            HeaderCell("R", Modifier.weight(0.75f))
        } else if (cols.reps) {
            HeaderCell("Reps", Modifier.weight(1f))
        }
        if (cols.rpe) HeaderCell("RPE", Modifier.weight(0.7f))
        if (cols.pace) HeaderCell(paceLabel, Modifier.weight(1.2f))
        if (showCheck) HeaderCell("✓", Modifier.width(56.dp))
    }
}

@Composable
private fun HeaderCell(text: String, modifier: Modifier) {
    Text(
        text,
        modifier,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )
}

/**
 * One set row `[type] [previous] [weight] [reps] [RPE] [✓]`. Value cells open the keypad; swipe left
 * deletes (with Undo upstream); long-press opens set notes; tapping the badge changes the set type.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SetRow(
    set: SetLogEntity,
    badge: String,
    previous: String,
    cols: SetColumns,
    unit: WeightUnit,
    distance: DistanceUnit,
    focused: Boolean,
    onValue: (KeypadMode) -> Unit,
    onToggle: (() -> Unit)?,
    onType: (SetType) -> Unit,
    onDelete: () -> Unit,
    onLongPress: () -> Unit,
    pace: String = "",
    /** > 0: an open ✓ must be held this long to log the set (live workout); a plain tap calls [onHoldHint]. */
    holdToLogMs: Int = 0,
    onHoldHint: () -> Unit = {},
    /** Timed sets in a live workout: ⏱ next to the time opens the countdown / stopwatch. */
    onTimer: (() -> Unit)? = null,
    /** "Previous" per side for sets on two lines (left, right). */
    previousSides: Pair<String, String>? = null,
    /** ⏱ of one side, for sets timed left and right. */
    onSideTimer: ((BodySide) -> Unit)? = null,
) {
    val swipe = rememberSwipeToDismissBoxState()
    LaunchedEffect(swipe.currentValue) {
        if (swipe.currentValue == SwipeToDismissBoxValue.EndToStart) onDelete()
    }
    SwipeToDismissBox(
        state = swipe,
        enableDismissFromStartToEnd = false,
        backgroundContent = {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer).padding(end = 24.dp),
                contentAlignment = Alignment.CenterEnd
            ) {
                Icon(Icons.Default.Delete, contentDescription = "Delete set", tint = MaterialTheme.colorScheme.onErrorContainer)
            }
        },
    ) {
        val bg = when {
            set.isCompleted -> MaterialTheme.colorScheme.tertiaryContainer
            focused -> MaterialTheme.colorScheme.surfaceContainerHighest
            else -> MaterialTheme.colorScheme.surfaceContainer
        }
        if (cols.twoLines) {
            // Two lines per set, L over R, one ✓ for both. Sets alternate shades so where one ends is obvious.
            val shade = when {
                set.isCompleted || focused -> bg
                set.setIndex % 2 == 1 -> MaterialTheme.colorScheme.surfaceContainerHigh
                else -> bg
            }
            Row(
                Modifier.fillMaxWidth().height(SIDE_ROW_DP.dp * 2).background(shade)
                    .combinedClickable(onClick = {}, onLongClick = onLongPress).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TypeBadge(badge, set.setType, set.isPr, onType)
                Column(Modifier.weight(1f)) {
                    BodySide.entries.forEach { side ->
                        val left = side == BodySide.LEFT
                        if (!left) {
                            HorizontalDivider(Modifier.padding(start = SIDE_LABEL_DP.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        SideLine(if (left) "L" else "R", previousSides?.let { if (left) it.first else it.second }.orEmpty()) {
                            if (cols.sideTimes) TimeCells(set, side, onValue, onSideTimer) else LoadCells(set, side, unit, onValue)
                        }
                    }
                }
                CheckCell(set, onToggle, holdToLogMs, onHoldHint)
            }
        } else {
            Row(
                Modifier.fillMaxWidth().height(56.dp).background(bg).combinedClickable(onClick = {
                }, onLongClick = onLongPress).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TypeBadge(badge, set.setType, set.isPr, onType)
                Column(Modifier.weight(1.2f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        previous,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // Why the prefill changed (progression rule, SPEC F12.4); gone once the set is done or edited.
                    val hint = set.hint
                    if (hint != null && !set.isCompleted) {
                        Text(
                            hint,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (cols.weight) ValueCell(Units.formatWeight(set.weightKg, unit), "–") { onValue(KeypadMode.WEIGHT) }
                if (cols.distance) {
                    ValueCell(
                        Units.formatDistance(set.distanceM, distance),
                        "–"
                    ) { onValue(KeypadMode.DISTANCE) }
                }
                if (cols.duration) {
                    ValueCell(
                        set.durationSec?.let {
                            Fmt.duration(it.toLong())
                        }.orEmpty(),
                        "0:00"
                    ) { onValue(KeypadMode.DURATION) }
                    if (onTimer != null && !set.isCompleted) {
                        IconButton(onClick = onTimer, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Default.Timer, contentDescription = "Timer", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                if (cols.reps && cols.perSide) {
                    val placeholder = Fmt.repsRange(set.targetRepsMin, set.targetRepsMax).ifEmpty { "–" }
                    ValueCell(set.repsLeft?.toString().orEmpty(), placeholder, weight = 0.75f) { onValue(KeypadMode.REPS_LEFT) }
                    ValueCell(set.repsRight?.toString().orEmpty(), placeholder, weight = 0.75f) { onValue(KeypadMode.REPS_RIGHT) }
                } else if (cols.reps) {
                    ValueCell(
                        set.reps?.toString().orEmpty(),
                        Fmt.repsRange(set.targetRepsMin, set.targetRepsMax).ifEmpty {
                            "–"
                        }
                    ) { onValue(KeypadMode.REPS) }
                }
                if (cols.rpe) ValueCell(Fmt.rpe(set.rpe), "", weight = 0.7f) { onValue(KeypadMode.RPE) }
                if (cols.pace) {
                    Text(
                        pace.substringBefore(" /").ifEmpty { "–" },
                        Modifier.weight(1.2f),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                }
                CheckCell(set, onToggle, holdToLogMs, onHoldHint)
            }
        }
    }
}

@Composable
private fun SideLine(side: String, previous: String, cells: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().height(SIDE_ROW_DP.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            side,
            Modifier.width(SIDE_LABEL_DP.dp),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
        )
        Text(
            previous,
            Modifier.weight(1.2f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        cells()
    }
}

/** Weight and reps of one side. */
@Composable
private fun RowScope.LoadCells(set: SetLogEntity, side: BodySide, unit: WeightUnit, onValue: (KeypadMode) -> Unit) {
    val left = side == BodySide.LEFT
    val s = if (left) {
        Sides.left(set.weightKg, set.reps, set.weightLeftKg, set.repsLeft)
    } else {
        Sides.right(set.weightKg, set.reps, set.weightRightKg, set.repsRight)
    }
    ValueCell(Units.formatWeight(s.weightKg, unit), "–") { onValue(if (left) KeypadMode.WEIGHT_LEFT else KeypadMode.WEIGHT_RIGHT) }
    ValueCell(s.reps?.toString().orEmpty(), Fmt.repsRange(set.targetRepsMin, set.targetRepsMax).ifEmpty { "–" }) {
        onValue(if (left) KeypadMode.REPS_LEFT else KeypadMode.REPS_RIGHT)
    }
}

/** Time of one side, with its own ⏱ while the set is open. */
@Composable
private fun RowScope.TimeCells(set: SetLogEntity, side: BodySide, onValue: (KeypadMode) -> Unit, onTimer: ((BodySide) -> Unit)?) {
    val sec = SideTimes.shown(set.durationLeftSec, set.durationRightSec, set.durationSec).of(side)
    ValueCell(sec?.let { Fmt.duration(it.toLong()) }.orEmpty(), "0:00", weight = 2f) {
        onValue(if (side == BodySide.LEFT) KeypadMode.DURATION_LEFT else KeypadMode.DURATION_RIGHT)
    }
    if (onTimer != null && !set.isCompleted) {
        IconButton(onClick = { onTimer(side) }, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Default.Timer, contentDescription = "Timer ${side.label}", tint = MaterialTheme.colorScheme.primary)
        }
    }
}

/** "Previous" for each side of a set logged per side: "25 × 10", "15 × 10"; for timed sets "0:45", "1:00". */
fun sidePrevious(p: PastSet?, unit: WeightUnit): Pair<String, String>? {
    if (p == null) return null
    if (p.reps == null && p.durationSec != null) {
        val t = SideTimes.shown(p.durationLeftSec, p.durationRightSec, p.durationSec)
        fun time(sec: Int?) = sec?.let { Fmt.duration(it.toLong()) }.orEmpty()
        return time(t.left) to time(t.right)
    }
    val l = Sides.left(p.weightKg, p.reps, p.weightLeftKg, p.repsLeft)
    val r = Sides.right(p.weightKg, p.reps, p.weightRightKg, p.repsRight)
    fun text(s: app.ironlog.domain.calc.Side) = if (s.reps == null) "" else "${Units.formatWeight(s.weightKg, unit)} × ${s.reps}"
    return text(l) to text(r)
}

private const val SIDE_ROW_DP = 52
private const val SIDE_LABEL_DP = 24

@Composable
private fun CheckCell(set: SetLogEntity, onToggle: (() -> Unit)?, holdToLogMs: Int, onHoldHint: () -> Unit) {
    if (onToggle != null && holdToLogMs > 0 && !set.isCompleted) {
        HoldToLogButton(holdToLogMs, onLogged = onToggle, onShortTap = onHoldHint)
    } else if (onToggle != null) {
        IconButton(
            onClick = onToggle,
            modifier = Modifier.size(56.dp),
            colors = if (set.isCompleted) {
                IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.tertiary)
            } else {
                IconButtonDefaults.outlinedIconButtonColors()
            },
        ) {
            Icon(
                Icons.Default.Check,
                contentDescription = if (set.isCompleted) "Mark not done" else "Mark done",
                tint = if (set.isCompleted) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * ✓ that only logs after being held for [holdMs]: a ring fills while the finger stays down, a haptic tick
 * confirms. Lifting early (or scrolling) cancels. TalkBack users get a normal click action.
 */
@Composable
private fun HoldToLogButton(holdMs: Int, onLogged: () -> Unit, onShortTap: () -> Unit) {
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val logged by rememberUpdatedState(onLogged)
    val shortTap by rememberUpdatedState(onShortTap)
    Box(
        Modifier.size(56.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = "Mark done (hold)"
                onClick(label = "Mark done") {
                    logged()
                    true
                }
            }
            .pointerInput(holdMs) {
                awaitEachGesture {
                    // Claim the press so the row's own long-press (set notes) doesn't fire too. Moves are
                    // left alone: a drag still scrolls the list and cancels the hold.
                    awaitFirstDown().consume()
                    val fill = scope.launch {
                        progress.animateTo(1f, tween(holdMs, easing = LinearEasing))
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        logged()
                    }
                    val up = waitForUpOrCancellation()
                    if (progress.value < 1f) {
                        fill.cancel()
                        // A quick tap explains the hold; a long-but-too-short press just resets.
                        if (up != null && progress.value < SHORT_TAP_FRACTION) shortTap()
                        scope.launch { progress.animateTo(0f, tween(RESET_MS)) }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(
            progress = { progress.value },
            modifier = Modifier.size(44.dp),
            strokeWidth = 4.dp,
            trackColor = MaterialTheme.colorScheme.outlineVariant,
        )
        Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private const val SHORT_TAP_FRACTION = 0.1f
private const val RESET_MS = 150

@Composable
private fun TypeBadge(badge: String, type: SetType, isPr: Boolean, onType: (SetType) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.width(44.dp)) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(8.dp))
                .background(
                    if (type ==
                        SetType.WORKING
                    ) {
                        MaterialTheme.colorScheme.surfaceVariant
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    }
                )
                .clickable { open = true },
            contentAlignment = Alignment.Center,
        ) {
            Text(if (isPr) "$badge🏆" else badge, style = MaterialTheme.typography.titleSmall, maxLines = 1)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SetType.entries.forEach { t ->
                DropdownMenuItem(text = { Text(t.label) }, onClick = {
                    open = false
                    onType(t)
                })
            }
        }
    }
}

@Composable
private fun RowScope.ValueCell(value: String, placeholder: String, weight: Float = 1f, onClick: () -> Unit) {
    Box(
        Modifier.weight(weight).height(48.dp).padding(horizontal = 2.dp).clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.5f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (value.isNotEmpty()) {
            // Long values (e.g. 102.06 kg) shrink to fit instead of being clipped.
            BasicText(
                value,
                style = NumberStyle.copy(color = MaterialTheme.colorScheme.onSurface),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 16.sp, maxFontSize = NumberStyle.fontSize),
            )
        } else {
            Text(placeholder, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

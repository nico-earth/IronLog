package app.ironlog.ui.workout

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ironlog.domain.calc.ClockMode
import app.ironlog.domain.calc.ClockPhase
import app.ironlog.ui.format.Fmt
import kotlinx.coroutines.delay

/**
 * Countdown / stopwatch for timed exercises (Dec 2026). The countdown starts with a 3-s get-ready and beeps the last
 * three seconds of each; at 0 it vibrates and beeps (following the rest timer's sound and vibration settings).
 * It can't be swiped away while running, so a plank isn't lost to a stray swipe.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExerciseTimerSheet(
    t: TimerUi,
    sound: Boolean,
    vibrate: Boolean,
    onMode: (ClockMode) -> Unit,
    onTarget: (Int) -> Unit,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onReset: () -> Unit,
    onSave: (log: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val clock = t.clock
    val running by rememberUpdatedState(clock.runningSince != null)
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || !running })
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(clock) {
        now = System.currentTimeMillis()
        while (clock.runningSince != null) {
            delay(TICK_MS)
            now = System.currentTimeMillis()
        }
    }
    val phase = clock.phase(now)
    val shown = clock.displaySec(now)
    Alerts(phase, shown, clock.mode, sound, vibrate)
    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheet) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(t.title, style = MaterialTheme.typography.titleMedium)
            if (t.setId != null) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ClockMode.entries.forEachIndexed { i, m ->
                        SegmentedButton(
                            selected = clock.mode == m,
                            onClick = { onMode(m) },
                            enabled = phase == ClockPhase.IDLE,
                            shape = SegmentedButtonDefaults.itemShape(i, ClockMode.entries.size),
                        ) { Text(if (m == ClockMode.COUNTDOWN) "Countdown" else "Stopwatch") }
                    }
                }
            }
            Text(
                when (phase) {
                    ClockPhase.GET_READY -> "Get ready"
                    ClockPhase.DONE -> "Done!"
                    ClockPhase.PAUSED -> "Paused"
                    else -> ""
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                if (phase == ClockPhase.GET_READY) "$shown" else Fmt.duration(shown.toLong()),
                fontSize = 72.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.displayLarge,
            )
            if (clock.mode == ClockMode.COUNTDOWN && phase == ClockPhase.IDLE) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(onClick = { onTarget(-STEP_SEC) }, Modifier.heightIn(min = 48.dp)) { Text("−15 s") }
                    FilledTonalButton(onClick = { onTarget(STEP_SEC) }, Modifier.heightIn(min = 48.dp)) { Text("+15 s") }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val canStart = phase == ClockPhase.IDLE || phase == ClockPhase.PAUSED
                if (canStart) {
                    Button(
                        onClick = onStart,
                        enabled = clock.mode == ClockMode.STOPWATCH || clock.targetSec > 0,
                        modifier = Modifier.weight(1f).heightIn(min = 64.dp),
                    ) { Text(if (phase == ClockPhase.PAUSED) "Resume" else "Start") }
                } else if (phase != ClockPhase.DONE) {
                    Button(onClick = onPause, modifier = Modifier.weight(1f).heightIn(min = 64.dp)) { Text("Pause") }
                }
                if (phase != ClockPhase.IDLE) {
                    OutlinedButton(onClick = onReset, modifier = Modifier.weight(1f).heightIn(min = 64.dp)) { Text("Reset") }
                }
            }
            val result = clock.resultSec(now)
            val stopped = phase == ClockPhase.PAUSED || phase == ClockPhase.DONE
            if (t.setId != null && stopped && result > 0) {
                Button(onClick = { onSave(true) }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                    val time = Fmt.duration(result.toLong())
                    Text(if (t.next != null) "Save $time, then the ${t.next.label} side" else "Save $time & log set")
                }
                TextButton(onClick = { onSave(false) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Save time only") }
            }
            TextButton(onClick = onClose, enabled = !running || phase == ClockPhase.DONE, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Close")
            }
        }
    }
}

/** Short beeps on 3·2·1 (get-ready and the countdown's end), a long beep and a buzz at 0. */
@Composable
private fun Alerts(phase: ClockPhase, shown: Int, mode: ClockMode, sound: Boolean, vibrate: Boolean) {
    val context = LocalContext.current
    val tone = remember { runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, VOLUME) }.getOrNull() }
    DisposableEffect(Unit) { onDispose { tone?.release() } }
    val countingDown = phase == ClockPhase.GET_READY || (phase == ClockPhase.RUNNING && mode == ClockMode.COUNTDOWN)
    LaunchedEffect(phase, shown) {
        if (countingDown && shown in 1..LAST_BEEPS && sound) tone?.startTone(ToneGenerator.TONE_PROP_BEEP, SHORT_MS)
        if (phase == ClockPhase.DONE) {
            if (sound) tone?.startTone(ToneGenerator.TONE_PROP_BEEP2, LONG_MS)
            if (vibrate) buzz(context)
        }
    }
}

private fun buzz(context: Context) {
    val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        context.getSystemService(Vibrator::class.java)
    } ?: return
    vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 400, 200, 400, 200, 600), -1))
}

private const val TICK_MS = 100L
private const val STEP_SEC = 15
private const val VOLUME = 80
private const val LAST_BEEPS = 3
private const val SHORT_MS = 120
private const val LONG_MS = 600

package app.ironlog.ui.run

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.LaunchRequests
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.LiveTrack
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.AppSettings
import app.ironlog.service.LiveRun
import app.ironlog.service.RunController
import app.ironlog.service.RunStatus
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.ConfirmDialog
import app.ironlog.ui.rememberNow
import app.ironlog.ui.theme.BigNumberStyle
import app.ironlog.ui.theme.NumberStyle
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class LiveRunUi(val run: LiveRun? = null, val settings: AppSettings = AppSettings(), val loading: Boolean = true)

@HiltViewModel
class LiveRunViewModel @Inject constructor(
    private val controller: RunController,
    settings: SettingsRepository,
    private val launchRequests: LaunchRequests,
) : ViewModel() {
    val state: StateFlow<LiveRunUi> = combine(controller.state, settings.settings) { r, s -> LiveRunUi(r, s, loading = false) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LiveRunUi())

    /** Notification "Stop" (F7.2): opens here and asks to finish. */
    val stopRequests = launchRequests.openRun

    fun consumeStop() = launchRequests.consumed()

    fun togglePause() {
        viewModelScope.launch { controller.togglePause() }
    }

    fun finish(onDone: (Long) -> Unit) {
        viewModelScope.launch { controller.finish()?.let(onDone) }
    }

    fun discard(onDone: () -> Unit) {
        viewModelScope.launch {
            controller.discard()
            onDone()
        }
    }
}

/** S17 live run: big stats, map, Pause/Resume, hold-to-stop, screen lock against pocket taps (F7.7). */
@Composable
fun LiveRunScreen(onBack: () -> Unit, onFinished: (Long) -> Unit, onDiscarded: () -> Unit, vm: LiveRunViewModel = hiltViewModel()) {
    val ui by vm.state.collectAsStateWithLifecycle()
    val stopRequest by vm.stopRequests.collectAsStateWithLifecycle()
    var locked by remember { mutableStateOf(false) }
    var confirmFinish by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    LaunchedEffect(stopRequest) {
        if (stopRequest?.stop == true) {
            locked = false
            confirmFinish = true
        }
        if (stopRequest != null) vm.consumeStop()
    }
    val run = ui.run
    LaunchedEffect(run == null, ui.loading) { if (!ui.loading && run == null && !leaving) onBack() }
    if (run == null) return
    val s = ui.settings
    val unit = s.unitDistance
    val now = rememberNow()
    val moving = run.movingSec(now)
    val paused = run.status != RunStatus.RECORDING

    Scaffold(
        topBar = {
            BackTopBar(
                run.type.label + if (run.status ==
                    RunStatus.AUTO_PAUSED
                ) {
                    " · auto-paused"
                } else if (paused) {
                    " · paused"
                } else {
                    ""
                },
                onBack
            ) {
                GpsBadge(run, now)
                IconButton(onClick = {
                    locked = true
                }, modifier = Modifier.size(48.dp)) { Icon(Icons.Default.Lock, contentDescription = "Lock screen") }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.fillMaxSize()) {
                Text(
                    Units.formatDuration(moving),
                    style = BigNumberStyle.copy(fontSize = 64.sp),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                    BigStat("Distance (${unit.label})", Units.formatDecimals(Units.fromMeters(run.distanceM, unit), 2), Modifier.weight(1f))
                    BigStat("Pace", Units.formatPace(run.currentPaceSecPerKm, unit, withUnit = false), Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp)) {
                    SmallStat("Avg pace", Units.formatPace(run.avgPaceSecPerKm(now), unit), Modifier.weight(1f))
                    val split = LiveTrack.splitIndex(run.distanceM, Units.splitMeters(unit)) + 1
                    SmallStat(
                        "${unit.label.uppercase()} $split",
                        Units.formatDuration((moving - run.splitStartSec).coerceAtLeast(0)),
                        Modifier.weight(1f)
                    )
                }
                RouteMap(run.route, tiles = s.mapTiles, follow = true, modifier = Modifier.fillMaxWidth().weight(1f))
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Surface(
                        onClick = vm::togglePause,
                        shape = RoundedCornerShape(16.dp),
                        color = if (paused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.weight(1f).height(72.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (paused) Icons.Default.PlayArrow else Icons.Default.Pause, contentDescription = null)
                            Spacer(Modifier.size(8.dp))
                            Text(if (paused) "Resume" else "Pause", style = MaterialTheme.typography.titleLarge)
                        }
                    }
                    HoldToStop(onStop = { confirmFinish = true }, modifier = Modifier.weight(1f).height(72.dp))
                }
            }
            if (locked) LockOverlay(onUnlock = { locked = false })
        }
    }
    if (confirmFinish) {
        AlertDialog(
            onDismissRequest = { confirmFinish = false },
            title = { Text("Finish ${run.type.label.lowercase()}?") },
            text = { Text("${Units.formatDistance(run.distanceM, unit, withUnit = true)} in ${Units.formatDuration(moving)}.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmFinish = false
                    leaving = true
                    vm.finish(onFinished)
                }) { Text("Finish") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        confirmFinish = false
                        confirmDiscard = true
                    }) { Text("Discard", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { confirmFinish = false }) { Text("Keep going") }
                }
            },
        )
    }
    if (confirmDiscard) {
        ConfirmDialog(
            title = "Discard this ${run.type.label.lowercase()}?",
            text = "The route and stats are deleted. This can't be undone.",
            confirmLabel = "Discard",
            onConfirm = {
                confirmDiscard = false
                leaving = true
                vm.discard(onDiscarded)
            },
            onDismiss = { confirmDiscard = false },
        )
    }
}

@Composable
private fun GpsBadge(run: LiveRun, now: Long) {
    val stale = run.lastFixAt == null || now - run.lastFixAt > GPS_STALE_MS
    val acc = run.accuracyM
    val (label, color) = when {
        run.status == RunStatus.PAUSED -> "GPS off" to MaterialTheme.colorScheme.onSurfaceVariant
        stale -> "No GPS" to MaterialTheme.colorScheme.error
        acc != null && acc <= GOOD_ACC -> "GPS ±${acc.toInt()} m" to MaterialTheme.colorScheme.primary
        else -> "GPS ±${acc?.toInt() ?: "?"} m" to MaterialTheme.colorScheme.tertiary
    }
    Text(label, color = color, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = 4.dp))
}

private const val GPS_STALE_MS = 10_000L
private const val GOOD_ACC = 15.0

@Composable
private fun BigStat(label: String, value: String, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = BigNumberStyle.copy(fontSize = 44.sp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SmallStat(label: String, value: String, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = NumberStyle)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Stop needs a 1.2 s hold (S17) so a pocket tap can't end the run; a short tap only shows the hint. */
@Composable
private fun HoldToStop(onStop: () -> Unit, modifier: Modifier) {
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var hint by remember { mutableStateOf(false) }
    Box(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.errorContainer)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    val job = scope.launch {
                        progress.snapTo(0f)
                        progress.animateTo(1f, tween(HOLD_MS, easing = LinearEasing))
                        onStop()
                    }
                    do {
                        val event = awaitPointerEvent()
                    } while (event.changes.any { it.pressed })
                    if (progress.value < 1f) {
                        job.cancel()
                        hint = true
                        scope.launch { progress.animateTo(0f, tween(RESET_MS)) }
                    } else {
                        scope.launch { progress.snapTo(0f) }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.align(Alignment.CenterStart).fillMaxHeight().fillMaxWidth(progress.value)
                .background(MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Stop, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                Spacer(Modifier.size(8.dp))
                Text("Stop", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onErrorContainer)
            }
            if (hint) Text("Hold to stop", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onErrorContainer)
        }
    }
}

private const val HOLD_MS = 1200
private const val RESET_MS = 200

/**
 * Pocket lock (F7.7): a full-screen layer swallows every touch; the unlock pill is a sibling drawn on top,
 * so only a long press on it gets through.
 */
@Composable
private fun LockOverlay(onUnlock: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.35f)).pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    do {
                        val e = awaitPointerEvent()
                        e.changes.forEach { it.consume() }
                    } while (e.changes.any { it.pressed })
                }
            },
        )
        Surface(
            shape = RoundedCornerShape(32.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 48.dp).pointerInput(Unit) {
                detectTapGestures(onLongPress = { onUnlock() })
            },
        ) {
            Row(Modifier.padding(horizontal = 24.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.LockOpen, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text("Locked · hold to unlock", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            }
        }
    }
}

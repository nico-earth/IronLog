package app.ironlog.ui.run

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.BuildConfig
import app.ironlog.R
import app.ironlog.data.repo.RunRepository
import app.ironlog.service.LocationSources
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.EmptyState
import app.ironlog.ui.theme.Success
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Opens [intent], falling back to the app's info page (never hard-code Samsung's internal activities). */
private fun Context.openOr(intent: Intent) {
    try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        startActivity(appDetails(this))
    } catch (_: SecurityException) {
        startActivity(appDetails(this))
    }
}

/** F7.4 Samsung checklist, also reachable from Settings → GPS. Texts live in strings_gps.xml. */
@Composable
fun SamsungChecklistScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }
    val unrestricted = remember(refresh) {
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    }
    val powerSave = remember(refresh) { context.getSystemService(PowerManager::class.java).isPowerSaveMode }
    Scaffold(topBar = { BackTopBar(stringResource(R.string.samsung_title), onBack) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.samsung_intro))
            Step(1, stringResource(R.string.samsung_step1), if (unrestricted) "Battery: unrestricted ✓" else null) {
                OutlinedButton(onClick = { context.openOr(appDetails(context)) }) { Text("Open app info") }
            }
            Step(2, stringResource(R.string.samsung_step2)) {
                OutlinedButton(onClick = { context.openOr(Intent(Intent.ACTION_POWER_USAGE_SUMMARY)) }) { Text("Open battery settings") }
            }
            Step(3, stringResource(R.string.samsung_step3)) {}
            Step(4, stringResource(R.string.samsung_step4)) {
                OutlinedButton(onClick = {
                    context.openOr(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                }) { Text("Open location settings") }
            }
            Step(5, stringResource(R.string.samsung_step5), if (powerSave) "Power saving is ON right now" else "Power saving is off ✓") {
                OutlinedButton(onClick = { context.openOr(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)) }) { Text("Open power saving") }
            }
            TextButton(onClick = { context.openOr(Intent(Intent.ACTION_VIEW, Uri.parse("https://dontkillmyapp.com/samsung"))) }) {
                Text(stringResource(R.string.samsung_more))
            }
        }
    }
}

@Composable
private fun Step(n: Int, text: String, status: String? = null, action: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("$n. $text", style = MaterialTheme.typography.bodyLarge)
        status?.let {
            Text(
                it,
                color = if (it.endsWith("✓")) Success else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.labelLarge
            )
        }
        action()
    }
}

@HiltViewModel
class GpsDiagnosticsViewModel @Inject constructor(private val repo: RunRepository, private val sources: LocationSources) : ViewModel() {
    val entries = repo.diagnostics.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun clear() {
        viewModelScope.launch { repo.clearDiagnostics() }
    }

    /** Debug (acceptance M3 #8): the GPX playback withholds fixes for 30 s. */
    fun simulateStall() {
        sources.simulateStall(STALL_SEC)
        viewModelScope.launch { repo.log("Debug: simulated GPS stall", "$STALL_SEC s") }
    }

    companion object {
        const val STALL_SEC = 30
    }
}

private val DiagTime = DateTimeFormatter.ofPattern("d MMM HH:mm:ss")

/** F7.4a diagnostics log (Settings → GPS → Diagnostics). */
@Composable
fun GpsDiagnosticsScreen(onBack: () -> Unit, vm: GpsDiagnosticsViewModel = hiltViewModel()) {
    val entries by vm.entries.collectAsStateWithLifecycle()
    Scaffold(topBar = { BackTopBar("GPS diagnostics", onBack) { TextButton(onClick = vm::clear) { Text("Clear") } } }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 32.dp)) {
            if (BuildConfig.DEBUG) {
                item {
                    OutlinedButton(onClick = vm::simulateStall, modifier = Modifier.padding(16.dp).heightIn(min = 48.dp)) {
                        Text("Simulate GPS stall (${GpsDiagnosticsViewModel.STALL_SEC} s, simulated GPS only)")
                    }
                }
            }
            if (entries.isEmpty()) item { EmptyState("Nothing logged", "Run starts, pauses, GPS stalls and recoveries show up here.") }
            items(entries, key = { it.id }) { e ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(e.event, style = MaterialTheme.typography.bodyLarge)
                        e.detail?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text(
                        Instant.ofEpochMilli(e.t).atZone(ZoneId.systemDefault()).format(DiagTime),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider()
            }
        }
    }
}

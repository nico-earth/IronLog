package app.ironlog.ui.run

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.R
import app.ironlog.data.repo.ProgramRepository
import app.ironlog.data.repo.RunRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.model.ActivityType
import app.ironlog.domain.model.AppSettings
import app.ironlog.service.LocationSources
import app.ironlog.service.RunController
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.LinkRow
import app.ironlog.ui.nav.PreRunRoute
import app.ironlog.ui.theme.Success
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** GPS readiness on the pre-run screen (F7.1): "good" means accuracy ≤ 15 m. */
sealed interface GpsStatus {
    data object Searching : GpsStatus
    data class Fix(val accuracyM: Double) : GpsStatus {
        val good get() = accuracyM <= GOOD_ACCURACY_M
    }
}

private const val GOOD_ACCURACY_M = 15.0

data class PreRunState(
    val settings: AppSettings = AppSettings(),
    val type: ActivityType = ActivityType.RUN,
    val gps: GpsStatus = GpsStatus.Searching,
    val dayLabel: String? = null,
    val plan: String? = null,
    val starting: Boolean = false,
)

@HiltViewModel
class PreRunViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val sources: LocationSources,
    private val controller: RunController,
    private val programs: ProgramRepository,
    private val runs: RunRepository,
    private val settingsRepo: SettingsRepository,
) : ViewModel() {
    private val programDayId = savedStateHandle.toRoute<PreRunRoute>().programDayId.takeIf { it > 0 }
    private val local = MutableStateFlow(PreRunState())

    val state: StateFlow<PreRunState> = combine(local, settingsRepo.settings) { l, s -> l.copy(settings = s) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PreRunState())

    private var gpsJob: Job? = null
    private var typePicked = false

    init {
        // Starts on the last type used, unless a chip was tapped first.
        viewModelScope.launch {
            val last = runs.lastType()
            if (!typePicked) local.value = local.value.copy(type = last)
        }
        viewModelScope.launch {
            programDayId?.let { programs.day(it) }?.let { d -> local.value = local.value.copy(dayLabel = d.label, plan = d.cardioPlan) }
        }
    }

    /** Listens to GPS while the screen is visible and permission is granted, to show the status (F7.1). */
    fun watchGps() {
        if (gpsJob?.isActive == true || !sources.hasPermission()) return
        gpsJob = viewModelScope.launch {
            sources.primary().fixes().collect { f -> local.value = local.value.copy(gps = GpsStatus.Fix(f.accuracyM)) }
        }
    }

    fun stopGps() {
        gpsJob?.cancel()
        gpsJob = null
    }

    fun setType(t: ActivityType) {
        typePicked = true
        local.value = local.value.copy(type = t)
    }

    fun batteryPromptShown() {
        viewModelScope.launch { settingsRepo.setBatteryPromptShown(true) }
    }

    fun start(onStarted: () -> Unit) {
        if (local.value.starting) return
        local.value = local.value.copy(starting = true)
        stopGps()
        viewModelScope.launch {
            controller.start(local.value.type, programDayId)
            onStarted()
        }
    }
}

/** S16 pre-run: permission and battery explainers, GPS status, activity type, Start. */
@Composable
fun PreRunScreen(onBack: () -> Unit, onStarted: () -> Unit, onSamsung: () -> Unit, vm: PreRunViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var asked by remember { mutableStateOf(false) }
    var batteryDialog by remember { mutableStateOf(false) }
    val hasLocation = remember(refresh) { granted(context, Manifest.permission.ACCESS_FINE_LOCATION) }
    val hasNotif = remember(refresh) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            granted(context, Manifest.permission.POST_NOTIFICATIONS)
    }
    val power = context.getSystemService(PowerManager::class.java)
    val powerSave = remember(refresh) { power.isPowerSaveMode }
    val locationOn = remember(refresh) { context.getSystemService(LocationManager::class.java).isLocationEnabled }

    LifecycleResumeEffect(hasLocation) {
        refresh++
        if (hasLocation) vm.watchGps()
        onPauseOrDispose { vm.stopGps() }
    }
    val locationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asked = true
        refresh++
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }
    val batteryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        vm.start(onStarted)
    }

    fun startPressed() {
        val needsBattery = !power.isIgnoringBatteryOptimizations(context.packageName) && !state.settings.batteryPromptShown
        if (needsBattery) batteryDialog = true else vm.start(onStarted)
    }

    Scaffold(topBar = { BackTopBar(state.dayLabel ?: "Start ${state.type.label.lowercase()}", onBack) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            state.plan?.let { Text("Plan: $it", style = MaterialTheme.typography.titleMedium) }
            if (!hasLocation) {
                val activity = context.findActivity()
                val blocked = asked && activity != null &&
                    !activity.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)
                InfoCard(
                    stringResource(R.string.gps_perm_title),
                    stringResource(if (blocked) R.string.gps_perm_denied else R.string.gps_perm_body)
                ) {
                    if (blocked) {
                        OutlinedButton(onClick = { context.startActivity(appDetails(context)) }) { Text("Open app settings") }
                    } else {
                        OutlinedButton(onClick = {
                            locationLauncher.launch(
                                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                            )
                        }) { Text("Allow location") }
                    }
                }
            } else {
                GpsRow(state.gps, locationOn)
            }
            if (!locationOn) {
                InfoCard("Location is off", "Turn on location for the GPS to work.") {
                    OutlinedButton(onClick = {
                        context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                    }) { Text("Location settings") }
                }
            }
            if (!hasNotif) {
                InfoCard("Notifications", stringResource(R.string.gps_notif_body)) {
                    OutlinedButton(onClick = {
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }) { Text("Allow notifications") }
                }
            }
            if (powerSave) InfoCard("Power saving is on", stringResource(R.string.battery_power_save), warning = true) {}
            Text("Activity", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActivityType.entries.forEach { t ->
                    FilterChip(selected = t == state.type, onClick = {
                        vm.setType(t)
                    }, label = { Text(t.label) }, modifier = Modifier.heightIn(min = 48.dp))
                }
            }
            if (Build.MANUFACTURER.equals("samsung", ignoreCase = true)) {
                LinkRow(stringResource(R.string.samsung_title), onSamsung, subtitle = "Keep One UI from stopping long runs")
            }
            Spacer(Modifier.size(8.dp))
            val weak = (state.gps as? GpsStatus.Fix)?.good != true
            if (hasLocation && weak) {
                Text(
                    "GPS isn't locked yet. You can start now; the first minute may be less accurate.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            BigButton(
                text = "Start ${state.type.label.lowercase()}",
                onClick = ::startPressed,
                icon = Icons.AutoMirrored.Filled.DirectionsRun,
                enabled = hasLocation && !state.starting,
                modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp),
            )
        }
    }
    if (batteryDialog) {
        AlertDialog(
            onDismissRequest = { batteryDialog = false },
            title = { Text(stringResource(R.string.battery_title)) },
            text = { Text(stringResource(R.string.battery_body)) },
            confirmButton = {
                TextButton(onClick = {
                    batteryDialog = false
                    vm.batteryPromptShown()
                    @SuppressLint("BatteryLife") // F7.4: allowed for a sideloaded personal app, asked once with an explainer
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
                    batteryLauncher.launch(intent)
                }) { Text("Continue") }
            },
            dismissButton = {
                TextButton(onClick = {
                    batteryDialog = false
                    vm.batteryPromptShown()
                    vm.start(onStarted)
                }) { Text("Not now") }
            },
        )
    }
}

@Composable
private fun GpsRow(gps: GpsStatus, locationOn: Boolean) {
    val (label, color) = when {
        !locationOn -> "GPS off" to MaterialTheme.colorScheme.error
        gps is GpsStatus.Fix && gps.good -> "GPS good · ±${gps.accuracyM.toInt()} m" to Success
        gps is GpsStatus.Fix -> "GPS weak · ±${gps.accuracyM.toInt()} m" to MaterialTheme.colorScheme.tertiary
        else -> "Searching for GPS…" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp)) {
        Surface(shape = CircleShape, color = color, modifier = Modifier.size(14.dp)) {}
        Spacer(Modifier.size(12.dp))
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
fun InfoCard(title: String, body: String, warning: Boolean = false, action: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (warning) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = if (warning) MaterialTheme.colorScheme.onErrorContainer else Color.Unspecified
            )
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = if (warning) MaterialTheme.colorScheme.onErrorContainer else Color.Unspecified
            )
            action()
        }
    }
}

private fun granted(context: Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/** App info screen: the safe target on every OEM (don't hard-code Samsung's internal activities). */
fun appDetails(context: Context): Intent =
    Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:${context.packageName}")
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

fun Context.findActivity(): Activity? {
    var c = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

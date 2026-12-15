package app.ironlog.ui.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.HealthDao
import app.ironlog.data.health.HealthConnectGateway
import app.ironlog.data.health.HealthState
import app.ironlog.data.health.HealthStore
import app.ironlog.data.health.HealthSync
import app.ironlog.data.repo.TimeSource
import app.ironlog.service.HealthSyncScheduler
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.ConfirmDialog
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.theme.IronLogTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HealthUi(
    val sdk: Int = HealthConnectClient.SDK_UNAVAILABLE,
    val granted: Boolean = false,
    val state: HealthState = HealthState(),
    val sent: Int = 0,
    val message: String? = null,
)

/** Settings → Health Connect (M5 block 4): connect, status, send history, disconnect. */
@HiltViewModel
class HealthConnectViewModel @Inject constructor(
    private val gateway: HealthConnectGateway,
    private val store: HealthStore,
    private val sync: HealthSync,
    private val scheduler: HealthSyncScheduler,
    private val time: TimeSource,
    dao: HealthDao,
) : ViewModel() {
    private val live = MutableStateFlow(HealthUi())

    val ui: StateFlow<HealthUi> = combine(live, store.state, dao.observeCount()) { l, s, n -> l.copy(state = s, sent = n) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HealthUi())

    val permissions = HealthConnectGateway.PERMISSIONS

    /** On every resume: Health Connect may have been installed, updated, or permissions changed in its own app. */
    fun refresh() = viewModelScope.launch {
        val sdk = gateway.status()
        val granted = sdk == HealthConnectClient.SDK_AVAILABLE && gateway.ready()
        live.value = live.value.copy(sdk = sdk, granted = granted)
    }

    /** After the permission screen: connect only with all four, so a workout never goes out without its distance. */
    fun onPermissionResult(granted: Set<String>, allHistory: Boolean) = viewModelScope.launch {
        if (!granted.containsAll(permissions)) {
            live.value = live.value.copy(message = "IronLog needs all the permissions it asked for. Nothing was sent.")
            refresh()
            return@launch
        }
        val since = if (allHistory) 0L else startOfToday()
        if (store.current().enabled) store.setSince(minOf(since, store.current().since)) else store.enable(since)
        scheduler.sync()
        scheduler.runNow()
        live.value = live.value.copy(message = "Connected. Sending now; this can take a few minutes for years of history.")
        refresh()
    }

    fun syncNow() {
        scheduler.runNow()
        live.value = live.value.copy(message = "Syncing…")
    }

    fun sendAllHistory() = viewModelScope.launch {
        store.setSince(0)
        scheduler.runNow()
        live.value = live.value.copy(message = "Sending all history…")
    }

    /** Revokes IronLog's permissions. What was already sent stays in Health Connect (delete it there if wanted). */
    fun disconnect() = viewModelScope.launch {
        runCatching { gateway.revokeAll() }
        store.disable()
        sync.forget()
        scheduler.sync()
        live.value = live.value.copy(message = "Disconnected. Workouts already sent stay in Health Connect until you delete them there.")
        refresh()
    }

    private fun startOfToday(): Long = Instant.ofEpochMilli(time.now()).atZone(time.zone()).toLocalDate().atStartOfDay(time.zone())
        .toInstant().toEpochMilli()
}

@Composable
fun HealthConnectScreen(onBack: () -> Unit, vm: HealthConnectViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var allHistory by remember { mutableStateOf(true) }
    var confirmDisconnect by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
        vm.onPermissionResult(granted, allHistory)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }
    val s = ui.state
    Scaffold(topBar = { BackTopBar("Health Connect", onBack) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            Text(
                "IronLog can write your workouts, cardio and runs (with distance and route) to Health Connect, so they " +
                    "show up in Samsung Health, Google Fit, Fitbit and other apps. This page only sends: the one thing " +
                    "IronLog can read is your step count, if you turn that on under Steps. Health Connect stays on the phone.",
                Modifier.padding(16.dp),
            )
            ui.message?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.primary) }
            when {
                ui.sdk == HealthConnectClient.SDK_UNAVAILABLE -> Unavailable(
                    "Health Connect isn't available on this phone.",
                    "Get Health Connect",
                ) { openStore(context) }
                ui.sdk == HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> Unavailable(
                    "Health Connect needs an update first.",
                    "Update Health Connect",
                ) { openStore(context) }
                !s.enabled -> {
                    SectionHeader("Connect")
                    ChoiceRow("All my history", "Every finished workout, cardio entry and run", allHistory) { allHistory = true }
                    ChoiceRow("From today", "Only what you log from now on", !allHistory) { allHistory = false }
                    BigButton("Connect…", onClick = { launcher.launch(vm.permissions) }, modifier = Modifier.fillMaxWidth().padding(16.dp))
                }
                else -> Connected(ui, onGrant = { launcher.launch(vm.permissions) }, onSync = vm::syncNow, onAll = vm::sendAllHistory) {
                    confirmDisconnect = true
                }
            }
            if (ui.sdk != HealthConnectClient.SDK_UNAVAILABLE) {
                TextButton(onClick = {
                    runCatching { context.startActivity(HealthConnectClient.getHealthConnectManageDataIntent(context)) }
                }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Open Health Connect") }
            }
        }
    }
    if (confirmDisconnect) {
        ConfirmDialog(
            title = "Disconnect Health Connect?",
            text =
                "IronLog stops writing and gives up its permissions, the one for counting steps included (you can turn steps back on). " +
                    "Workouts already sent stay in Health Connect.",
            confirmLabel = "Disconnect",
            onConfirm = {
                confirmDisconnect = false
                vm.disconnect()
            },
            onDismiss = { confirmDisconnect = false },
        )
    }
}

@Composable
private fun Connected(ui: HealthUi, onGrant: () -> Unit, onSync: () -> Unit, onAll: () -> Unit, onDisconnect: () -> Unit) {
    val s = ui.state
    SectionHeader("Status")
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(if (ui.granted) "Connected" else "A permission was removed", style = MaterialTheme.typography.titleMedium)
        Text("${Fmt.count(ui.sent, "session")} in Health Connect" + if (s.since > 0) " (since ${day(s.since)})" else " (all history)")
        s.lastAt?.let { Text("Last sync ${whenText(it)}: ${s.lastWritten} written, ${s.lastDeleted} deleted.") }
        s.lastError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!ui.granted) BigButton("Grant permissions…", onClick = onGrant, modifier = Modifier.fillMaxWidth())
        OutlinedButton(onClick = onSync, enabled = ui.granted, modifier = Modifier.fillMaxWidth()) { Text("Sync now") }
        if (s.since >
            0
        ) {
            OutlinedButton(onClick = onAll, enabled = ui.granted, modifier = Modifier.fillMaxWidth()) { Text("Send all history") }
        }
        OutlinedButton(onClick = onDisconnect, modifier = Modifier.fillMaxWidth()) {
            Text("Disconnect", color = MaterialTheme.colorScheme.error)
        }
    }
    Text(
        "Syncs 20 seconds after you finish, delete or import something, and once a day. Edits to past workouts go out " +
            "with the next sync. Samsung Health: turn on Settings → Health Connect sync in Samsung Health.",
        Modifier.padding(horizontal = 16.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Unavailable(text: String, button: String, onClick: () -> Unit) {
    Text(text, Modifier.padding(16.dp))
    BigButton(button, onClick = onClick, modifier = Modifier.fillMaxWidth().padding(16.dp))
}

@Composable
private fun ChoiceRow(title: String, sub: String, selected: Boolean, onClick: () -> Unit) {
    androidx.compose.material3.ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(sub) },
        leadingContent = { androidx.compose.material3.RadioButton(selected = selected, onClick = onClick) },
        modifier = Modifier.fillMaxWidth().selectable(selected, onClick = onClick, role = Role.RadioButton),
    )
}

private val DayFmt = DateTimeFormatter.ofPattern("d MMM yyyy")
private val WhenFmt = DateTimeFormatter.ofPattern("d MMM, HH:mm")

private fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(DayFmt)

private fun whenText(millis: Long) = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(WhenFmt)

private fun openStore(context: android.content.Context) {
    val uri = Uri.parse("market://details?id=com.google.android.apps.healthdata&url=healthconnect%3A%2F%2Fonboarding")
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage("com.android.vending"))
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
    }
}

/**
 * Shown by Health Connect from "Why does IronLog need this?" (and Android 14's permission usage screen). Required
 * for Health Connect to offer IronLog at all.
 */
class HealthPrivacyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            IronLogTheme {
                Scaffold(topBar = { BackTopBar("IronLog and your health data", ::finish) }) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState())) {
                        Text(PRIVACY_TEXT)
                    }
                }
            }
        }
    }

    companion object {
        const val PRIVACY_TEXT =
            "IronLog writes to Health Connect: your finished workouts (as strength training), cardio entries " +
                "(type, time, distance, calories) and runs (time, distance and the GPS route). The only " +
                "thing it reads is your step count, to show your steps per day, and only if you turn that on.\n\n" +
                "IronLog has no account, no ads and no analytics, and doesn't send your workouts or steps anywhere. " +
                "You can disconnect in IronLog → Settings → Health Connect, and delete what IronLog wrote from Health Connect " +
                "itself."
    }
}

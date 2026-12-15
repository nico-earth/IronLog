package app.ironlog.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.ai.AiOutcome
import app.ironlog.data.ai.AiReviewRepository
import app.ironlog.data.ai.AiState
import app.ironlog.data.ai.AiStore
import app.ironlog.data.ai.AnthropicAiClient
import app.ironlog.data.ai.ApiKeyStore
import app.ironlog.service.AiReviewScheduler
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.components.SwitchRow
import java.time.DayOfWeek
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AiSettingsUi(
    val busy: Boolean = false,
    val message: String? = null,
    /** JSON preview, or a sentence when there is nothing to send. */
    val preview: String? = null,
)

/** Settings → AI weekly review (M5 block 5). Off until the user pastes a key and turns it on. */
@HiltViewModel
class AiReviewSettingsViewModel @Inject constructor(
    private val keys: ApiKeyStore,
    private val store: AiStore,
    private val repo: AiReviewRepository,
    private val scheduler: AiReviewScheduler,
) : ViewModel() {
    private val _ui = MutableStateFlow(AiSettingsUi())
    val ui: StateFlow<AiSettingsUi> = _ui.asStateFlow()
    val hasKey: StateFlow<Boolean> = keys.hasKey
    val state: StateFlow<AiState> = store.state.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AiState())

    /** Last four characters, so it's clear which key is stored without showing it. */
    fun keyHint(): String = keys.get()?.takeLast(KEY_HINT)?.let { "…$it" } ?: "unreadable, paste it again"

    fun saveKey(key: String) {
        val k = key.trim()
        if (k.length < MIN_KEY) {
            _ui.update { it.copy(message = "That doesn't look like an API key.") }
            return
        }
        keys.set(k)
        _ui.update { it.copy(message = "Key saved on this phone (encrypted).") }
    }

    fun removeKey() = viewModelScope.launch {
        keys.set(null)
        store.setEnabled(false)
        store.setPhotos(false)
        scheduler.sync()
        _ui.update { it.copy(message = "Key removed. Weekly reviews and photos are off.") }
    }

    fun setEnabled(on: Boolean) = viewModelScope.launch {
        store.setEnabled(on && keys.hasKey.value)
        scheduler.sync()
        if (on) scheduler.checkNow()
    }

    fun setPhotos(on: Boolean) = viewModelScope.launch { store.setPhotos(on && keys.hasKey.value) }

    fun setPhotoModel(id: String) = viewModelScope.launch { store.setPhotoModel(id) }

    fun setDay(day: DayOfWeek) = viewModelScope.launch {
        store.setDay(day)
    }

    fun showPreview() = viewModelScope.launch {
        val week = repo.lastWeekStart()
        val json = repo.preview(week)
        _ui.update { it.copy(preview = json ?: "No workouts or runs in the week of ${week.format(WEEK)}: nothing would be sent.") }
    }

    fun closePreview() = _ui.update { it.copy(preview = null) }

    fun reviewNow() {
        _ui.update { it.copy(busy = true, message = "Asking Claude…") }
        viewModelScope.launch {
            val week = repo.lastWeekStart()
            val msg = when (val o = repo.generate(week)) {
                is AiOutcome.Saved -> "Review for the week of ${week.format(WEEK)} saved. It's on the Progress tab."
                AiOutcome.NoKey -> "Paste an API key first."
                AiOutcome.NoData -> "No workouts or runs in the week of ${week.format(WEEK)}."
                is AiOutcome.Error -> o.message
            }
            _ui.update { it.copy(busy = false, message = msg) }
        }
    }

    private companion object {
        const val KEY_HINT = 4
        const val MIN_KEY = 20
        val WEEK: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM")
    }
}

/** N12: meals and labels from photos. */
@Composable
private fun PhotoSettings(state: AiState, hasKey: Boolean, onPhotos: (Boolean) -> Unit, onModel: (String) -> Unit) {
    SectionHeader("Photos")
    SwitchRow(
        "Meals and labels from photos",
        state.photos && hasKey,
        onPhotos,
        subtitle = if (hasKey) "Adds “Estimate from photo” to each meal's ⋮ menu" else "Save a key first",
    )
    Text(
        "You see each photo and confirm before it's sent. Only the picture goes out, without place, time or phone details, plus a " +
            "note if you type one. About a cent per photo. Nutrition labels are read on the phone first, for free; Claude is for " +
            "the ones that fail.",
        Modifier.padding(horizontal = 16.dp),
        style = MaterialTheme.typography.bodySmall,
    )
    if (!state.photos || !hasKey) return
    var model by remember(state.photoModel) { mutableStateOf(state.photoModel) }
    OutlinedTextField(
        value = model,
        onValueChange = { model = it },
        label = { Text("Model for photos") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        supportingText = { Text("Change it only if Anthropic retires this one. Empty = the default.") },
        modifier = Modifier.fillMaxWidth().padding(16.dp, 8.dp, 16.dp, 0.dp),
    )
    if (model.trim() != state.photoModel) {
        TextButton(onClick = { onModel(model) }, modifier = Modifier.padding(horizontal = 8.dp).heightIn(min = 48.dp)) {
            Text("Save model")
        }
    }
}

@Composable
fun AiReviewSettingsScreen(onBack: () -> Unit, vm: AiReviewSettingsViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val hasKey by vm.hasKey.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    var keyText by remember { mutableStateOf("") }
    val locale = LocalConfiguration.current.locales[0]
    Scaffold(topBar = { BackTopBar("Claude (AI)", onBack) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            Text(
                "Two optional helpers that use Claude, by Anthropic. Both are off until you turn them on, and both use your own " +
                    "Anthropic API key, billed to your account.",
                Modifier.padding(16.dp),
            )
            ui.message?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.primary) }
            state.lastError?.let { Text("Last attempt: $it", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }

            SectionHeader("API key")
            if (hasKey) {
                Text("Key saved (${vm.keyHint()}). Stored encrypted on this phone; never in backups.", Modifier.padding(horizontal = 16.dp))
                TextButton(onClick = vm::removeKey, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text("Remove key", color = MaterialTheme.colorScheme.error)
                }
            } else {
                Text(
                    "Create one at console.anthropic.com → API keys, then paste it here.",
                    Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = keyText,
                    onValueChange = { keyText = it },
                    label = { Text("Anthropic API key") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                )
                BigButton("Save key", onClick = {
                    vm.saveKey(keyText)
                    keyText = ""
                }, enabled = keyText.isNotBlank(), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            }

            PhotoSettings(state, hasKey, vm::setPhotos, vm::setPhotoModel)

            SectionHeader("Weekly review")
            Text(
                "Once a week, IronLog sends a summary of last week and shows you a short coach's review on the Progress tab, for a " +
                    "few cents a week. Only totals are sent: routine and exercise names, top sets, estimated 1RMs, PRs, sets per " +
                    "muscle, run totals and your body-weight trend. No notes, no times of day, no GPS.",
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall,
            )
            SwitchRow(
                "Weekly review",
                state.enabled && hasKey,
                { vm.setEnabled(it) },
                subtitle = if (hasKey) "Reviews last week, then notifies you" else "Save a key first",
            )
            Text("Write it on", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelLarge)
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DayOfWeek.entries.forEach { d ->
                    FilterChip(
                        selected = state.day == d,
                        onClick = { vm.setDay(d) },
                        label = { Text(d.getDisplayName(TextStyle.SHORT, locale)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = vm::showPreview, modifier = Modifier.fillMaxWidth()) { Text("Show what would be sent") }
                OutlinedButton(onClick = vm::reviewNow, enabled = hasKey && !ui.busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Review last week now")
                }
            }
            Text(
                "Model: ${AnthropicAiClient.MODEL}, low effort. Reviews are kept on the phone and included in backups.",
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    ui.preview?.let { text ->
        AlertDialog(
            onDismissRequest = vm::closePreview,
            title = { Text("What would be sent") },
            text = {
                Text(
                    text,
                    Modifier.verticalScroll(rememberScrollState()),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                )
            },
            confirmButton = { TextButton(onClick = vm::closePreview) { Text("Close") } },
        )
    }
}

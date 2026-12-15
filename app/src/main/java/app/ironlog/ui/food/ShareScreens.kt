package app.ironlog.ui.food

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import app.ironlog.data.food.BFoodShare
import app.ironlog.data.food.FoodShareRepository
import app.ironlog.data.food.SharePreview
import app.ironlog.data.food.ShareRead
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.EmptyState
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.format.Fmt
import app.ironlog.ui.nav.FoodImportRoute
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Sends a recipe or template through Android's share sheet (N11.1). */
class FoodSharer @Inject constructor(private val share: FoodShareRepository) {
    suspend fun recipe(context: Context, foodId: Long): Boolean = send(context, share.recipe(foodId))

    suspend fun template(context: Context, id: Long): Boolean = send(context, share.template(id))

    private suspend fun send(context: Context, s: BFoodShare?): Boolean {
        if (s == null) return false
        val file = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "share")
            // Only the file being sent stays behind.
            dir.deleteRecursively()
            dir.mkdirs()
            val name = s.name.replace(UNSAFE, " ").trim().take(MAX_NAME).ifEmpty { "Recipe" }
            File(dir, name + FoodShareRepository.EXTENSION).apply { writeText(share.text(s)) }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share ${s.name}"))
        return true
    }

    private companion object {
        val UNSAFE = Regex("[^\\p{L}\\p{N} _-]+")
        const val MAX_NAME = 60
    }
}

sealed interface FoodImportState {
    data object Reading : FoodImportState
    data class Bad(val why: String) : FoodImportState
    data class Ready(val preview: SharePreview) : FoodImportState
}

/** A received file: shown first, added on tap (N11.2). */
@HiltViewModel
class FoodImportViewModel @Inject constructor(
    handle: SavedStateHandle,
    @ApplicationContext private val context: Context,
    private val share: FoodShareRepository,
    private val messages: FoodMessages,
) : ViewModel() {
    private val _state = MutableStateFlow<FoodImportState>(FoodImportState.Reading)
    val state: StateFlow<FoodImportState> = _state.asStateFlow()
    private var busy = false

    init {
        viewModelScope.launch {
            val text = read(handle.toRoute<FoodImportRoute>().uri)
            _state.value = if (text == null) {
                FoodImportState.Bad(
                    "The file can't be read. Save it on this phone, then open it from Food → Templates → Open a shared recipe or template."
                )
            } else {
                when (val r = share.read(text)) {
                    is ShareRead.Bad -> FoodImportState.Bad(r.why)
                    is ShareRead.Ok -> FoodImportState.Ready(r.preview)
                }
            }
        }
    }

    /** Null if it can't be opened any more. Files too big to be a recipe are cut off, so they don't parse. */
    private suspend fun read(uri: String): String? = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openInputStream(uri.toUri())?.use { input ->
                val buffer = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(CHUNK)
                while (buffer.size() <= FoodShareRepository.MAX_BYTES) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    buffer.write(chunk, 0, n)
                }
                buffer.toString(Charsets.UTF_8.name())
            }
        } catch (_: java.io.IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun import(p: SharePreview, onDone: () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            share.import(p)
            messages.show("${p.file.name} added to your ${if (p.isTemplate) "templates" else "recipes"}")
            onDone()
        }
    }

    private companion object {
        const val CHUNK = 8_192
    }
}

@Composable
fun FoodImportScreen(onBack: () -> Unit, vm: FoodImportViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    Scaffold(topBar = { BackTopBar("Shared with you", onBack) }) { padding ->
        when (val s = state) {
            FoodImportState.Reading -> Unit
            is FoodImportState.Bad -> EmptyState("Nothing to add", s.why, Modifier.padding(padding))
            is FoodImportState.Ready -> Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
            ) { Preview(s.preview, onBack) { vm.import(s.preview, onBack) } }
        }
    }
}

@Composable
private fun Preview(p: SharePreview, onBack: () -> Unit, onImport: () -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(p.file.name, style = MaterialTheme.typography.headlineSmall)
        Text(if (p.isTemplate) "Meal template" else "Recipe", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (p.isKnown) Text("You already have it. Yours stays as it is.")
        if (p.missing > 0) {
            Text(
                "${Fmt.count(p.missing, "built-in food")} of it isn't in this version of IronLog and will be left out. " +
                    "Update the app first to get everything.",
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
    if (p.foods.isNotEmpty()) {
        SectionHeader("Foods that come with it")
        p.foods.forEach { (name, known) ->
            Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(name, Modifier.weight(1f))
                Text(if (known) "you have it" else "new", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(
            "Foods you already have stay as they are, so the calories can differ a little from the other phone.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp, 8.dp),
        )
    }
    if (p.isKnown) {
        BigButton("OK", onBack, Modifier.fillMaxWidth().padding(16.dp))
    } else {
        BigButton(if (p.isTemplate) "Add to my templates" else "Add to my recipes", onImport, Modifier.fillMaxWidth().padding(16.dp))
    }
}

/** "Open a shared file": for files saved from a message. Some apps lose the JSON type, so any file can be picked. */
@Composable
fun rememberShareFilePicker(onPick: (String) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { onPick(it.toString()) } }
    return { launcher.launch(arrayOf("*/*")) }
}

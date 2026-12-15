package app.ironlog.ui.food

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.ai.Confidence
import app.ironlog.data.ai.EstimatedItem
import app.ironlog.data.ai.PhotoAi
import app.ironlog.data.ai.PhotoAnswer
import app.ironlog.data.food.ConfirmedPortion
import app.ironlog.data.food.MealEstimates
import app.ironlog.data.photo.PhotoFiles
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.model.EnergyUnit
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.PhotoSource
import app.ironlog.ui.components.SwitchRow
import app.ironlog.ui.components.rememberPhotoSource
import app.ironlog.ui.format.Fmt
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PortionField { GRAMS, ENERGY, PROTEIN, CARBS, FAT }

data class PortionKey(val row: Int, val field: PortionField)

/** One estimated food, editable. Changing the weight scales the rest; changing another number only changes that one. */
data class PortionRow(
    val id: Int,
    val name: String,
    val confidence: Confidence,
    val text: Map<PortionField, String>,
    /** [base] holds the values of this weight, so scaling never drifts while typing. */
    val baseGrams: Double,
    val base: Nutrients,
) {
    fun grams(): Double = FoodUnits.parseQty(text[PortionField.GRAMS].orEmpty()) ?: 0.0

    fun values(): Nutrients = grams().let { if (it > 0) base * (it / baseGrams) else base }

    fun typed(f: PortionField, v: String, unit: EnergyUnit): PortionRow {
        val row = copy(text = text + (f to v))
        if (f == PortionField.GRAMS) return if (row.grams() > 0) row.copy(text = row.text + numbers(row.values(), unit)) else row
        val number = FoodUnits.parseQty(v) ?: 0.0
        val now = values()
        val next = when (f) {
            PortionField.ENERGY -> now.copy(kcal = if (unit == EnergyUnit.KCAL) number else number / FoodUnits.KJ_PER_KCAL)
            PortionField.PROTEIN -> now.copy(proteinG = number)
            PortionField.CARBS -> now.copy(carbsG = number)
            else -> now.copy(fatG = number)
        }
        return row.copy(base = next, baseGrams = grams().takeIf { it > 0 } ?: baseGrams)
    }

    companion object {
        private fun numbers(n: Nutrients, unit: EnergyUnit): Map<PortionField, String> = mapOf(
            PortionField.ENERGY to FoodUnits.energy(n.kcal, unit).toString(),
            PortionField.PROTEIN to tenth(n.proteinG),
            PortionField.CARBS to tenth(n.carbsG),
            PortionField.FAT to tenth(n.fatG),
        )

        private fun tenth(v: Double) = FoodUnits.qtyText(Math.round(v * 10) / 10.0)

        fun of(id: Int, i: EstimatedItem, unit: EnergyUnit): PortionRow {
            val n = Nutrients(i.kcal, i.proteinG, i.carbsG, i.fatG)
            val grams = Math.round(i.grams).coerceAtLeast(1).toDouble()
            return PortionRow(id, i.name, i.confidence, numbers(n, unit) + (PortionField.GRAMS to FoodUnits.qtyText(grams)), grams, n)
        }
    }
}

data class PhotoEstimateState(
    val photo: Bitmap? = null,
    val fromCamera: Boolean = false,
    /** Exactly what would be sent. */
    val jpeg: Jpeg? = null,
    val note: String = "",
    val keep: Boolean = false,
    val busy: String? = null,
    val error: String? = null,
    val rows: List<PortionRow>? = null,
)

/** A meal from a photo (MEAL-LOGGER-SPEC N12): pick a photo, see what's sent, adjust the answer, log it. */
@HiltViewModel
class PhotoEstimateViewModel @Inject constructor(
    private val photos: PhotoFiles,
    private val ai: PhotoAi,
    private val estimates: MealEstimates,
    private val messages: FoodMessages,
    settings: SettingsRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(PhotoEstimateState())
    val state: StateFlow<PhotoEstimateState> = _state.asStateFlow()
    val unit: StateFlow<EnergyUnit> =
        settings.settings.map { it.food.energyUnit }.stateIn(viewModelScope, SharingStarted.Eagerly, EnergyUnit.KCAL)
    private var job: Job? = null

    fun cameraUri(): Uri = photos.cameraUri()

    override fun onCleared() = photos.forgetCapture()

    fun picked(uri: Uri, fromCamera: Boolean) {
        job?.cancel()
        job = viewModelScope.launch {
            _state.update { PhotoEstimateState(note = it.note, busy = "Opening the photo…") }
            val photo = photos.load(uri, if (fromCamera) KEEP_LONG_SIDE else PhotoFiles.SEND_LONG_SIDE)
            photos.forgetCapture()
            val jpeg = photo?.let { withContext(Dispatchers.Default) { Jpeg(PhotoFiles.forSending(it)) } }
            val error = if (jpeg == null) "That photo couldn't be opened." else null
            _state.update { it.copy(photo = photo, fromCamera = fromCamera, jpeg = jpeg, busy = null, error = error) }
        }
    }

    fun note(v: String) = _state.update { it.copy(note = v.take(PhotoAi.MAX_NOTE)) }

    fun keep(on: Boolean) = _state.update { it.copy(keep = on) }

    fun send() {
        val s = _state.value
        val jpeg = s.jpeg ?: return
        if (s.busy != null) return
        job = viewModelScope.launch {
            _state.update { it.copy(busy = "Claude is looking at your meal…", error = null) }
            val answer = ai.meal(jpeg.bytes, s.note)
            _state.update {
                when (answer) {
                    is PhotoAnswer.Problem -> it.copy(busy = null, error = answer.message)
                    is PhotoAnswer.Ok ->
                        it.copy(busy = null, rows = answer.value.mapIndexed { i, item -> PortionRow.of(i, item, unit.value) })
                }
            }
        }
    }

    fun type(k: PortionKey, v: String) = row(k.row) { it.typed(k.field, v, unit.value) }

    fun rename(id: Int, v: String) = row(id) { it.copy(name = v) }

    fun remove(id: Int) = _state.update { s -> s.copy(rows = s.rows?.filter { it.id != id }) }

    private fun row(id: Int, f: (PortionRow) -> PortionRow) =
        _state.update { s -> s.copy(rows = s.rows?.map { if (it.id == id) f(it) else it }, error = null) }

    fun log(slotId: Long, date: LocalDate, onDone: () -> Unit) {
        val s = _state.value
        val rows = s.rows.orEmpty()
        if (s.busy != null || rows.isEmpty()) return
        if (rows.any { it.grams() <= 0 }) {
            _state.update { it.copy(error = "Every food needs a weight above 0. Remove the ones you didn't eat.") }
            return
        }
        _state.update { it.copy(busy = "Logging…") }
        viewModelScope.launch {
            val logged = estimates.log(date, slotId, rows.map { ConfirmedPortion(it.name, it.grams(), it.values()) })
            val lost = s.keep && s.fromCamera && s.photo != null && !photos.keep(s.photo)
            val text = "${Fmt.count(logged.logs.size, "food")} logged from the photo" + if (lost) ". The photo couldn't be saved." else ""
            messages.show(text, "Undo") { estimates.undo(logged) }
            onDone()
        }
    }

    private companion object {
        const val KEEP_LONG_SIDE = 3000
    }
}

@Composable
fun PhotoEstimateScreen(slotId: Long, date: LocalDate, onClose: () -> Unit, vm: PhotoEstimateViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val unit by vm.unit.collectAsStateWithLifecycle()
    val pad = rememberPad<PortionKey>()
    val source = rememberPhotoSource(vm::cameraUri, vm::picked)
    val back = guardedBack(dirty = s.rows != null, onBack = onClose)
    val rows = s.rows.orEmpty()
    Scaffold(
        topBar = { BackTopBar("Estimate from photo", back) },
        bottomBar = {
            DockedPad(
                pad,
                rows.flatMap { r -> PortionField.entries.map { PortionKey(r.id, it) } },
                { k -> rows.firstOrNull { it.id == k.row }?.text?.get(k.field).orEmpty() },
                vm::type,
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            s.jpeg?.let { SentPhoto(it, Modifier.heightIn(max = if (s.rows == null) 340.dp else 180.dp)) }
            when {
                s.rows != null -> Results(rows, unit, pad, vm)
                s.jpeg != null && s.busy == null -> Consent(s, vm)
                s.busy == null -> Text(
                    "Take the photo from above at an angle, with the whole plate in view. A fork or your hand next to it helps Claude " +
                        "judge the size. Nothing is sent before you confirm.",
                )
            }
            s.busy?.let { Busy(it) }
            s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (s.rows != null) {
                if (s.fromCamera) SwitchRow("Keep the photo in my gallery", s.keep, vm::keep, subtitle = "Otherwise it's deleted")
                BigButton(
                    "Log ${Fmt.count(rows.size, "food")}",
                    { vm.log(slotId, date, onClose) },
                    Modifier.fillMaxWidth(),
                    enabled = rows.isNotEmpty() && s.busy == null,
                )
            }
            if (s.busy == null) PhotoButtons(source, again = s.jpeg != null)
        }
    }
}

@Composable
private fun PhotoButtons(source: PhotoSource, again: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(source.take, Modifier.weight(1f).heightIn(min = 64.dp)) {
            Icon(Icons.Default.PhotoCamera, contentDescription = null)
            Text(if (again) " New photo" else " Take photo")
        }
        OutlinedButton(source.choose, Modifier.weight(1f).heightIn(min = 64.dp)) {
            Icon(Icons.Default.PhotoLibrary, contentDescription = null)
            Text(" Gallery")
        }
    }
    if (source.refused) CameraRefused()
}

/** N12.2: what's sent, and nothing goes out before "Send". */
@Composable
private fun Consent(s: PhotoEstimateState, vm: PhotoEstimateViewModel) {
    Text("Send this photo for estimation?", style = MaterialTheme.typography.titleMedium)
    Text(
        "Claude gets exactly this picture, without place, time or phone details, and your note if you type one. Nothing about you, " +
            "your targets or your diary. It costs about a cent on your API key.",
    )
    OutlinedTextField(
        s.note,
        vm::note,
        label = { Text("Note (optional)") },
        placeholder = { Text("Large portion, cooked in butter…") },
        modifier = Modifier.fillMaxWidth(),
    )
    BigButton("Send", vm::send, Modifier.fillMaxWidth())
}

@Composable
private fun Results(rows: List<PortionRow>, unit: EnergyUnit, pad: PadState<PortionKey>, vm: PhotoEstimateViewModel) {
    val total = rows.fold(Nutrients()) { acc, r -> acc + r.values() }
    Text("Claude's estimate", style = MaterialTheme.typography.titleMedium)
    Text("${FoodFmt.energy(total.kcal, unit)} · ${FoodFmt.macros(total)}", style = MaterialTheme.typography.titleSmall)
    Text(
        "Photos can't show oil, sugar or what's underneath, so check the weights. Changing a weight changes the rest with it.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    rows.forEach { r -> key(r.id) { PortionCard(r, unit, pad, vm) } }
    if (rows.isEmpty()) Text("You removed everything. Take a new photo, or go back and add the food by hand.")
}

@Composable
private fun PortionCard(r: PortionRow, unit: EnergyUnit, pad: PadState<PortionKey>, vm: PhotoEstimateViewModel) = Card {
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            WordField("Food", r.name, Modifier.weight(1f).onFocusChanged { if (it.isFocused) pad.close() }) { vm.rename(r.id, it) }
            IconButton(onClick = {
                pad.close()
                vm.remove(r.id)
            }) { Icon(Icons.Default.Close, contentDescription = "Remove ${r.name}") }
        }
        Text(
            r.confidence.label,
            style = MaterialTheme.typography.bodySmall,
            color = if (r.confidence == Confidence.LOW) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PortionNumber("Weight", r, PortionField.GRAMS, pad, Modifier.weight(1f))
            PortionNumber("Energy", r, PortionField.ENERGY, pad, Modifier.weight(1f), unit.label)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PortionNumber("Protein", r, PortionField.PROTEIN, pad, Modifier.weight(1f))
            PortionNumber("Carbs", r, PortionField.CARBS, pad, Modifier.weight(1f))
            PortionNumber("Fat", r, PortionField.FAT, pad, Modifier.weight(1f))
        }
    }
}

@Composable
private fun PortionNumber(
    label: String,
    r: PortionRow,
    f: PortionField,
    pad: PadState<PortionKey>,
    modifier: Modifier,
    unit: String = "g",
) = NumberField(label, PortionKey(r.id, f), r.text[f].orEmpty(), pad, modifier, unit)

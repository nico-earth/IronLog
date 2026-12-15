package app.ironlog.ui.importer

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import app.ironlog.data.backup.BackupArchive
import app.ironlog.data.importer.JefitImporter
import app.ironlog.data.importer.JefitNameRow
import app.ironlog.data.importer.JefitPreview
import app.ironlog.data.importer.JefitReport
import app.ironlog.domain.calc.jefit.JefitData
import app.ironlog.domain.calc.jefit.JefitEras
import app.ironlog.domain.calc.jefit.JefitHistory
import app.ironlog.domain.calc.jefit.JefitProposal
import app.ironlog.domain.calc.jefit.MatchHow
import app.ironlog.domain.calc.jefit.ZoneSpan
import app.ironlog.ui.format.Fmt
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class JefitStep { PICK, HISTORY, EXERCISES, CONFIRM, IMPORTING, DONE }

/** One Jefit name with its current choice; [label] is what it becomes ("Pec Deck", "New: Side Plank (like Plank)"). */
data class JefitRowUi(val row: JefitNameRow, val choice: JefitProposal, val label: String) {
    val creates: Boolean get() = choice is JefitProposal.Create
    val changed: Boolean get() = choice != row.proposal
}

data class JefitImportUiState(
    val step: JefitStep = JefitStep.PICK,
    val busy: Boolean = false,
    val error: String? = null,
    /** "18,708 exercise entries, 7 Aug 2014 to 7 Dec 2026 …" */
    val summary: String? = null,
    val eras: JefitEras? = null,
    val rows: List<JefitRowUi> = emptyList(),
    val preview: JefitPreview? = null,
    val progress: Float = 0f,
    val report: JefitReport? = null,
    val safetyBackup: String? = null,
    val logSaved: Boolean = false,
)

/** Jefit import wizard (SPEC S21): pick file → history → exercises → confirm → import → report. */
@HiltViewModel
class JefitImportViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val importer: JefitImporter,
    private val archive: BackupArchive,
) : ViewModel() {
    private val _state = MutableStateFlow(JefitImportUiState())
    val state: StateFlow<JefitImportUiState> = _state.asStateFlow()

    private var data: JefitData? = null
    private val names = mutableMapOf<Long, String>()

    fun pick(uri: Uri) = work {
        val d = importer.read(uri) ?: error("This file is not a Jefit export (it has no EXERCISE LOGS section).")
        if (d.logs.isEmpty()) error("This Jefit export has no logged exercises.")
        data = d
        val rows = importer.proposals(d)
        names += importer.names(rows.flatMap { listOfNotNull(it.proposal.existingId(), (it.proposal as? JefitProposal.Create)?.likeId) })
        val eras = JefitHistory.detect(d, ZoneId.systemDefault())
        val first = d.logs.minOf { it.date }
        val last = d.logs.maxOf { it.date }
        _state.update {
            it.copy(
                step = JefitStep.HISTORY,
                eras = eras,
                rows = rows.map { r -> ui(r, r.proposal) },
                summary = "${Fmt.count(d.logs.size, "exercise entry", "exercise entries")} from ${JefitText.date(first)} " +
                    "to ${JefitText.date(
                        last
                    )}, ${Fmt.count(d.body.size, "body entry", "body entries")}, ${Fmt.count(d.notes.size, "note")}.",
            )
        }
    }

    // History step

    fun setUnitSwitch(day: LocalDate?) = editEras { it.copy(units = it.units.copy(switchDay = day)) }

    fun setBodySwitch(day: LocalDate?) = editEras { it.copy(units = it.units.copy(bodySwitchDay = day)) }

    fun setZone(index: Int, zone: ZoneId) = editEras { e ->
        e.copy(
            zones = e.zones.mapIndexed { i, s ->
                if (i ==
                    index
                ) {
                    s.copy(zone = zone)
                } else {
                    s
                }
            }
        )
    }

    fun setZoneFrom(index: Int, day: LocalDate) = editEras { e ->
        e.copy(zones = e.zones.mapIndexed { i, s -> if (i == index) s.copy(from = day) else s }.sortedBy { it.from })
    }

    fun addZone() = editEras { e -> e.copy(zones = e.zones + ZoneSpan(LocalDate.now(), ZoneId.systemDefault())) }

    fun removeZone(index: Int) = editEras { e ->
        if (e.zones.size <=
            1
        ) {
            e
        } else {
            e.copy(
                zones = e.zones.filterIndexed { i, _ -> i != index }.mapIndexed { i, s ->
                    if (i ==
                        0
                    ) {
                        s.copy(from = LocalDate.MIN)
                    } else {
                        s
                    }
                }
            )
        }
    }

    private fun editEras(f: (JefitEras) -> JefitEras) = _state.update { s -> s.copy(eras = s.eras?.let(f)) }

    // Exercises step

    fun choose(key: String, exerciseId: Long) = viewModelScope.launch {
        if (exerciseId !in names) names += importer.names(listOf(exerciseId))
        setChoice(key, JefitProposal.Existing(exerciseId, MatchHow.USER))
    }

    /** New exercise named [name], modelled on the suggestion (its model, or the library exercise it pointed to). */
    fun createNew(key: String, name: String) {
        val row = _state.value.rows.firstOrNull { it.row.key == key } ?: return
        val base = row.row.proposal
        val choice = when (base) {
            is JefitProposal.Create -> base.copy(name = name.trim().ifEmpty { base.name })
            is JefitProposal.Existing -> JefitProposal.Create(name.trim().ifEmpty { row.row.jefitName }, likeId = base.exerciseId)
        }
        setChoice(key, choice)
    }

    fun resetChoice(key: String) {
        val row = _state.value.rows.firstOrNull { it.row.key == key } ?: return
        setChoice(key, row.row.proposal)
    }

    private fun setChoice(key: String, choice: JefitProposal) = _state.update { s ->
        s.copy(rows = s.rows.map { if (it.row.key == key) ui(it.row, choice) else it })
    }

    private fun ui(row: JefitNameRow, choice: JefitProposal) = JefitRowUi(row, choice, label(choice))

    private fun label(p: JefitProposal): String = when (p) {
        is JefitProposal.Existing -> names[p.exerciseId] ?: "Exercise #${p.exerciseId}"
        is JefitProposal.Create -> "New: ${p.name}" + (p.likeId?.let { id -> names[id]?.let { " (like $it)" } } ?: "")
    }

    // Navigation

    fun next() {
        when (_state.value.step) {
            JefitStep.HISTORY -> _state.update { it.copy(step = JefitStep.EXERCISES) }
            JefitStep.EXERCISES -> work {
                val p = importer.preview(data!!, _state.value.eras!!, choices())
                _state.update { it.copy(step = JefitStep.CONFIRM, preview = p) }
            }
            else -> Unit
        }
    }

    /** false when the screen should close. */
    fun back(): Boolean {
        val prev = when (_state.value.step) {
            JefitStep.HISTORY -> JefitStep.PICK
            JefitStep.EXERCISES -> JefitStep.HISTORY
            JefitStep.CONFIRM -> JefitStep.EXERCISES
            JefitStep.IMPORTING -> return true
            JefitStep.PICK, JefitStep.DONE -> return false
        }
        _state.update { it.copy(step = prev, error = null) }
        return true
    }

    fun import() {
        val d = data ?: return
        val eras = _state.value.eras ?: return
        _state.update { it.copy(step = JefitStep.IMPORTING, progress = 0f, error = null) }
        viewModelScope.launch {
            try {
                val safety = archive.writeSafetyCopy("pre-jefit-import")
                val report = importer.import(d, eras, choices()) { done, total ->
                    _state.update { it.copy(progress = if (total == 0) 1f else done.toFloat() / total) }
                }
                _state.update { it.copy(step = JefitStep.DONE, report = report, safetyBackup = safety.name) }
            } catch (e: Exception) {
                _state.update { it.copy(step = JefitStep.CONFIRM, error = "Import failed, nothing was changed: ${e.message}") }
            }
        }
    }

    fun saveLog(uri: Uri) = work {
        val text = _state.value.report?.toText() ?: return@work
        withContext(Dispatchers.IO) {
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } ?: error("Can't write to that file")
        }
        _state.update { it.copy(logSaved = true) }
    }

    private fun choices(): Map<String, JefitProposal> = _state.value.rows.associate { it.row.key to it.choice }

    private fun work(block: suspend () -> Unit) {
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                block()
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: e.toString()) }
            }
            _state.update { it.copy(busy = false) }
        }
    }

    private fun JefitProposal.existingId(): Long? = (this as? JefitProposal.Existing)?.exerciseId
}

package app.ironlog.ui.body

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.repo.BodyRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.BodyFat
import app.ironlog.domain.calc.FatEquation
import app.ironlog.domain.calc.SkinfoldMethod
import app.ironlog.domain.calc.SkinfoldSite
import app.ironlog.domain.calc.Skinfolds
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.BodyFatMethod
import app.ironlog.domain.model.BodyMetricType
import app.ironlog.domain.model.FormulaSex
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.SectionHeader
import app.ironlog.ui.food.DockedPad
import app.ironlog.ui.food.NumberField
import app.ironlog.ui.food.PadState
import app.ironlog.ui.food.guardedBack
import app.ironlog.ui.food.rememberPad
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A number on the caliper page: the birth year (no site) or a skinfold. */
data class CaliperField(val site: SkinfoldSite? = null)

data class CaliperUiState(
    val method: SkinfoldMethod = SkinfoldMethod.JP3,
    /** Null until chosen once: the equations differ and the app doesn't guess. */
    val equation: FatEquation? = null,
    val birthYear: String = "",
    val mm: Map<SkinfoldSite, String> = emptyMap(),
    val last: Skinfolds? = null,
    val lastPercent: Double? = null,
    val year: Int = 0,
    val saving: Boolean = false,
    val loaded: Boolean = false,
) {
    val age: Int? get() = birthYear.toIntOrNull()?.let { year - it }?.takeIf { it in BodyFat.AGES }
    val sites: List<SkinfoldSite> get() = equation?.let { method.sites(it) }.orEmpty()
    val complete: Boolean get() = sites.isNotEmpty() && sites.all { mm[it]?.toDoubleOrNull() != null }
    val skinfolds: Skinfolds? get() {
        val eq = equation ?: return null
        val years = age ?: return null
        return if (complete) Skinfolds(method, eq, years, sites.associateWith { mm.getValue(it).toDouble() }) else null
    }
    val percent: Double? get() = skinfolds?.let { BodyFat.percent(it) }
}

/** Skinfold calipers (F10.3): type the folds, get body fat. Method and equation are remembered from the last entry. */
@HiltViewModel
class CaliperViewModel @Inject constructor(
    private val body: BodyRepository,
    private val settings: SettingsRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(CaliperUiState())
    val state: StateFlow<CaliperUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val profile = settings.current().food.profile
            val entries = body.all.first().filter { it.type == BodyMetricType.BODY_FAT_PCT && it.method == BodyFatMethod.CALIPERS }
            // Imported readings have no skinfolds: look past them for the last sites measured here.
            val last = entries.firstNotNullOfOrNull { Skinfolds.decode(it.details) }
            _state.value = CaliperUiState(
                method = last?.method ?: SkinfoldMethod.JP3,
                equation = last?.equation ?: when (profile.sex) {
                    FormulaSex.MALE -> FatEquation.MEN
                    FormulaSex.FEMALE -> FatEquation.WOMEN
                    FormulaSex.UNSPECIFIED -> null
                },
                birthYear = profile.birthYear?.toString().orEmpty(),
                last = last,
                lastPercent = entries.firstOrNull()?.value,
                year = body.today().year,
                loaded = true,
            )
        }
    }

    fun method(m: SkinfoldMethod) = _state.update { it.copy(method = m) }

    fun equation(e: FatEquation) = _state.update { it.copy(equation = e) }

    fun type(f: CaliperField, v: String) = _state.update {
        if (f.site == null) it.copy(birthYear = v) else it.copy(mm = it.mm + (f.site to v))
    }

    fun save(onDone: () -> Unit) {
        val s = _state.value
        val folds = s.skinfolds ?: return
        val percent = s.percent ?: return
        if (s.saving) return
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            body.add(BodyMetricType.BODY_FAT_PCT, percent, method = BodyFatMethod.CALIPERS, details = folds.encode())
            // Shared with the nutrition targets, so it's only ever asked once.
            settings.updateFood { f -> f.copy(profile = f.profile.copy(birthYear = s.birthYear.toIntOrNull())) }
            onDone()
        }
    }
}

@Composable
fun CaliperScreen(onBack: () -> Unit, vm: CaliperViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val pad = rememberPad<CaliperField>()
    val leave = guardedBack(!s.saving && s.mm.values.any { it.isNotEmpty() }, onBack)
    Scaffold(
        topBar = { BackTopBar("Skinfold calipers", leave) },
        bottomBar = {
            DockedPad(
                pad,
                order = s.sites.map { CaliperField(it) },
                value = { f -> if (f.site == null) s.birthYear else s.mm[f.site].orEmpty() },
                onValue = vm::type,
                decimal = { it.site != null },
            )
        },
    ) { padding ->
        if (!s.loaded) return@Scaffold
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            SectionHeader("Method")
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SkinfoldMethod.entries.forEach { m ->
                    FilterChip(m == s.method, {
                        pad.close()
                        vm.method(m)
                    }, { Text(m.label) }, Modifier.heightIn(min = 48.dp))
                }
            }
            Hint(s.method.source)
            SectionHeader("Formula")
            Row(
                Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FatEquation.entries.forEach { e ->
                    FilterChip(e == s.equation, {
                        pad.close()
                        vm.equation(e)
                    }, { Text(e.label) }, Modifier.heightIn(min = 48.dp))
                }
                NumberField("Birth year", CaliperField(), s.birthYear, pad, Modifier.weight(1f))
            }
            if (s.equation == null) {
                Hint("Choose which formula to use: the sites and the numbers differ. It's remembered.")
            } else {
                Folds(s, pad)
                Result(s)
                BigButton(
                    "Save",
                    onClick = { vm.save(onBack) },
                    enabled = s.percent != null && !s.saving,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }
        }
    }
}

@Composable
private fun Folds(s: CaliperUiState, pad: PadState<CaliperField>) {
    SectionHeader("Skinfolds, in mm")
    Hint("Right side of the body, standing. Measure each spot two or three times and type the average.")
    s.sites.forEach { site ->
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NumberField(site.label, CaliperField(site), s.mm[site].orEmpty(), pad, Modifier.weight(1f), "mm")
            Column(Modifier.weight(HOW_TO_WEIGHT)) {
                Text(site.howTo, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                s.last?.mm?.get(site)?.let {
                    Text("Last time: ${Units.formatNumber(it)} mm", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun Result(s: CaliperUiState) {
    val percent = s.percent
    val folds = s.skinfolds
    Card(Modifier.fillMaxWidth().padding(16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (percent == null || folds == null) {
                Text(
                    when {
                        s.age == null -> "Type your birth year: age is part of the formula."
                        !s.complete -> "Fill in the ${s.sites.size} skinfolds to get your body fat."
                        else -> "Those numbers give no believable result. Check the skinfolds (in mm) and the birth year."
                    },
                )
            } else {
                Text("${Units.formatDecimals(percent, 1)} % body fat", style = MaterialTheme.typography.headlineMedium)
                Text("Sum of the skinfolds: ${Units.formatDecimals(folds.sumMm, 1)} mm", style = MaterialTheme.typography.bodyMedium)
                val last = s.last?.takeIf { it.method == s.method && it.equation == s.equation }
                if (last != null && s.lastPercent != null) {
                    Text(
                        "Last time: ${Units.formatDecimals(s.lastPercent, 1)} %, ${Units.formatDecimals(last.sumMm, 1)} mm",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) = Text(
    text,
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
)

private const val HOW_TO_WEIGHT = 1.6f

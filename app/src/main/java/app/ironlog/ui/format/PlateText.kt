package app.ironlog.ui.format

import app.ironlog.data.db.BarEntity
import app.ironlog.data.db.PlateEntity
import app.ironlog.data.repo.PlateRepository
import app.ironlog.domain.calc.PlateLoad
import app.ironlog.domain.calc.PlateResult
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.WeightUnit

/** Human text for plate calculator results (keypad inline + calculator screen). */
object PlateText {
    fun perSide(load: PlateLoad): String =
        if (load.perSide.isEmpty()) "empty bar" else load.perSide.joinToString(" + ") { Units.formatNumber(it) }

    fun describe(result: PlateResult, unit: WeightUnit): String {
        result.exact?.let { return "Per side: ${perSide(it)}" }
        val lower = result.lower?.let { "${Units.formatNumber(it.total)} ${unit.label} (${perSide(it)})" }
        val higher = result.higher?.let { "${Units.formatNumber(it.total)} ${unit.label} (${perSide(it)})" }
        return listOfNotNull(lower?.let { "↓ $it" }, higher?.let { "↑ $it" }).joinToString("   ").ifEmpty { "Below the bar weight" }
    }

    /** Default bar of [unit], else the first bar of that unit. */
    fun barFor(bars: List<BarEntity>, unit: WeightUnit): BarEntity? =
        bars.firstOrNull { it.nominalUnit == unit && it.isDefault } ?: bars.firstOrNull { it.nominalUnit == unit }

    /** Inline keypad text for a weight typed in [unit], or null when there is no bar in that unit. */
    fun inline(displayWeight: Double?, bars: List<BarEntity>, plates: List<PlateEntity>, unit: WeightUnit): String? {
        if (displayWeight == null || displayWeight <= 0) return null
        val bar = barFor(bars, unit) ?: return null
        return describe(PlateRepository.calculate(displayWeight, bar, plates, unit), unit)
    }
}

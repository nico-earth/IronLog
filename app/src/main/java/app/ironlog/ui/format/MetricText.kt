package app.ironlog.ui.format

import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.AppSettings
import app.ironlog.domain.model.BodyMetricType
import app.ironlog.domain.model.MetricKind

/** Body metric values (F10) between canonical storage (kg, m, %) and the display unit (body weight: [AppSettings.unitBodyWeight]). */
object MetricText {
    fun unitLabel(type: BodyMetricType, s: AppSettings): String = when (type.kind) {
        MetricKind.WEIGHT -> s.unitBodyWeight.label
        MetricKind.PERCENT -> "%"
        MetricKind.LENGTH -> Units.lengthLabel(s.unitDistance)
    }

    fun toDisplay(type: BodyMetricType, canonical: Double, s: AppSettings): Double = when (type.kind) {
        MetricKind.WEIGHT -> Units.fromKg(canonical, s.unitBodyWeight)
        MetricKind.PERCENT -> canonical
        MetricKind.LENGTH -> Units.fromLengthMeters(canonical, s.unitDistance)
    }

    fun fromDisplay(type: BodyMetricType, display: Double, s: AppSettings): Double = when (type.kind) {
        MetricKind.WEIGHT -> Units.toKg(display, s.unitBodyWeight)
        MetricKind.PERCENT -> display
        MetricKind.LENGTH -> Units.toLengthMeters(display, s.unitDistance)
    }

    /** "81.5 kg", "18.2 %", "86 cm". */
    fun format(type: BodyMetricType, canonical: Double, s: AppSettings): String =
        "${Units.formatDecimals(toDisplay(type, canonical, s), Units.DISPLAY_DECIMALS)} ${unitLabel(type, s)}"
}

package app.ironlog.domain.calc

import app.ironlog.domain.model.DistanceUnit
import app.ironlog.domain.model.Equipment
import app.ironlog.domain.model.WeightUnit
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Unit conversion (SPEC §4, NFR-6). Storage is canonical (kg, meters, seconds); conversion happens only at
 * the UI edge. We store what the user typed converted at full precision and round only for display, so
 * 225 lb -> kg -> lb shows exactly 225 again.
 */
object Units {
    const val KG_PER_LB = 0.45359237
    const val METERS_PER_MILE = 1609.344
    const val METERS_PER_KM = 1000.0

    fun toKg(value: Double, unit: WeightUnit): Double = when (unit) {
        WeightUnit.KG -> value
        WeightUnit.LB -> value * KG_PER_LB
    }

    fun fromKg(kg: Double, unit: WeightUnit): Double = when (unit) {
        WeightUnit.KG -> kg
        WeightUnit.LB -> kg / KG_PER_LB
    }

    fun toMeters(value: Double, unit: DistanceUnit): Double = when (unit) {
        DistanceUnit.KM -> value * METERS_PER_KM
        DistanceUnit.MI -> value * METERS_PER_MILE
    }

    fun fromMeters(meters: Double, unit: DistanceUnit): Double = when (unit) {
        DistanceUnit.KM -> meters / METERS_PER_KM
        DistanceUnit.MI -> meters / METERS_PER_MILE
    }

    /** Display value rounded to 2 decimals (kills float noise like 225.00000000000003). */
    fun displayWeight(kg: Double, unit: WeightUnit): Double = round2(fromKg(kg, unit))

    fun round2(v: Double): Double = BigDecimal(v).setScale(2, RoundingMode.HALF_UP).toDouble()

    /** "225", "102.5", "1.25": up to 2 decimals, no trailing zeros. For plates, increments, RPE. */
    fun formatNumber(v: Double): String = formatDecimals(v, 2)

    /** Logged weights and distances show at most 1 decimal: 225 lb → "102.1" kg. */
    const val DISPLAY_DECIMALS = 1

    /** [v] rounded half-up to [decimals] places, no trailing zeros ("225", "102.1"). */
    fun formatDecimals(v: Double, decimals: Int): String {
        // Round to 2 places first to kill float noise (2.4999999 → 2.5), then to the requested precision.
        val r = BigDecimal(round2(v)).setScale(decimals, RoundingMode.HALF_UP)
        if (abs(r.toDouble() - r.toDouble().roundToLong()) < 1e-9) return r.toDouble().roundToLong().toString()
        return r.stripTrailingZeros().toPlainString()
    }

    fun formatWeight(kg: Double?, unit: WeightUnit, withUnit: Boolean = false): String {
        if (kg == null) return ""
        val s = formatDecimals(fromKg(kg, unit), DISPLAY_DECIMALS)
        return if (withUnit) "$s ${unit.label}" else s
    }

    fun formatDistance(meters: Double?, unit: DistanceUnit, withUnit: Boolean = false): String {
        if (meters == null) return ""
        val s = formatDecimals(fromMeters(meters, unit), DISPLAY_DECIMALS)
        return if (withUnit) "$s ${unit.label}" else s
    }

    /** Body measurements (F10): cm when distances are km, inches when miles. */
    fun lengthLabel(unit: DistanceUnit): String = if (unit == DistanceUnit.KM) "cm" else "in"

    fun fromLengthMeters(meters: Double, unit: DistanceUnit): Double = if (unit ==
        DistanceUnit.KM
    ) {
        meters * CM_PER_M
    } else {
        meters / METERS_PER_INCH
    }

    fun toLengthMeters(value: Double, unit: DistanceUnit): Double = if (unit ==
        DistanceUnit.KM
    ) {
        value / CM_PER_M
    } else {
        value * METERS_PER_INCH
    }

    fun formatLength(meters: Double, unit: DistanceUnit): String = formatDecimals(fromLengthMeters(meters, unit), DISPLAY_DECIMALS)

    private const val CM_PER_M = 100.0
    private const val METERS_PER_INCH = 0.0254

    /** Default ± step in the display unit, per equipment (SPEC §5.5: barbell 5 lb / 2.5 kg, dumbbells 5 lb / 2 kg). */
    fun defaultIncrement(equipment: Equipment, unit: WeightUnit): Double = when (unit) {
        WeightUnit.LB -> 5.0
        WeightUnit.KG -> when (equipment) {
            Equipment.DUMBBELL -> 2.0
            Equipment.KETTLEBELL -> 4.0
            else -> 2.5
        }
    }

    /** The exercise's own increment (stored kg) in display unit, else the default for its equipment. */
    fun increment(weightIncrementKg: Double?, equipment: Equipment, unit: WeightUnit): Double =
        weightIncrementKg?.let { displayWeight(it, unit) } ?: defaultIncrement(equipment, unit)

    /** Split length for the distance unit: 1 km or 1 mile (F7.10). */
    fun splitMeters(unit: DistanceUnit): Double = if (unit == DistanceUnit.KM) METERS_PER_KM else METERS_PER_MILE

    /** "5:32 /km" or "8:54 /mi"; "–:–" when there's no pace yet. Seconds are rounded, 60 carries into minutes. */
    fun formatPace(secPerKm: Double?, unit: DistanceUnit, withUnit: Boolean = true): String {
        val text = if (secPerKm == null || secPerKm.isNaN() || secPerKm.isInfinite() || secPerKm > MAX_PACE_SEC) {
            "–:–"
        } else {
            formatDuration((secPerKm * splitMeters(unit) / METERS_PER_KM).roundToLong())
        }
        return if (withUnit) "$text /${unit.label}" else text
    }

    /** "24.3 km/h" or "15.1 mph". */
    fun formatSpeed(kmh: Double?, unit: DistanceUnit): String {
        if (kmh == null) return "–"
        val v = if (unit == DistanceUnit.KM) kmh else kmh * METERS_PER_KM / METERS_PER_MILE
        return "${formatDecimals(v, DISPLAY_DECIMALS)} ${if (unit == DistanceUnit.KM) "km/h" else "mph"}"
    }

    /** Slower than 1 hour per km is shown as no pace (standing still). */
    private const val MAX_PACE_SEC = 3600.0

    fun formatDuration(totalSec: Long): String {
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}

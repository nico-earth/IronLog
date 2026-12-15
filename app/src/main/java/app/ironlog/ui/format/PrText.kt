package app.ironlog.ui.format

import app.ironlog.domain.calc.PrHit
import app.ironlog.domain.calc.PrKind
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.WeightUnit

/** Human text for a PR (finish summary, Progress tab). */
object PrText {
    fun value(hit: PrHit, unit: WeightUnit): String {
        // "225 lb × 8", or "12 reps" for bodyweight sets
        val set = hit.reps?.let { reps ->
            val w = hit.weightKg?.takeIf { it > 0 }?.let { Units.formatWeight(it, unit, withUnit = true) }
            if (w == null) "$reps reps" else "$w × $reps"
        }
        return when (hit.kind) {
            PrKind.HEAVIEST_WEIGHT, PrKind.REP_PR -> set.orEmpty()
            PrKind.BEST_E1RM -> Units.formatWeight(hit.value, unit, withUnit = true) + set?.let { " ($it)" }.orEmpty()
            PrKind.BEST_SET_VOLUME -> Fmt.volume(hit.value, unit) + set?.let { " ($it)" }.orEmpty()
            PrKind.BEST_SESSION_VOLUME -> Fmt.volume(hit.value, unit)
        }
    }

    fun line(hit: PrHit, unit: WeightUnit): String = "${hit.kind.label} · ${value(hit, unit)}"

    /** Toast text when a set beats a record (F4.12). */
    fun toast(exerciseName: String, kinds: List<PrKind>): String =
        "🎉 New PR · $exerciseName: " + kinds.joinToString(", ") { it.label.lowercase() }
}

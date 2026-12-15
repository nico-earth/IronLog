package app.ironlog.domain.calc

import app.ironlog.domain.model.ActivityType
import app.ironlog.domain.model.FormulaSex
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the body burns at rest, in kcal per day. */
object RestingEnergy {
    /** Mifflin-St Jeor: the constant for the sex, the average of both when unspecified. */
    fun sexConstant(sex: FormulaSex): Int = when (sex) {
        FormulaSex.MALE -> 5
        FormulaSex.FEMALE -> -161
        FormulaSex.UNSPECIFIED -> -78
    }

    fun mifflin(weightKg: Double, heightCm: Double, age: Int, sex: FormulaSex): Double =
        10 * weightKg + 6.25 * heightCm - 5 * age + sexConstant(sex)

    /** Katch-McArdle, from lean mass. */
    fun katch(weightKg: Double, bodyFatPct: Double): Double = 370 + 21.6 * weightKg * (1 - bodyFatPct / 100)
}

/** The person on the day of a session. */
data class BodyOnDay(
    val weightKg: Double,
    val sex: FormulaSex = FormulaSex.UNSPECIFIED,
    val age: Int? = null,
    val heightCm: Double? = null,
    val bodyFatPct: Double? = null,
) {
    val restingPerHour: Double
        get() = when {
            bodyFatPct != null -> RestingEnergy.katch(weightKg, bodyFatPct) / HOURS
            heightCm != null && age != null -> RestingEnergy.mifflin(weightKg, heightCm, age, sex) / HOURS
            else -> weightKg
        }

    private companion object {
        const val HOURS = 24
    }
}

/** Weigh-ins and body fat readings over time, with the profile: gives the [BodyOnDay] of any date. */
class BodyTimeline(
    private val weightsKg: List<Pair<LocalDate, Double>>,
    private val fatPct: List<Pair<LocalDate, Double>>,
    private val sex: FormulaSex,
    private val birthYear: Int?,
    private val heightCm: Double?,
) {
    /** Null without any weight. [weightKg] = the one saved with the session, if there is one. */
    fun on(date: LocalDate, weightKg: Double? = null): BodyOnDay? {
        val kg = weightKg ?: weightsKg.nearest(date)?.second ?: return null
        val fat = fatPct.nearest(date)?.takeIf { abs(ChronoUnit.DAYS.between(it.first, date)) <= FAT_DAYS }?.second
        return BodyOnDay(kg, sex, birthYear?.let { date.year - it }?.takeIf { it in AGES }, heightCm, fat?.takeIf { it in FAT })
    }

    private fun List<Pair<LocalDate, Double>>.nearest(date: LocalDate) = minByOrNull { abs(ChronoUnit.DAYS.between(it.first, date)) }

    private companion object {
        /** An older body fat reading says little about today. */
        const val FAT_DAYS = 183L
        val AGES = 10..110
        val FAT = 2.0..60.0
    }
}

/** A stretch of cardio: one treadmill, elliptical, … entry. [typedKcal] is what the machine showed (with resting energy). */
data class CardioPart(
    val name: String,
    val durationSec: Int? = null,
    val distanceM: Double? = null,
    val inclinePct: Double? = null,
    val typedKcal: Int? = null,
) {
    companion object {
        private const val MAX_SEC = 5 * 3600

        /** Some Jefit entries hold 45 minutes as 45 hours: nobody is on a machine for over 5 hours. */
        fun plausibleSec(sec: Int?): Int? = sec?.let { if (it > MAX_SEC) it / 60 else it }
    }
}

/** A gym or manual cardio session. [sets] = completed sets that are not in [cardio]. */
data class TrainingLoad(val elapsedSec: Long, val sets: Int, val effort: Int? = null, val cardio: List<CardioPart> = emptyList())

/** An estimate with its reasons, in words. [kcal] is active energy: on top of resting. */
data class BurnEstimate(val kcal: Int, val why: List<String>)

/**
 * Calories burnt by a session. Always **active** calories, without what the body burns at rest anyway,
 * because the Food tab's target already holds that part.
 * - On foot: ACSM's walking and running equations, as kcal per kg per km plus climb.
 * - Everything else: MET (Compendium of Physical Activities) minus 1, times the person's own resting energy.
 * - Lifting: MET from the pace in sets per hour. The slope fits the calories Adidas Training gave for 800 real workouts.
 */
object CaloriesBurned {
    private const val SEC_PER_HOUR = 3600.0
    private const val M_PER_KM = 1000.0
    private const val WALK_KCAL_KG_KM = 0.5
    private const val RUN_KCAL_KG_KM = 1.0
    private const val WALK_KCAL_KG_CLIMB = 0.009
    private const val RUN_KCAL_KG_CLIMB = 0.0045
    private const val WALK_KMH = 5.0
    private const val RUN_KMH = 7.0

    /** Uneven ground costs more than a road. */
    private const val TRAIL = 1.2

    private const val LIFT_MET = 3.5
    private const val LIFT_MET_MAX = 6.0
    private const val LIFT_EASY_SETS_H = 25
    private const val LIFT_MET_PER_SET_H = 0.03
    private const val HARD_EFFORT = 8
    private const val HARD_MET = 0.5

    /** Longer than this per set means the workout was left open, not that it was long. */
    private const val MAX_SEC_PER_SET = 480L

    /** Faster than this per set means the sets were typed in afterwards. */
    private const val MIN_SEC_PER_SET = 10L
    private const val TYPICAL_SEC_PER_SET = 120L

    /** Average speed (km/h) → MET. */
    private val RIDE = listOf(8.0 to 3.5, 12.0 to 4.0, 17.5 to 6.8, 21.0 to 8.0, 24.0 to 10.0, 28.0 to 12.0, 33.0 to 15.8)

    fun activity(type: ActivityType, distanceM: Double, movingSec: Long, climbM: Double?, body: BodyOnDay): BurnEstimate {
        val hours = movingSec / SEC_PER_HOUR
        val kmh = if (hours > 0) distanceM / M_PER_KM / hours else null
        if (type == ActivityType.RIDE) {
            val met = rideMet(kmh ?: 0.0)
            return BurnEstimate(
                mets(met, hours, body).roundToInt(),
                listOf("${type.label}: ${time(hours)} at ${n(kmh ?: 0.0)} km/h, ${n(met)} × resting energy") + person(body),
            )
        }
        val trail = if (type == ActivityType.HIKE) TRAIL else 1.0
        val kcal = onFoot(distanceM, kmh, type == ActivityType.RUN, climbM ?: 0.0, body.weightKg) * trail
        val climb = climbM?.takeIf { it >= 1 }?.let { ", ${it.roundToInt()} m up" }.orEmpty()
        val speed = kmh?.let { " at ${n(it)} km/h" }.orEmpty()
        return BurnEstimate(
            kcal.roundToInt(),
            listOfNotNull(
                "${type.label}: ${n(distanceM / M_PER_KM)} km$speed$climb",
                "Body weight: ${n(body.weightKg)} kg",
                "On foot, distance and weight decide. Age, sex and body fat hardly matter.",
            ),
        )
    }

    /** Null when there is nothing to go by (no sets, no cardio). */
    fun training(t: TrainingLoad, body: BodyOnDay): BurnEstimate? {
        val cardio = t.cardio.mapNotNull { part(it, body) }
        val cardioSec = t.cardio.sumOf { (it.durationSec ?: 0).toLong() }
        val lift = if (t.sets > 0) lift(t, (t.elapsedSec - cardioSec).coerceAtLeast(0), body) else null
        val parts = listOfNotNull(lift) + cardio
        if (parts.isEmpty()) return null
        return BurnEstimate(parts.sumOf { it.first }.roundToInt(), parts.map { it.second } + person(body))
    }

    private fun lift(t: TrainingLoad, openSec: Long, body: BodyOnDay): Pair<Double, String> {
        val capped = openSec > t.sets * MAX_SEC_PER_SET
        val guessed = openSec < t.sets * MIN_SEC_PER_SET
        val sec = when {
            capped -> t.sets * MAX_SEC_PER_SET
            guessed -> t.sets * TYPICAL_SEC_PER_SET
            else -> openSec
        }
        val hours = sec / SEC_PER_HOUR
        val perHour = t.sets / hours
        val hard = (t.effort ?: 0) >= HARD_EFFORT
        val met = (LIFT_MET + (perHour - LIFT_EASY_SETS_H).coerceAtLeast(0.0) * LIFT_MET_PER_SET_H).coerceAtMost(LIFT_MET_MAX) +
            if (hard) HARD_MET else 0.0
        val note = when {
            capped -> " (it was open longer, but with few sets)"
            guessed -> " (assumed from the number of sets)"
            else -> ""
        }
        return mets(met, hours, body) to "Lifting: ${time(hours)}$note, ${perHour.roundToInt()} sets per hour" +
            "${if (hard) ", hard effort" else ""}, ${n(met)} × resting energy"
    }

    /** kcal and the reason. Null when the entry has no time, distance or calories. */
    private fun part(p: CardioPart, body: BodyOnDay): Pair<Double, String>? {
        val hours = (p.durationSec ?: 0) / SEC_PER_HOUR
        val dist = p.distanceM?.takeIf { it > 0 }
        p.typedKcal?.takeIf { it > 0 }?.let { typed ->
            val rest = body.restingPerHour * hours
            return (typed - rest).coerceAtLeast(0.0) to "${p.name}: $typed kcal logged, minus ${rest.roundToInt()} of resting energy"
        }
        val kind = HealthMapping.cardioExercise(p.name)
        val walk = "walk" in p.name.lowercase()
        val onFoot = kind == HealthExercise.RUNNING_TREADMILL || kind == HealthExercise.RUNNING || kind == HealthExercise.WALKING
        return when {
            onFoot && dist != null -> {
                val kmh = if (hours > 0) dist / M_PER_KM / hours else null
                val climb = dist * (p.inclinePct ?: 0.0) / 100
                onFoot(dist, kmh, !walk, climb, body.weightKg) to
                    "${p.name}: ${n(dist / M_PER_KM)} km" + kmh?.let { " at ${n(it)} km/h" }.orEmpty() +
                    p.inclinePct?.takeIf { it > 0 }?.let { ", ${n(it)} % incline" }.orEmpty()
            }
            hours > 0 -> {
                val met = met(kind, p.name.lowercase())
                mets(met, hours, body) to "${p.name}: ${time(hours)}, ${n(met)} × resting energy"
            }
            else -> null
        }
    }

    /** Between a walk and a run the cost per km goes up gradually: an "easy run" is often part walking. */
    private fun onFoot(distanceM: Double, kmh: Double?, run: Boolean, climbM: Double, kg: Double): Double {
        val share = if (kmh == null) (if (run) 1.0 else 0.0) else ((kmh - WALK_KMH) / (RUN_KMH - WALK_KMH)).coerceIn(0.0, 1.0)
        fun mix(walk: Double, run: Double) = walk + (run - walk) * share
        return kg * (mix(WALK_KCAL_KG_KM, RUN_KCAL_KG_KM) * distanceM / M_PER_KM + mix(WALK_KCAL_KG_CLIMB, RUN_KCAL_KG_CLIMB) * climbM)
    }

    private fun mets(met: Double, hours: Double, body: BodyOnDay) = (met - 1).coerceAtLeast(0.0) * body.restingPerHour * hours

    private fun rideMet(kmh: Double): Double {
        val hi = RIDE.indexOfFirst { it.first >= kmh }
        if (hi == 0) return RIDE.first().second
        if (hi < 0) return RIDE.last().second
        val (x0, y0) = RIDE[hi - 1]
        val (x1, y1) = RIDE[hi]
        return y0 + (y1 - y0) * (kmh - x0) / (x1 - x0)
    }

    private fun met(kind: HealthExercise, name: String): Double = when {
        "rope" in name -> 11.0
        "box" in name -> 5.5
        "sprint" in name || "burpee" in name || "jack" in name -> 8.0
        "walk" in name -> 3.5
        else -> when (kind) {
            HealthExercise.RUNNING -> 8.0
            HealthExercise.RUNNING_TREADMILL, HealthExercise.SWIMMING_POOL -> 6.0
            HealthExercise.BIKING_STATIONARY, HealthExercise.ROWING_MACHINE -> 7.0
            HealthExercise.STAIR_CLIMBING_MACHINE -> 9.0
            else -> 5.0
        }
    }

    private fun person(b: BodyOnDay): String {
        val from = when {
            b.bodyFatPct != null -> "${n(b.weightKg)} kg and ${n(b.bodyFatPct)} % body fat"
            b.heightCm != null && b.age != null -> "${n(b.weightKg)} kg, ${n(b.heightCm)} cm and ${b.age} years"
            else -> "${n(b.weightKg)} kg"
        }
        return "Resting energy: ${b.restingPerHour.roundToInt()} kcal per hour, from $from"
    }

    private fun time(hours: Double): String {
        val min = (hours * 60).roundToInt()
        return if (min < 60) "$min min" else "${min / 60} h ${min % 60} min"
    }

    private fun n(v: Double) = Units.formatDecimals(v, 1)
}

package app.ironlog.domain.calc

import kotlin.math.log10
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Where a skinfold is pinched. [howTo] follows the usual (ACSM) descriptions, on the right side of the body.
 * The names are stored: never rename them.
 */
enum class SkinfoldSite(val label: String, val howTo: String) {
    CHEST("Chest", "Diagonal fold, halfway between the armpit crease and the nipple (women: a third of the way)"),
    ABDOMEN("Abdomen", "Vertical fold, 2 cm to the right of the navel"),
    THIGH("Thigh", "Vertical fold, front of the thigh, halfway between hip and kneecap"),
    TRICEPS("Triceps", "Vertical fold, back of the arm, halfway between shoulder and elbow"),
    SUPRAILIAC("Hip bone", "Diagonal fold, just above the top of the hip bone, toward the front"),
    SUBSCAPULAR("Shoulder blade", "Diagonal fold, just below the lower tip of the shoulder blade"),
    MIDAXILLARY("Side of chest", "Vertical fold, straight below the armpit, level with the bottom of the breastbone"),
    BICEPS("Biceps", "Vertical fold, front of the arm, halfway between shoulder and elbow"),
}

/** The published equations exist for men and for women only. */
enum class FatEquation(val label: String) { MEN("Men"), WOMEN("Women") }

/** Skinfold protocols. The names are stored: never rename them. */
enum class SkinfoldMethod(val label: String, val source: String) {
    JP3("3 sites", "Jackson & Pollock, 3 sites"),
    DW4("4 sites", "Durnin & Womersley, 4 sites"),
    JP7("7 sites", "Jackson & Pollock, 7 sites"),
    ;

    fun sites(eq: FatEquation): List<SkinfoldSite> = when (this) {
        JP3 -> if (eq == FatEquation.MEN) {
            listOf(SkinfoldSite.CHEST, SkinfoldSite.ABDOMEN, SkinfoldSite.THIGH)
        } else {
            listOf(SkinfoldSite.TRICEPS, SkinfoldSite.SUPRAILIAC, SkinfoldSite.THIGH)
        }
        DW4 -> listOf(SkinfoldSite.BICEPS, SkinfoldSite.TRICEPS, SkinfoldSite.SUBSCAPULAR, SkinfoldSite.SUPRAILIAC)
        JP7 -> SkinfoldSite.entries - SkinfoldSite.BICEPS
    }
}

/** One caliper session as stored with its body fat entry, so the result can be checked or recomputed later. */
@Serializable
data class Skinfolds(val method: SkinfoldMethod, val equation: FatEquation, val age: Int, val mm: Map<SkinfoldSite, Double>) {
    val sumMm: Double get() = method.sites(equation).sumOf { mm[it] ?: 0.0 }

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun decode(text: String?): Skinfolds? = text?.let { t -> runCatching { json.decodeFromString(serializer(), t) }.getOrNull() }
    }
}

/**
 * Body fat from caliper skinfolds (F10.3): body density from the equation, then Siri's formula (% = 495 / density − 450).
 * Jackson & Pollock 1978 (men); Jackson, Pollock & Ward 1980 (women); Durnin & Womersley 1974.
 */
object BodyFat {
    val AGES = 15..90
    private val FOLD_MM = 1.0..100.0

    /** Results outside this are a typing mistake, not a person. */
    private val PLAUSIBLE = 2.0..60.0

    /** Percent, or null while a site is missing or the numbers can't be right. */
    fun percent(s: Skinfolds): Double? {
        if (s.age !in AGES || s.method.sites(s.equation).any { (s.mm[it] ?: 0.0) !in FOLD_MM }) return null
        val men = s.equation == FatEquation.MEN
        val density = when (s.method) {
            SkinfoldMethod.JP3 -> (if (men) JP3_MEN else JP3_WOMEN).density(s.sumMm, s.age)
            SkinfoldMethod.JP7 -> (if (men) JP7_MEN else JP7_WOMEN).density(s.sumMm, s.age)
            SkinfoldMethod.DW4 -> (if (men) DW_MEN else DW_WOMEN).last { s.age >= it.fromAge }.let { it.c - it.m * log10(s.sumMm) }
        }
        return (SIRI_A / density - SIRI_B).takeIf { it in PLAUSIBLE }
    }

    private const val SIRI_A = 495.0
    private const val SIRI_B = 450.0

    private class Quadratic(val c: Double, val sum: Double, val sumSq: Double, val age: Double) {
        /** The curve turns back up past its lowest point, far outside the people it was made from: stay at that point. */
        fun density(mm: Double, years: Int): Double {
            val s = minOf(mm, sum / (2 * sumSq))
            return c - sum * s + sumSq * s * s - age * years
        }
    }

    private val JP3_MEN = Quadratic(1.10938, 0.0008267, 0.0000016, 0.0002574)
    private val JP3_WOMEN = Quadratic(1.0994921, 0.0009929, 0.0000023, 0.0001392)
    private val JP7_MEN = Quadratic(1.112, 0.00043499, 0.00000055, 0.00028826)
    private val JP7_WOMEN = Quadratic(1.097, 0.00046971, 0.00000056, 0.00012828)

    private class LogLine(val fromAge: Int, val c: Double, val m: Double)

    private val DW_MEN = listOf(
        LogLine(0, 1.1533, 0.0643),
        LogLine(17, 1.1620, 0.0630),
        LogLine(20, 1.1631, 0.0632),
        LogLine(30, 1.1422, 0.0544),
        LogLine(40, 1.1620, 0.0700),
        LogLine(50, 1.1715, 0.0779),
    )
    private val DW_WOMEN = listOf(
        LogLine(0, 1.1369, 0.0598),
        LogLine(17, 1.1549, 0.0678),
        LogLine(20, 1.1599, 0.0717),
        LogLine(30, 1.1423, 0.0632),
        LogLine(40, 1.1333, 0.0612),
        LogLine(50, 1.1339, 0.0645),
    )
}

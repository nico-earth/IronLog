package app.ironlog.ui.format

import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.WeightUnit
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/** The shared UI-edge formatter (convert units only here). */
object Fmt {
    /** "1 set", "3 sets". */
    fun count(n: Int, noun: String, plural: String = "${noun}s"): String =
        if (n == 1) "1 $noun" else "${"%,d".format(Locale.US, n)} $plural"

    fun weight(kg: Double?, unit: WeightUnit, withUnit: Boolean = false): String = Units.formatWeight(kg, unit, withUnit)

    fun volume(kg: Double, unit: WeightUnit): String {
        val v = Units.fromKg(kg, unit)
        return if (v >=
            10_000
        ) {
            "%,.0f %s".format(Locale.US, v, unit.label)
        } else {
            "${Units.formatNumber(Math.round(v).toDouble())} ${unit.label}"
        }
    }

    fun duration(sec: Long): String = Units.formatDuration(sec)

    fun rpe(v: Double?): String = v?.let { Units.formatNumber(it) }.orEmpty()

    fun repsRange(min: Int?, max: Int?): String = when {
        min == null && max == null -> ""
        min == null || max == null || min == max -> "${min ?: max}"
        else -> "$min–$max"
    }

    fun time(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(Instant.ofEpochMilli(epochMs).atZone(zone))

    fun date(epochMs: Long, zoneId: String? = null): String =
        DateTimeFormatter.ofPattern("EEE d MMM yyyy").format(Instant.ofEpochMilli(epochMs).atZone(zone(zoneId)))

    fun shortDate(epochMs: Long, zoneId: String? = null): String =
        DateTimeFormatter.ofPattern("EEE d MMM").format(Instant.ofEpochMilli(epochMs).atZone(zone(zoneId)))

    fun localDate(epochMs: Long, zoneId: String? = null): LocalDate = Instant.ofEpochMilli(epochMs).atZone(zone(zoneId)).toLocalDate()

    /** "today", "yesterday", "4 days ago", "3 weeks ago", "5 months ago", "2 years ago". */
    fun ago(epochMs: Long, now: Long = System.currentTimeMillis()): String {
        val days = ChronoUnit.DAYS.between(localDate(epochMs), localDate(now))
        return when {
            days <= 0L -> "today"
            days == 1L -> "yesterday"
            days < 14 -> "$days days ago"
            days < 60 -> "${days / 7} weeks ago"
            days < 730 -> "${days / 30} months ago"
            else -> "${days / 365} years ago"
        }
    }

    private fun zone(zoneId: String?): ZoneId = zoneId?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
}

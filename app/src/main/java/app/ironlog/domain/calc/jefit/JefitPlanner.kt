package app.ironlog.domain.calc.jefit

import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.BodyMetricType
import app.ironlog.domain.model.MetricKind
import app.ironlog.domain.model.SetType
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** One set in canonical units (kg, meters, seconds). */
data class PlannedSet(
    val setType: SetType = SetType.WORKING,
    val weightKg: Double? = null,
    val reps: Int? = null,
    val durationSec: Int? = null,
    val distanceM: Double? = null,
    val calories: Int? = null,
)

data class PlannedExercise(
    val jefitName: String,
    val logId: Long,
    val kind: JefitKind,
    /** Epoch millis the exercise was logged, null when unknown. */
    val loggedAt: Long?,
    val sets: List<PlannedSet>,
    val note: String? = null,
)

/** [key] is stable across exports of the same account ("s:<Jefit session id>" or "d:<date>"); the importer hashes it into a uuid. */
data class PlannedSession(
    val key: String,
    val date: LocalDate,
    val dayName: String?,
    val startedAt: Long,
    val endedAt: Long,
    val zone: ZoneId,
    val exercises: List<PlannedExercise>,
    val notes: String? = null,
)

data class PlannedBody(val key: String, val date: LocalDate, val type: BodyMetricType, val value: Double)

data class JefitPlan(
    val sessions: List<PlannedSession>,
    val body: List<PlannedBody>,
    /** Human-readable reasons for everything left out ("2015-03-02 Rowing: empty cardio entry: …"). */
    val skipped: List<String>,
    /** Cardio durations typed in minutes instead of seconds, corrected. */
    val minutesFixed: Int,
    /** Jefit exercise rows that held no usable set. */
    val emptyLogs: Int,
    val notesAttached: Int,
    /** Cardio distances with a misplaced decimal point, corrected or dropped ("2026-12-02 Treadmill Running: 347 mi read as 3.47 mi"). */
    val distancesFixed: List<String> = emptyList(),
) {
    val setCount: Int get() = sessions.sumOf { s -> s.exercises.sumOf { it.sets.size } }
}

/**
 * Turns parsed Jefit data into sessions, sets and body entries in IronLog's canonical units, using the
 * confirmed [JefitEras]. Pure: the importer only resolves exercises and writes the rows.
 * - One session per Jefit workout session; older logs (before Jefit had sessions) are grouped per day.
 * - Times: the session's start/end, else the first/last log time. When that falls on another local day than
 *   Jefit's date (wrong phone clock or zone), the session is put at local noon of Jefit's date, keeping its length.
 * - Body: the last value per day and measurement. Jefit copies every old measurement into each new entry, so a
 *   measurement is only taken when it changed (body weight always). Lengths are cm or inches per value: Jefit
 *   kept old cm values after the switch to inches.
 */
object JefitPlanner {
    private const val MAX_SESSION_MS = 6 * 3600_000L
    private const val MS = 1000L
    private const val CM_PER_M = 100.0
    private const val METERS_PER_INCH = 0.0254

    private val COLUMN_TYPES = mapOf(
        "weight" to BodyMetricType.WEIGHT,
        "fatpercent" to BodyMetricType.BODY_FAT_PCT,
        "chest" to BodyMetricType.CHEST,
        "arms" to BodyMetricType.ARM,
        "waist" to BodyMetricType.WAIST,
        "calves" to BodyMetricType.CALVES,
        "hips" to BodyMetricType.HIPS,
        "thighs" to BodyMetricType.THIGH,
        "shoulders" to BodyMetricType.SHOULDERS,
        "neck" to BodyMetricType.NECK,
        "forearms" to BodyMetricType.FOREARMS,
    )

    /** An adult measurement below this many units is inches, at or above it centimeters. */
    private val INCH_BELOW = mapOf(
        BodyMetricType.CHEST to 70.0,
        BodyMetricType.ARM to 25.0,
        BodyMetricType.WAIST to 55.0,
        BodyMetricType.CALVES to 25.0,
        BodyMetricType.HIPS to 60.0,
        BodyMetricType.THIGH to 35.0,
        BodyMetricType.SHOULDERS to 75.0,
        BodyMetricType.NECK to 25.0,
        BodyMetricType.FOREARMS to 18.0,
    )

    fun plan(data: JefitData, eras: JefitEras, kindOf: (String) -> JefitKind): JefitPlan {
        val skipped = mutableListOf<String>()
        var minutesFixed = 0
        var emptyLogs = 0
        val notes = data.notes.groupBy { Triple(it.date, it.eid, it.catalog) }
        val usedNotes = mutableSetOf<Triple<LocalDate, Long, Boolean>>()
        val groups = data.logs.groupBy { log ->
            log.sessionId?.takeIf { it in data.sessions || data.sessions.isEmpty() }?.let { "s:$it" } ?: "d:${log.date}"
        }
        val sessions = groups.mapNotNull { (key, logs) ->
            val date = logs.minOf { it.date }
            val units = eras.units.at(date)
            val exercises = logs.sortedWith(compareBy<JLog>({ it.logTime ?: Long.MAX_VALUE }, { it.id })).mapNotNull { log ->
                val kind = kindOf(log.name)
                val decoded = JefitSets.decode(log.logs, kind)
                decoded.skipped.forEach { skipped += "${log.date} ${log.name}: $it" }
                minutesFixed += decoded.minutesFixed
                if (decoded.sets.isEmpty()) {
                    emptyLogs++
                    return@mapNotNull null
                }
                val noteKey = Triple(log.date, log.eid, log.catalog)
                val note = notes[noteKey]?.takeIf { usedNotes.add(noteKey) }?.joinToString("\n") { it.text }
                PlannedExercise(
                    jefitName = log.name,
                    logId = log.id,
                    kind = kind,
                    loggedAt = log.logTime?.times(MS),
                    sets = decoded.sets.mapIndexed { i, s -> convert(s, units, data.setTypes[log.id to i]) },
                    note = note,
                )
            }
            if (exercises.isEmpty()) return@mapNotNull null
            val zone = eras.zoneAt(date)
            val js = if (key.startsWith("s:")) data.sessions[key.removePrefix("s:").toLong()] else null
            val (start, end) = times(date, zone, js, logs)
            PlannedSession(key, date, js?.dayId?.let { data.dayNames[it] }, start, end, zone, exercises)
        }.sortedBy { it.startedAt }.toMutableList()
        // Notes on an exercise with no log that day go to the day's session, else they are reported.
        var attached = usedNotes.sumOf { notes.getValue(it).size }
        for ((noteKey, list) in notes) {
            if (noteKey in usedNotes) continue
            val i = sessions.indexOfFirst { it.date == noteKey.first }
            if (i < 0) {
                list.forEach { skipped += "${it.date}: note without a workout that day: \"${it.text.take(NOTE_PREVIEW)}\"" }
                continue
            }
            val s = sessions[i]
            sessions[i] = s.copy(notes = (listOfNotNull(s.notes) + list.map { it.text }).joinToString("\n"))
            attached += list.size
        }
        val fixed = mutableListOf<String>()
        val checked = fixDistances(sessions, eras, fixed)
        return JefitPlan(checked, body(data, eras), skipped, minutesFixed, emptyLogs, attached, fixed)
    }

    private const val OUTLIER_FACTOR = 5.0
    private const val PLAUSIBLE_FACTOR = 3.0
    private const val MIN_SAMPLES = 5
    private val DECIMAL_SHIFTS = listOf(10.0, 100.0, 1000.0)

    /**
     * A cardio distance over 5× the exercise's median is a typo (Jefit, 2 Dec 2026: 347 mi on a treadmill in
     * 45 min). If moving the decimal point lands within a third to 3× the median it is corrected, else only the
     * distance is dropped (time and calories stay). Needs 5 entries of the exercise to judge.
     */
    internal fun fixDistances(sessions: List<PlannedSession>, eras: JefitEras, fixed: MutableList<String>): List<PlannedSession> {
        val medians = sessions.flatMap { s -> s.exercises.filter { it.kind == JefitKind.CARDIO } }
            .groupBy { it.jefitName }
            .mapValues { (_, ex) -> ex.flatMap { e -> e.sets.mapNotNull { it.distanceM?.takeIf { d -> d > 0 } } }.sorted() }
            .filterValues { it.size >= MIN_SAMPLES }
            .mapValues { (_, d) -> d[d.size / 2] }
        return sessions.map { s ->
            if (s.exercises.none { it.jefitName in medians }) return@map s
            s.copy(
                exercises = s.exercises.map { e ->
                    val median = medians[e.jefitName] ?: return@map e
                    e.copy(
                        sets = e.sets.map { set ->
                            val d = set.distanceM ?: return@map set
                            if (d <= median * OUTLIER_FACTOR) return@map set
                            val shifted = DECIMAL_SHIFTS.map { d / it }
                                .firstOrNull { it in median / PLAUSIBLE_FACTOR..median * PLAUSIBLE_FACTOR }
                            val unit = if (eras.units.at(s.date) == JefitUnits.METRIC) "km" else "mi"
                            fun show(m: Double) = "%.2f %s".format(java.util.Locale.US, toUnit(m, unit), unit)
                            fixed += "${s.date} ${e.jefitName}: ${show(d)} " +
                                (shifted?.let { "read as ${show(it)}" } ?: "left out (time and calories kept)")
                            set.copy(distanceM = shifted)
                        },
                    )
                },
            )
        }
    }

    private fun toUnit(m: Double, unit: String) = if (unit == "km") m / 1000.0 else m / Units.METERS_PER_MILE

    private const val NOTE_PREVIEW = 40

    private fun convert(s: JSet, units: JefitUnits, jefitSetType: String?): PlannedSet {
        val metric = units == JefitUnits.METRIC
        return PlannedSet(
            setType = if (jefitSetType.equals("drop", ignoreCase = true)) SetType.DROP else SetType.WORKING,
            weightKg = s.weight?.let { if (metric) it else it * Units.KG_PER_LB },
            reps = s.reps,
            durationSec = s.seconds,
            distanceM = s.distance?.let { it * if (metric) Units.METERS_PER_KM else Units.METERS_PER_MILE },
            calories = s.calories,
        )
    }

    /**
     * Start and end in epoch millis. Jefit marks "time unknown" with local midnight: date-only log rows, and
     * workouts added afterwards (start 00:00, a default 60 min). Midnight values are ignored as times; such a
     * workout takes its time from the day's real log times, else local noon, and keeps its recorded length.
     */
    internal fun times(date: LocalDate, zone: ZoneId, js: JSession?, logs: List<JLog>): Pair<Long, Long> {
        fun midnight(sec: Long) = Instant.ofEpochSecond(sec).atZone(zone).toLocalTime() == LocalTime.MIDNIGHT
        val logTimes = logs.mapNotNull { it.logTime }.filterNot(::midnight)
        val jsKnown = js?.startSec?.takeUnless(::midnight)
        val rawStart = (jsKnown ?: logTimes.minOrNull())?.times(MS)
        val rawEnd = (if (jsKnown != null) js.endSec else logTimes.maxOrNull())?.times(MS)
        val recorded = js?.let { s -> if (s.startSec != null && s.endSec != null) (s.endSec - s.startSec) * MS else null }
        fun plausible(len: Long?) = len?.takeIf { it in 1..MAX_SESSION_MS }
        val measured = if (rawStart != null && rawEnd != null) plausible(rawEnd - rawStart) else null
        val length = measured ?: plausible(recorded) ?: 0L
        val start = rawStart?.takeIf { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() == date }
            ?: date.atTime(LocalTime.NOON).atZone(zone).toInstant().toEpochMilli()
        return start to start + length
    }

    private fun body(data: JefitData, eras: JefitEras): List<PlannedBody> {
        val lastRaw = mutableMapOf<BodyMetricType, Double>()
        val out = linkedMapOf<Pair<LocalDate, BodyMetricType>, Double>()
        for (row in data.body.sortedWith(compareBy({ it.date }, { it.logTime ?: 0L }))) {
            for ((column, raw) in row.values) {
                val type = COLUMN_TYPES[column] ?: continue
                val previous = lastRaw.put(type, raw)
                if (type != BodyMetricType.WEIGHT && previous == raw) continue
                out[row.date to type] = when (type.kind) {
                    MetricKind.WEIGHT -> if (eras.units.bodyAt(row.date) == JefitUnits.METRIC) raw else raw * Units.KG_PER_LB
                    MetricKind.PERCENT -> raw
                    MetricKind.LENGTH -> if (raw < INCH_BELOW.getValue(type)) raw * METERS_PER_INCH else raw / CM_PER_M
                }
            }
        }
        return out.map { (k, v) -> PlannedBody("b:${k.first}:${k.second.name}", k.first, k.second, v) }
    }
}

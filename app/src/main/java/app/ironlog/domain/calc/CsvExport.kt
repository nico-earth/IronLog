package app.ironlog.domain.calc

import app.ironlog.domain.model.DistanceUnit
import app.ironlog.domain.model.E1rmFormula
import app.ironlog.domain.model.MetricKind
import app.ironlog.domain.model.SessionStatus
import app.ironlog.domain.model.TrackingType
import app.ironlog.domain.model.WeightUnit
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the CSV export needs, independent of Room and of the backup format. */
object CsvInput {
    data class Exercise(val name: String, val tracking: TrackingType)

    data class Set(
        val index: Int,
        val type: String,
        val weightKg: Double?,
        val reps: Int?,
        val durationSec: Int?,
        val distanceM: Double?,
        val rpe: Double?,
        val calories: Int?,
        val avgHr: Int?,
        val maxHr: Int?,
        val inclinePct: Double?,
        val level: Double?,
        val completed: Boolean,
        val notes: String?,
        val repsLeft: Int? = null,
        val repsRight: Int? = null,
        /** When the set was ticked (epoch ms); gives the logged order across exercises. */
        val completedAt: Long? = null,
        val weightLeftKg: Double? = null,
        val weightRightKg: Double? = null,
        val durationLeftSec: Int? = null,
        val durationRightSec: Int? = null,
    )

    data class SessionExercise(val exerciseKey: String, val skipped: Boolean, val swappedOut: Boolean, val sets: List<Set>)

    data class Session(
        val name: String,
        val startedAt: Long,
        val endedAt: Long?,
        val zoneId: String,
        val status: SessionStatus,
        val exercises: List<SessionExercise>,
        /** Active kcal typed for the whole workout. */
        val ownKcal: Int? = null,
    )

    data class Body(
        val date: String,
        val label: String,
        val kind: MetricKind,
        val value: Double,
        val method: String? = null,
        val skinfolds: Skinfolds? = null,
    )

    data class Run(
        val type: String,
        val startedAt: Long,
        val zoneId: String,
        val distanceM: Double,
        val movingSec: Long,
        val elapsedSec: Long,
        val climbM: Double?,
        val notes: String?,
        val ownKcal: Int? = null,
    )
}

data class CsvUnits(val weight: WeightUnit, val bodyWeight: WeightUnit, val distance: DistanceUnit, val formula: E1rmFormula)

/**
 * Spreadsheet export (SPEC F13.3): one zip with sets.csv, cardio.csv, body.csv, runs.csv. RFC 4180 quoting, ISO
 * dates in the session's own time zone, `.` as decimal separator, units in the column names
 * (`weight_lb`, `distance_km`) so a sheet never has to guess. Only finished sessions; completed sets only.
 * Writes to an [Appendable] so a 12-year history is streamed, not built as one string.
 */
object CsvExport {
    const val SETS = "sets.csv"
    const val CARDIO = "cardio.csv"
    const val BODY = "body.csv"
    const val RUNS = "runs.csv"
    const val STEPS = "steps.csv"

    /** Returns the number of set rows written. */
    fun sets(sessions: List<CsvInput.Session>, exercises: Map<String, CsvInput.Exercise>, u: CsvUnits, out: Appendable): Int {
        var rows = 0
        val w = u.weight.label
        // Per-side columns go last so the earlier columns keep their positions (M5).
        out.row(
            "date", "time", "workout", "exercise", "set", "set_type", "weight_$w", "reps", "rpe", "e1rm_$w", "notes",
            "reps_left", "reps_right", "logged_at", "log_order", "weight_left_$w", "weight_right_$w",
            "workout_own_kcal", "time_sec", "time_left_sec", "time_right_sec",
        )
        var orderOf: Map<Pair<Int, Int>, Int> = emptyMap()
        var orderFor: CsvInput.Session? = null
        forEachSet(sessions, exercises, cardio = false) { s, ex, set ->
            if (orderFor !== s) {
                orderFor = s
                orderOf = logOrder(s)
            }
            val weight = set.weightKg?.let { Units.fromKg(it, u.weight) }
            val e1rm = if (weight != null && set.reps != null &&
                ex.tracking.usesWeight
            ) {
                E1rm.estimate(weight, set.reps, u.formula)
            } else {
                null
            }
            out.row(
                date(s), time(s), s.name, ex.name, set.index + 1, set.type, num(weight), set.reps, num(set.rpe), num(e1rm),
                set.notes, set.repsLeft, set.repsRight, set.completedAt?.let { clock(it, s.zoneId) },
                orderOf[s.exercises.indexOfFirst { e -> e.sets.any { it === set } } to set.index],
                num(set.weightLeftKg?.let { Units.fromKg(it, u.weight) }), num(set.weightRightKg?.let { Units.fromKg(it, u.weight) }),
                s.ownKcal, set.durationSec, set.durationLeftSec, set.durationRightSec,
            )
            rows++
        }
        return rows
    }

    fun cardio(sessions: List<CsvInput.Session>, exercises: Map<String, CsvInput.Exercise>, u: CsvUnits, out: Appendable) {
        val d = u.distance.label
        out.row(
            "date", "time", "workout", "exercise", "duration_min", "distance_$d", "pace_min_per_$d", "speed_${d}_per_h",
            "calories", "avg_hr", "max_hr", "incline_pct", "level", "notes", "workout_own_kcal",
        )
        forEachSet(sessions, exercises, cardio = true) { s, ex, set ->
            val dist = set.distanceM?.takeIf { it > 0 }?.let { Units.fromMeters(it, u.distance) }
            val hours = set.durationSec?.takeIf { it > 0 }?.let { it / SEC_PER_HOUR }
            out.row(
                date(s), time(s), s.name, ex.name, num(set.durationSec?.let { it / SEC_PER_MIN }), num(dist),
                num(if (dist != null && hours != null) hours * MIN_PER_HOUR / dist else null),
                num(if (dist != null && hours != null) dist / hours else null),
                set.calories, set.avgHr, set.maxHr, num(set.inclinePct), num(set.level), set.notes, s.ownKcal,
            )
        }
    }

    fun body(entries: List<CsvInput.Body>, u: CsvUnits, out: Appendable) {
        out.row("date", "measurement", "value", "unit", "method", "skinfolds_mm")
        for (b in entries.sortedWith(compareBy({ it.date }, { it.label }))) {
            val (value, unit) = when (b.kind) {
                MetricKind.WEIGHT -> Units.fromKg(b.value, u.bodyWeight) to u.bodyWeight.label
                MetricKind.PERCENT -> b.value to "%"
                MetricKind.LENGTH -> Units.fromLengthMeters(b.value, u.distance) to Units.lengthLabel(u.distance)
            }
            val folds = b.skinfolds?.let { s -> s.method.sites(s.equation).joinToString("; ") { "${it.label} ${num(s.mm[it])}" } }
            out.row(b.date, b.label, num(value), unit, b.method, folds)
        }
    }

    /** [days]: ISO date to steps. */
    fun steps(days: List<Pair<String, Int>>, out: Appendable) {
        out.row("date", "steps")
        for ((date, steps) in days.sortedBy { it.first }) out.row(date, steps)
    }

    fun runs(runs: List<CsvInput.Run>, u: CsvUnits, out: Appendable) {
        val d = u.distance.label
        out.row(
            "date", "time", "type", "distance_$d", "moving_time_min", "elapsed_time_min", "avg_pace_min_per_$d", "climb_m", "notes",
            "own_kcal",
        )
        for (r in runs.sortedBy { it.startedAt }) {
            val at = Instant.ofEpochMilli(r.startedAt).atZone(zone(r.zoneId))
            val dist = Units.fromMeters(r.distanceM, u.distance)
            out.row(
                at.toLocalDate(), at.format(TIME), r.type, num(dist), num(r.movingSec / SEC_PER_MIN),
                num(r.elapsedSec / SEC_PER_MIN), num(if (dist > 0 && r.movingSec > 0) r.movingSec / SEC_PER_MIN / dist else null),
                num(r.climbM), r.notes, r.ownKcal,
            )
        }
    }

    private inline fun forEachSet(
        sessions: List<CsvInput.Session>,
        exercises: Map<String, CsvInput.Exercise>,
        cardio: Boolean,
        f: (CsvInput.Session, CsvInput.Exercise, CsvInput.Set) -> Unit,
    ) {
        for (s in sessions.filter { it.status == SessionStatus.FINISHED }.sortedBy { it.startedAt }) {
            for (se in s.exercises) {
                if (se.skipped || se.swappedOut) continue
                val ex = exercises[se.exerciseKey] ?: continue
                if (ex.tracking.usesDistance != cardio) continue
                se.sets.filter { it.completed }.sortedBy { it.index }.forEach { f(s, ex, it) }
            }
        }
    }

    /** Position of each completed set (exercise index, set index) in the order it was ticked, 1-based. */
    private fun logOrder(s: CsvInput.Session): Map<Pair<Int, Int>, Int> {
        val all = s.exercises.flatMapIndexed { i, e ->
            if (e.skipped) emptyList() else e.sets.filter { it.completed }.map { Triple(i, it.index, it.completedAt) }
        }
        return LogOrder.positions(all, { it.first to it.second }, { it.third }, { it.first }, { it.second })
    }

    private fun clock(ms: Long, zoneId: String) = Instant.ofEpochMilli(ms).atZone(zone(zoneId)).format(TIME)

    private fun date(s: CsvInput.Session) = Instant.ofEpochMilli(s.startedAt).atZone(zone(s.zoneId)).toLocalDate()

    private fun time(s: CsvInput.Session) = Instant.ofEpochMilli(s.startedAt).atZone(zone(s.zoneId)).format(TIME)

    /** Always with seconds: LocalTime.toString() drops ":00", which some sheets then read differently. */
    private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss")

    private fun zone(id: String): ZoneId = runCatching { ZoneId.of(id) }.getOrDefault(ZoneId.of("UTC"))

    /** Up to 2 decimals, no trailing zeros, always `.`: what spreadsheets import cleanly. */
    fun num(v: Double?): String? = v?.let {
        val s = String.format(Locale.US, "%.2f", it).trimEnd('0').trimEnd('.')
        if (s == "-0") "0" else s
    }

    /** RFC 4180: quote fields holding a comma, quote, CR or LF; double inner quotes. Rows end with CRLF. */
    fun field(v: Any?): String {
        val s = v?.toString() ?: return ""
        return if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }

    internal fun Appendable.row(vararg values: Any?) {
        values.forEachIndexed { i, v ->
            if (i > 0) append(',')
            append(field(v))
        }
        append("\r\n")
    }

    private const val SEC_PER_MIN = 60.0
    private const val SEC_PER_HOUR = 3600.0
    private const val MIN_PER_HOUR = 60.0
}

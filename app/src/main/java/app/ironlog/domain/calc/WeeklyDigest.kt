package app.ironlog.domain.calc

import app.ironlog.domain.model.AppSettings
import app.ironlog.domain.model.Muscle
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Aggregated week for the AI weekly review (M5 block 5). This JSON is exactly what is sent, and what the
 * "Show what would be sent" preview shows: names of routines and exercises, numbers rounded in the user's units,
 * days of the week. No notes, no times of day, no GPS, no body measurements other than the weight trend.
 */
@Serializable
data class Digest(
    val week: String,
    val units: String,
    val workoutsPerWeekBefore: List<Int>,
    val workouts: List<DigestWorkout>,
    val exercises: List<DigestExercise>,
    val prs: List<String>,
    val setsPerMuscle: List<DigestMuscle>,
    val weeklySetTarget: String,
    val deloads: List<String>,
    val stalled: List<String>,
    val cardio: DigestCardio?,
    val runs: DigestRuns?,
    val bodyWeight: DigestBody?,
)

@Serializable
data class DigestWorkout(val day: String, val name: String, val minutes: Int?, val workingSets: Int)

@Serializable
data class DigestExercise(
    val name: String,
    val workingSets: Int,
    val topSet: String,
    val e1rm: Double?,
    val e1rmAvgPrevious4Weeks: Double?,
    val trend: String,
)

@Serializable
data class DigestMuscle(val muscle: String, val sets: Double, val avgPrevious4Weeks: Double)

@Serializable
data class DigestCardio(val sessions: Int, val minutes: Int)

@Serializable
data class DigestRuns(val count: Int, val distance: Double, val movingMinutes: Int, val avgPace: String, val prs: List<String>)

@Serializable
data class DigestBody(val latest: Double, val changeVs4WeeksBefore: Double?)

/** One set with its date, as the digest needs it. */
data class DatedSet(val set: LoggedSet, val date: LocalDate)

data class DigestExerciseInfo(val name: String, val primary: Set<Muscle>, val secondary: Set<Muscle>)

data class DigestSession(val id: Long, val date: LocalDate, val name: String, val minutes: Int?, val cardio: Boolean)

data class DigestRun(val date: LocalDate, val isRun: Boolean, val distanceM: Double, val movingSec: Long)

data class DigestInput(
    val weekStart: LocalDate,
    /** All history up to the end of the week (PRs need it). */
    val sets: List<DatedSet>,
    val exercises: Map<Long, DigestExerciseInfo>,
    val sessions: List<DigestSession>,
    val runs: List<DigestRun>,
    /** "5K 24:31", already worked out with [RunningPrs] by the caller. */
    val runPrs: List<String>,
    /** Exercises that got a "Deload" hint this week. */
    val deloads: List<String>,
    /** Body weight in its display unit. */
    val bodyWeight: List<DatedValue>,
    val settings: AppSettings,
)

object WeeklyDigest {
    private const val MAX_EXERCISES = 15
    private const val PREVIOUS_WEEKS = 4L
    private const val TREND_BAND = 0.01
    private const val STALL_MIN_SESSIONS = 3
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    /** The previous full week (the one a review written today is about). */
    fun lastWeekStart(today: LocalDate, firstDay: DayOfWeek): LocalDate = ProgressCalc.weekStart(today, firstDay).minusWeeks(1)

    /** Due from the chosen [day] on, counted within the user's week (a Monday review is due Monday to Sunday). */
    fun isDue(today: LocalDate, day: DayOfWeek, firstDay: DayOfWeek): Boolean {
        fun index(d: DayOfWeek) = (d.value - firstDay.value + DAYS) % DAYS
        return index(today.dayOfWeek) >= index(day)
    }

    fun hasData(input: DigestInput): Boolean {
        val end = input.weekStart.plusDays(6)
        return input.sessions.any { it.date in input.weekStart..end } || input.runs.any { it.date in input.weekStart..end }
    }

    fun toJson(d: Digest): String = json.encodeToString(Digest.serializer(), d)

    fun build(input: DigestInput): Digest {
        val s = input.settings
        val start = input.weekStart
        val end = start.plusDays(6)
        val inWeek = { d: LocalDate -> d in start..end }
        val working = input.sets.filter { Records.counts(it.set) && !it.date.isAfter(end) }
        val weekSets = working.filter { inWeek(it.date) }
        val weekSessions = input.sessions.filter { inWeek(it.date) }.sortedBy { it.date }
        return Digest(
            week = "$start to $end",
            units = "weights in ${s.unitWeight.label}, distances in ${s.unitDistance.label}, body weight in ${s.unitBodyWeight.label}",
            workoutsPerWeekBefore = (PREVIOUS_WEEKS downTo 1).map { w ->
                val ws = start.minusWeeks(w)
                input.sessions.count { it.date in ws..ws.plusDays(6) }
            },
            workouts = weekSessions.map { ses ->
                DigestWorkout(
                    day = ses.date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH),
                    name = ses.name,
                    minutes = ses.minutes,
                    workingSets = weekSets.count { it.set.sessionId == ses.id },
                )
            },
            exercises = exercises(input, working, weekSets),
            prs = prs(input, end),
            setsPerMuscle = ProgressCalc.weeklyMuscleSets(
                working.map { MuscleSet(it.date, it.set.exerciseId) },
                primary = input.exercises.mapValues { it.value.primary },
                secondary = input.exercises.mapValues { it.value.secondary },
                secondaryWeight = s.secondaryMuscleSetWeight,
                firstDay = s.firstDayOfWeek,
                today = end,
            ).map { DigestMuscle(it.muscle.label, round1(it.thisWeek), round1(it.avg4Weeks)) },
            weeklySetTarget = "${s.weeklySetTargetMin}-${s.weeklySetTargetMax} sets per muscle",
            deloads = input.deloads.distinct(),
            stalled = stalled(input, working, end),
            cardio = weekSessions.filter { it.cardio }.takeIf { it.isNotEmpty() }?.let { c ->
                DigestCardio(c.size, c.sumOf { it.minutes ?: 0 })
            },
            runs = runs(input, inWeek),
            bodyWeight = body(input, end),
        )
    }

    private fun e1rm(set: LoggedSet, input: DigestInput): Double? {
        val w = set.weightKg?.takeIf { it > 0 } ?: return null
        return E1rm.estimate(w, set.reps ?: return null, input.settings.e1rmFormula)
    }

    private fun weight(kg: Double, input: DigestInput) = round1(Units.fromKg(kg, input.settings.unitWeight))

    private fun exercises(input: DigestInput, working: List<DatedSet>, weekSets: List<DatedSet>): List<DigestExercise> {
        val start = input.weekStart
        val prevFrom = start.minusWeeks(PREVIOUS_WEEKS)
        return weekSets.groupBy { it.set.exerciseId }.entries
            .sortedByDescending { it.value.size }
            .take(MAX_EXERCISES)
            .mapNotNull { (id, sets) ->
                val info = input.exercises[id] ?: return@mapNotNull null
                val top = sets.maxWith(compareBy<DatedSet>({ e1rm(it.set, input) ?: 0.0 }, { it.set.reps ?: 0 }))
                val best = sets.mapNotNull { e1rm(it.set, input) }.maxOrNull()
                // average of the best e1RM of each earlier session in the 4 weeks before
                val earlier = working.filter { it.set.exerciseId == id && it.date >= prevFrom && it.date < start }
                    .groupBy { it.set.sessionId }.values.mapNotNull { ss -> ss.mapNotNull { e1rm(it.set, input) }.maxOrNull() }
                val avg = earlier.takeIf { it.isNotEmpty() }?.average()
                DigestExercise(
                    name = info.name,
                    workingSets = sets.size,
                    topSet = topSetText(top.set, input),
                    e1rm = best?.let { weight(it, input) },
                    e1rmAvgPrevious4Weeks = avg?.let { weight(it, input) },
                    trend = when {
                        best == null -> "bodyweight"
                        avg == null -> "new"
                        best > avg * (1 + TREND_BAND) -> "up"
                        best < avg * (1 - TREND_BAND) -> "down"
                        else -> "flat"
                    },
                )
            }
    }

    private fun topSetText(set: LoggedSet, input: DigestInput): String {
        val w = set.weightKg?.takeIf { it > 0 }
        return if (w == null) "${set.reps} reps" else "${Units.formatDecimals(weight(w, input), 1)} x ${set.reps}"
    }

    private fun prs(input: DigestInput, end: LocalDate): List<String> {
        val dateOf = input.sets.associate { it.set.sessionId to it.date }
        return Records.compute(input.sets.filter { !it.date.isAfter(end) }.map { it.set }, input.settings.e1rmFormula)
            .filter { hit -> dateOf[hit.sessionId]?.let { it >= input.weekStart } == true }
            .groupBy { it.exerciseId to it.sessionId }.values.map { hits -> hits.minBy { it.kind.ordinal } }
            .mapNotNull { hit ->
                val name = input.exercises[hit.exerciseId]?.name ?: return@mapNotNull null
                val what = when (hit.kind) {
                    PrKind.BEST_SESSION_VOLUME, PrKind.BEST_SET_VOLUME ->
                        "${Units.formatDecimals(weight(hit.value, input), 0)} ${input.settings.unitWeight.label} volume"
                    else -> {
                        val w = hit.weightKg?.takeIf { it > 0 }
                        if (w == null) "${hit.reps} reps" else "${Units.formatDecimals(weight(w, input), 1)} x ${hit.reps}"
                    }
                }
                "$name: ${hit.kind.label.lowercase()} ($what)"
            }
    }

    /** No e1RM gain over the last 3 weeks (at least 3 sessions) compared with the 4 weeks before that. */
    private fun stalled(input: DigestInput, working: List<DatedSet>, end: LocalDate): List<String> {
        val recentFrom = end.minusWeeks(3).plusDays(1)
        val olderFrom = recentFrom.minusWeeks(PREVIOUS_WEEKS)
        return working.filter { it.date >= recentFrom }.groupBy { it.set.exerciseId }.mapNotNull { (id, recent) ->
            if (recent.map { it.set.sessionId }.distinct().size < STALL_MIN_SESSIONS) return@mapNotNull null
            val recentBest = recent.mapNotNull { e1rm(it.set, input) }.maxOrNull() ?: return@mapNotNull null
            val olderBest = working.filter { it.set.exerciseId == id && it.date >= olderFrom && it.date < recentFrom }
                .mapNotNull { e1rm(it.set, input) }.maxOrNull() ?: return@mapNotNull null
            input.exercises[id]?.name?.takeIf { recentBest <= olderBest }
        }.sorted()
    }

    private fun runs(input: DigestInput, inWeek: (LocalDate) -> Boolean): DigestRuns? {
        val week = input.runs.filter { it.isRun && inWeek(it.date) }.takeIf { it.isNotEmpty() } ?: return null
        val dist = week.sumOf { it.distanceM }
        val secs = week.sumOf { it.movingSec }
        return DigestRuns(
            count = week.size,
            distance = round1(Units.fromMeters(dist, input.settings.unitDistance)),
            movingMinutes = (secs / SECONDS_PER_MINUTE).toInt(),
            avgPace = Units.formatPace(Pace.secPerKm(secs.toDouble(), dist), input.settings.unitDistance),
            prs = input.runPrs,
        )
    }

    private fun body(input: DigestInput, end: LocalDate): DigestBody? {
        val upTo = input.bodyWeight.filter { !it.date.isAfter(end) }.sortedBy { it.date }
        val latest = upTo.lastOrNull() ?: return null
        val before = upTo.lastOrNull { !it.date.isAfter(latest.date.minusWeeks(PREVIOUS_WEEKS)) }
        return DigestBody(round1(latest.value), before?.let { round1(latest.value - it.value) })
    }

    private fun round1(v: Double) = kotlin.math.round(v * 10) / 10

    private const val SECONDS_PER_MINUTE = 60L
    private const val DAYS = 7
}

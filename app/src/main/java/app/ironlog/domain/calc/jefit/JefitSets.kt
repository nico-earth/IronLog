package app.ironlog.domain.calc.jefit

import app.ironlog.domain.calc.CardioPart
import app.ironlog.domain.model.TrackingType
import kotlin.math.roundToInt

/** How to read an exercise's packed set string; follows the target exercise's tracking type. */
enum class JefitKind { WEIGHT_REPS, REPS, SECONDS, CARDIO }

/** One decoded set, in the account unit of its date (kg/km or lb/mi); conversion happens in the importer. */
data class JSet(
    val weight: Double? = null,
    val reps: Int? = null,
    val seconds: Int? = null,
    val distance: Double? = null,
    val calories: Int? = null,
)

data class DecodedSets(val sets: List<JSet>, val skipped: List<String> = emptyList(), val minutesFixed: Int = 0)

/**
 * Decodes Jefit's packed `logs` field. Shapes found in a real export (2014–2026):
 * - `100x10,110x8`: weight × reps per set.
 * - `0x12`: no weight; the number is reps, or seconds for timed exercises.
 * - Cardio and timed exercises: blocks of 5 fields per entry, `0x<calories>,0x<distance>,0x<speed>,0x<laps>,0x<seconds>`
 *   (checked against Jefit's own per-set table). Old entries can have seconds 0 with distance and speed set.
 *   Non-cardio exercises logged this way have no distance or speed; their laps are reps (`0x0,0x0,0x0,0x21,0x0`).
 *   Five plain sets (`0x40,0x20,0x30,0x30,0x30`) are not a block: a block of a reps or timed exercise has zero
 *   distance and speed. Each log is read on its own, so one exercise can mix both shapes.
 * - Broken tokens such as `0.` or `0.5x` are skipped with a reason.
 */
object JefitSets {
    /** Bodyweight exercises were logged with token weights (0.5, 5, 10); at or below this they mean "no added weight". */
    const val BODYWEIGHT_PLACEHOLDER_MAX = 10.0

    private const val BLOCK = 5
    private const val SECONDS_PER_HOUR = 3600.0
    private const val MIN_SPEED = 2.0
    private const val MINUTES_SUSPECT_BELOW = 120
    private const val SECONDS_PER_MINUTE = 60
    private val TOKEN = Regex("""^(\d*\.?\d+)x(\d*\.?\d+)$""")

    private data class Token(val raw: String, val a: Double, val b: Double)

    fun decode(logs: String, kind: JefitKind): DecodedSets {
        val raw = logs.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val skipped = mutableListOf<String>()
        val tokens = raw.mapNotNull { t ->
            val m = TOKEN.matchEntire(t)
            if (m == null) {
                skipped += "unreadable '$t'"
                null
            } else {
                Token(t, m.groupValues[1].toDouble(), m.groupValues[2].toDouble())
            }
        }
        val blocks = tokens.isNotEmpty() && tokens.size % BLOCK == 0 && skipped.isEmpty()
        val timedBlocks = blocks && isTimedBlocks(tokens)
        return when (kind) {
            JefitKind.WEIGHT_REPS -> perToken(tokens, skipped) { t -> reps(t)?.let { JSet(weight = t.a.takeIf { it > 0 }, reps = it) } }
            JefitKind.REPS -> if (timedBlocks) {
                blocksOf(tokens, skipped, ::timed)
            } else {
                perToken(tokens, skipped) { t -> reps(t)?.let { JSet(weight = t.a.takeIf { it > BODYWEIGHT_PLACEHOLDER_MAX }, reps = it) } }
            }
            JefitKind.SECONDS -> if (timedBlocks) {
                blocksOf(tokens, skipped, ::timed)
            } else {
                perToken(tokens, skipped) { t ->
                    whole(t.b)?.takeIf { it > 0 }?.let { JSet(weight = t.a.takeIf { it > BODYWEIGHT_PLACEHOLDER_MAX }, seconds = it) }
                }
            }
            JefitKind.CARDIO -> cardio(tokens, blocks, skipped)
        }
    }

    /** No weight, distance or speed anywhere: the 5-field format of a reps or timed exercise. */
    private fun isTimedBlocks(tokens: List<Token>): Boolean =
        tokens.all { it.a == 0.0 } && tokens.chunked(BLOCK).all { it[1].b == 0.0 && it[2].b == 0.0 }

    /** Laps are reps, the last field is seconds. */
    private fun timed(b: List<Token>): JSet? {
        val reps = whole(b[3].b)?.takeIf { it > 0 }
        val seconds = whole(b[4].b)?.takeIf { it > 0 }
        return if (reps == null && seconds == null) null else JSet(reps = reps, seconds = seconds)
    }

    private fun cardio(tokens: List<Token>, blocks: Boolean, skipped: MutableList<String>): DecodedSets {
        if (!blocks) {
            if (tokens.isNotEmpty()) skipped += "cardio entry without the 5 fields: ${tokens.joinToString(",") { it.raw }}"
            return DecodedSets(emptyList(), skipped)
        }
        var minutesFixed = 0
        val sets = tokens.chunked(BLOCK).mapNotNull { b ->
            val calories = b[0].b
            val distance = b[1].b.takeIf { it > 0 }
            val speed = b[2].b
            var seconds = whole(b[4].b) ?: 0
            if (seconds == 0 && distance != null && speed >= MIN_SPEED) {
                seconds = (distance / speed * SECONDS_PER_HOUR).roundToInt()
            } else if (seconds in 1 until MINUTES_SUSPECT_BELOW && distance != null && distance >= 1.0) {
                // e.g. Elliptical 7.6 mi in "5": minutes typed into the seconds field.
                seconds *= SECONDS_PER_MINUTE
                minutesFixed++
            } else if (CardioPart.plausibleSec(seconds) != seconds) {
                // Elliptical in "162000": 45 minutes typed as 45 hours.
                seconds = CardioPart.plausibleSec(seconds) ?: 0
                minutesFixed++
            }
            // Calories alone still record that the session happened.
            if (seconds == 0 && distance == null && calories <= 0) {
                skipped += "empty cardio entry: ${b.joinToString(",") { it.raw }}"
                null
            } else {
                JSet(seconds = seconds.takeIf { it > 0 }, distance = distance, calories = calories.roundToInt().takeIf { it > 0 })
            }
        }
        return DecodedSets(sets, skipped, minutesFixed)
    }

    private fun perToken(tokens: List<Token>, skipped: MutableList<String>, f: (Token) -> JSet?): DecodedSets {
        val sets = tokens.mapNotNull { t -> f(t) ?: null.also { skipped += "no reps/time in '${t.raw}'" } }
        return DecodedSets(sets, skipped)
    }

    private fun blocksOf(tokens: List<Token>, skipped: MutableList<String>, f: (List<Token>) -> JSet?): DecodedSets {
        val sets = tokens.chunked(BLOCK).mapNotNull { b ->
            f(b) ?: null.also { skipped += "empty entry: ${b.joinToString(",") { it.raw }}" }
        }
        return DecodedSets(sets, skipped)
    }

    /** How to read the sets of an exercise with this tracking type. */
    fun kindOf(tracking: TrackingType): JefitKind = when (tracking) {
        TrackingType.WEIGHT_REPS, TrackingType.WEIGHTED_BODYWEIGHT, TrackingType.ASSISTED_BODYWEIGHT -> JefitKind.WEIGHT_REPS
        TrackingType.BODYWEIGHT_REPS, TrackingType.REPS_ONLY -> JefitKind.REPS
        TrackingType.DURATION -> JefitKind.SECONDS
        TrackingType.DISTANCE_DURATION -> JefitKind.CARDIO
    }

    /**
     * Tracking type for a Jefit exercise with no library equivalent, from how it was logged: 5-field blocks with
     * no weight are timed (with a distance: cardio); only placeholder weights (≤ 10) mean bodyweight; else weight × reps.
     */
    fun guessTracking(logs: List<String>): TrackingType {
        val all = logs.map { l ->
            l.split(',').mapNotNull { t ->
                TOKEN.matchEntire(t.trim())?.let { Token(t, it.groupValues[1].toDouble(), it.groupValues[2].toDouble()) }
            }
        }.filter { it.isNotEmpty() }
        if (all.isEmpty()) return TrackingType.WEIGHT_REPS
        val blockLogs = all.filter { l -> l.size % BLOCK == 0 && l.all { it.a == 0.0 } }
        val cardioLogs = blockLogs.count { l -> l.chunked(BLOCK).any { it[1].b > 0 } }
        val timedLogs = blockLogs.count { l -> isTimedBlocks(l) && l.chunked(BLOCK).any { it[4].b > 0 } }
        return when {
            cardioLogs * 2 >= all.size -> TrackingType.DISTANCE_DURATION
            timedLogs * 2 >= all.size -> TrackingType.DURATION
            all.flatten().all { it.a <= BODYWEIGHT_PLACEHOLDER_MAX } -> TrackingType.BODYWEIGHT_REPS
            else -> TrackingType.WEIGHT_REPS
        }
    }

    private fun reps(t: Token): Int? = whole(t.b)?.takeIf { it > 0 }

    private fun whole(v: Double): Int? = if (v == Math.floor(v) && v < Int.MAX_VALUE) v.toInt() else null
}

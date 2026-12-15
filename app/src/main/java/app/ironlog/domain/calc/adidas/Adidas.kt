package app.ironlog.domain.calc.adidas

import app.ironlog.domain.calc.ExerciseSearch
import app.ironlog.domain.calc.Geo
import app.ironlog.domain.calc.TrackPoint
import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/*
 * Adidas Running (Runtastic) export, as checked against a real export (M5, F13.5). Sport-sessions.zip holds:
 *  - Sport-sessions/<date>_<id>.json: one session (start/end epoch ms, timezone offsets in ms, duration and pause in
 *    ms, calories, sport_type_id, notes, and a "features" list: track_metrics, heart_rate, workout_rounds, ...);
 *  - Sport-sessions/GPS-data/<same name>.json: the track as a list of points (timestamp ms, latitude, longitude,
 *    altitude, accuracy_h, speed, duration = moving ms so far, ...), plus a .gpx copy of it;
 *  - Sport-sessions/Elevation-data/: barometric elevation, not used (the GPS points carry altitude).
 * sport_type_id: 1 = running, 19 = walking, 81 = Adidas Training (bodyweight workout). Others are kept as OTHER.
 */

enum class AdidasSport { RUN, WALK, TRAINING, OTHER }

enum class AdidasSide { LEFT, RIGHT }

/** One exercise set of an Adidas Training workout. [targetReps] only for rep-based sets; [durationSec] is the time actually spent. */
data class AdidasSet(
    val exerciseId: String,
    val side: AdidasSide?,
    val targetReps: Int?,
    val durationSec: Int,
    /** Seconds from the start of the workout to the end of this set (pauses and warm-up included). */
    val endOffsetSec: Int,
)

data class AdidasTraining(
    val sets: List<AdidasSet>,
    val completed: Boolean,
    val bodyParts: List<String>,
    val tabata: Boolean,
    val planWeek: Int?,
    /** Sets whose exercise has only an internal id in the export (no readable name). */
    val unnamedSets: Int,
)

data class AdidasSession(
    val id: String,
    /** File name without folder or extension; the GPS file has the same name. */
    val fileStem: String,
    val sport: AdidasSport,
    val sportTypeId: String,
    val startMs: Long,
    val endMs: Long,
    val durationMs: Long,
    val zoneId: String,
    val calories: Int?,
    val distanceM: Double?,
    val notes: String?,
    val feeling: String?,
    val avgHr: Int?,
    val maxHr: Int?,
    val training: AdidasTraining?,
)

object AdidasExport {
    const val SESSION_DIR = "Sport-sessions/"
    const val GPS_DIR = "Sport-sessions/GPS-data/"

    private const val MS = 1000
    private const val PAUSE_GAP_MS = 5_000L
    private val json = Json { ignoreUnknownKeys = true }

    /** A session file: directly in Sport-sessions/ (not in a sub-folder), .json. */
    fun isSessionEntry(path: String): Boolean =
        path.startsWith(SESSION_DIR) && path.endsWith(".json") && path.indexOf('/', SESSION_DIR.length) < 0

    fun gpsEntryFor(stem: String): String = "$GPS_DIR$stem.json"

    fun stemOf(path: String): String = path.substringAfterLast('/').removeSuffix(".json")

    /** null when the JSON isn't a sport session. */
    fun parseSession(stem: String, text: String): AdidasSession? {
        val o = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
        val id = o.str("id") ?: return null
        val start = o.long("start_time") ?: return null
        val end = o.long("end_time") ?: start
        val typeId = o.str("sport_type_id") ?: return null
        val features = (o["features"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        fun attrs(type: String): JsonObject? = features.firstOrNull { it.str("type") == type }?.get("attributes") as? JsonObject
        val sport = when (typeId) {
            "1" -> AdidasSport.RUN
            "19" -> AdidasSport.WALK
            "81" -> AdidasSport.TRAINING
            else -> AdidasSport.OTHER
        }
        val offsetSec = ((o.long("start_time_timezone_offset") ?: 0L) / MS).toInt()
        val hr = attrs("heart_rate")
        val distance = (attrs("track_metrics")?.num("distance") ?: attrs("initial_values")?.num("distance"))?.takeIf { it > 0 }
        return AdidasSession(
            id = id,
            fileStem = stem,
            sport = sport,
            sportTypeId = typeId,
            startMs = start,
            endMs = end,
            durationMs = o.long("duration") ?: (end - start),
            zoneId = runCatching { ZoneOffset.ofTotalSeconds(offsetSec).id }.getOrDefault("Z"),
            calories = o.long("calories")?.toInt()?.takeIf { it > 0 },
            distanceM = distance,
            notes = o.str("notes")?.trim()?.takeIf { it.isNotEmpty() },
            feeling = o.str("subjective_feeling")?.takeIf { it.isNotBlank() },
            avgHr = hr?.long("average")?.toInt()?.takeIf { it > 0 },
            maxHr = hr?.long("maximum")?.toInt()?.takeIf { it > 0 },
            training = attrs("workout_rounds")?.let {
                training(it, attrs("workout_creator_settings"), attrs("workout_training_plan_status"))
            },
        )
    }

    private fun training(rounds: JsonObject, creator: JsonObject?, plan: JsonObject?): AdidasTraining {
        val workout = rounds["workout"] as? JsonObject
        var clock = ((rounds["warmup"] as? JsonObject)?.long("duration") ?: 0L) / MS
        val sets = mutableListOf<AdidasSet>()
        var unnamed = 0
        (workout?.get("rounds") as? JsonArray).orEmpty().forEach { r ->
            ((r as? JsonObject)?.get("sets") as? JsonArray).orEmpty().forEach { s ->
                val set = s as? JsonObject ?: return@forEach
                val sec = ((set.long("duration") ?: 0L) / MS).toInt()
                clock += sec
                val ex = (set["exercise"] as? JsonObject)?.str("id") ?: return@forEach // a pause
                if (sec <= 0) return@forEach // not done (workout stopped early)
                if (!AdidasExercises.isNamed(ex)) {
                    unnamed++
                    return@forEach
                }
                val repBased = set.str("type") == "repetition_based_workout_exercise"
                sets += AdidasSet(
                    exerciseId = AdidasExercises.base(ex),
                    side = AdidasExercises.side(ex),
                    targetReps = if (repBased) set.long("target_repetitions")?.toInt()?.takeIf { it > 0 } else null,
                    durationSec = sec,
                    endOffsetSec = clock.toInt(),
                )
            }
        }
        return AdidasTraining(
            sets = sets,
            completed = rounds["completed"]?.let { (it as? JsonPrimitive)?.booleanOrNull } ?: true,
            bodyParts = (creator?.get("body_parts") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content },
            tabata = creator?.str("type") == "tabata",
            planWeek = plan?.long("number_of_current_week")?.toInt(),
            unnamedSets = unnamed,
        )
    }

    /**
     * The GPS file as track points, sorted by time. A new segment starts where the clock moved more than 5 s further
     * than the moving time ("duration"), i.e. after a pause, so pauses don't count as moving time.
     */
    fun parseTrack(text: String): List<TrackPoint> {
        val arr = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonArray ?: return emptyList()
        val raw = arr.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val t = o.long("timestamp") ?: return@mapNotNull null
            val lat = o.num("latitude") ?: return@mapNotNull null
            val lon = o.num("longitude") ?: return@mapNotNull null
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || (lat == 0.0 && lon == 0.0)) return@mapNotNull null
            RawPoint(t, lat, lon, o.num("altitude"), o.long("duration"))
        }.sortedBy { it.t }
        var segment = 0
        return raw.mapIndexed { i, p ->
            if (i > 0) {
                val prev = raw[i - 1]
                val moved = if (p.moving != null && prev.moving != null) p.moving - prev.moving else null
                if (moved != null && (p.t - prev.t) - moved > PAUSE_GAP_MS) segment++
            }
            TrackPoint(p.t, p.lat, p.lon, segment, p.alt)
        }
    }

    /** Faster than this between two points is a car or bus ride or a GPS jump, not running or walking (2:05 /km). */
    const val IMPORT_MAX_MPS = 8.0

    /**
     * Starts a new segment at every step faster than [maxMps] (a car or bus ride, a GPS jump), so those steps count
     * neither as distance nor as moving time; the points stay on the map. Repeated timestamps are dropped.
     */
    fun splitTooFast(points: List<TrackPoint>, maxMps: Double = IMPORT_MAX_MPS): List<TrackPoint> {
        val out = ArrayList<TrackPoint>(points.size)
        var shift = 0
        for (p in points) {
            val last = out.lastOrNull()
            if (last != null) {
                val dt = (p.t - last.t) / MS.toDouble()
                if (dt <= 0) continue
                if (Geo.distance(last.lat, last.lon, p.lat, p.lon) / dt > maxMps) shift++
            }
            out += p.copy(segment = p.segment + shift)
        }
        return out
    }

    private class RawPoint(val t: Long, val lat: Double, val lon: Double, val alt: Double?, val moving: Long?)

    private fun JsonObject.prim(key: String): JsonPrimitive? = this[key] as? JsonPrimitive

    private fun JsonObject.str(key: String): String? = prim(key)?.takeIf { it.isString || it.longOrNull != null }?.content

    /** Numbers sometimes come as strings in this export. */
    private fun JsonObject.num(key: String): Double? = prim(key)?.let { it.doubleOrNull ?: it.content.toDoubleOrNull() }

    private fun JsonObject.long(key: String): Long? = prim(key)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }

    private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
}

/** Adidas Training exercise ids ("side_plank_oblique_crunch_l") → IronLog exercises. */
object AdidasExercises {
    private val SLUG = Regex("[a-z0-9_]+")

    /** Ids like "6xIhaZSl0LcsFgzEqqhD99" (video workouts) carry no name in the export. */
    fun isNamed(id: String): Boolean = SLUG.matches(id)

    fun side(id: String): AdidasSide? = when {
        id.endsWith("_l") -> AdidasSide.LEFT
        id.endsWith("_r") -> AdidasSide.RIGHT
        else -> null
    }

    fun base(id: String): String = if (side(id) != null) id.dropLast(2) else id

    /**
     * Library exercises (free-exercise-db names) that are the same movement. Everything else is created as a
     * bodyweight exercise named from the id.
     */
    val TO_LIBRARY: Map<String, String> = mapOf(
        "push_ups" to "Push-Up",
        "squats" to "Bodyweight Squat",
        "jumping_jacks" to "Jumping Jacks",
        "mountain_climbers" to "Mountain Climbers",
        "low_plank" to "Plank",
        "burpees" to "Burpees",
        "4_count_burpees" to "Burpees",
        "inchworms" to "Inchworm",
        "superman" to "Superman",
        "bridge" to "Butt Lift (Bridge)",
        "single_leg_bridge" to "Single Leg Glute Bridge",
        "russian_twist_hard" to "Russian Twist",
        "russian_twist_easy" to "Russian Twist",
        "triceps_dip" to "Triceps Dip",
        "bicycle_crunches" to "Bicycle Crunch",
        "reverse_crunches" to "Reverse Crunch",
        "crunches" to "Crunch",
        "sit_ups" to "Sit-Up",
        "jump_squats" to "Freehand Jump Squat",
        "childs_pose" to "Child's Pose",
        "cat_cow" to "Cat Stretch",
        "low_side_plank" to "Side Bridge",
        "push_up_side_planks" to "Push Up to Side Plank",
        "flutter_kicks" to "Flutter Kicks",
        "walking_lunges" to "Walking Lunge",
    )

    private val WORDS = mapOf(
        "sl" to "Single-Leg",
        "mod" to "Modified",
        "childs" to "Child's",
        "x" to "X",
    )

    private val PHRASES = listOf(
        "Push Ups" to "Push-Ups",
        "Push Up" to "Push-Up",
        "Up Downs" to "Up-Downs",
        "Up Down" to "Up-Down",
        "V Ups" to "V-Ups",
        "V Up" to "V-Up",
        "Sit Ups" to "Sit-Ups",
        "Pull Downs" to "Pull-Downs",
        "Push Offs" to "Push-Offs",
    )

    /** Readable name for an id: "4_count_burpees" → "4-Count Burpees", "sl_reach_foot" → "Single-Leg Reach Foot". */
    fun displayName(base: String): String {
        var name = base.split('_').filter { it.isNotEmpty() }.joinToString(" ") { w ->
            WORDS[w] ?: w.replaceFirstChar { it.uppercaseChar() }
        }
        name = name.replace(Regex("^(\\d+) Count\\b"), "$1-Count")
        PHRASES.forEach { (from, to) -> name = name.replace(Regex("\\b$from\\b"), to) }
        return name
    }

    /** The name to look up in the library first (a mapped library exercise, else the readable name). */
    fun target(base: String): String = TO_LIBRARY[base] ?: displayName(base)

    fun key(name: String): String = ExerciseSearch.normalize(name)
}

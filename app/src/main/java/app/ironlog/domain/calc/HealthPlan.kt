package app.ironlog.domain.calc

import app.ironlog.domain.model.ActivityType
import app.ironlog.domain.model.SessionKind

/** Health Connect exercise types IronLog writes (M5 block 4); mapped to the platform constants in the data layer. */
enum class HealthExercise {
    STRENGTH,
    RUNNING,
    RUNNING_TREADMILL,
    WALKING,
    HIKING,
    BIKING,
    BIKING_STATIONARY,
    ELLIPTICAL,
    ROWING_MACHINE,
    STAIR_CLIMBING_MACHINE,
    SWIMMING_POOL,
    OTHER,
}

/** How the data was recorded, for Health Connect's metadata: live in IronLog, typed in, or imported. */
enum class HealthOrigin { LIVE, MANUAL, IMPORTED }

/** A finished gym or cardio session, as read for Health Connect. Cardio totals are summed over its completed sets. */
data class SessionSummary(
    val uuid: String,
    val name: String,
    val notes: String?,
    val startedAt: Long,
    val endedAt: Long?,
    val zoneId: String,
    val kind: SessionKind,
    val updatedAt: Long,
    val imported: Boolean,
    val firstExercise: String? = null,
    val durationSec: Long? = null,
    val distanceM: Double? = null,
    val calories: Int? = null,
)

/** A finished GPS activity, as read for Health Connect. */
data class ActivitySummary(
    val id: Long,
    val uuid: String,
    val type: ActivityType,
    val startedAt: Long,
    val endedAt: Long?,
    val zoneId: String,
    val distanceM: Double,
    val notes: String?,
    val updatedAt: Long,
    val imported: Boolean,
)

/**
 * One exercise session for Health Connect, plus its distance and calories when known. [clientId] is stable (built
 * from our uuid) so edits replace the record instead of adding a second one.
 */
data class HealthItem(
    val clientId: String,
    val updatedAt: Long,
    val exercise: HealthExercise,
    val title: String,
    val notes: String?,
    val start: Long,
    val end: Long,
    val zoneId: String,
    val origin: HealthOrigin,
    val distanceM: Double? = null,
    val calories: Int? = null,
    /** GPS activity whose points become the route. */
    val activityId: Long? = null,
) {
    /** Changes whenever anything Health Connect shows changes (an edit doesn't always bump updatedAt). */
    val fingerprint: String get() = listOf(exercise, title, notes, start, end, zoneId, distanceM, calories).joinToString("|")

    val distanceId: String get() = "$clientId-d"
    val caloriesId: String get() = "$clientId-c"
}

/** What was written last time for one item. */
data class SyncedItem(val clientId: String, val version: Long, val fingerprint: String)

/** A write with the version to send: Health Connect only replaces a record when the version goes up. */
data class HealthWrite(val item: HealthItem, val version: Long)

data class HealthPlan(val write: List<HealthWrite>, val delete: List<String>)

object HealthMapping {
    private const val MIN_SESSION_MS = 60_000L

    fun sessionId(uuid: String) = "ironlog-s-$uuid"

    fun activityId(uuid: String) = "ironlog-r-$uuid"

    /** Manual cardio by machine name (seed library and Jefit names); anything else is "other workout". */
    fun cardioExercise(name: String?): HealthExercise {
        val n = name.orEmpty().lowercase()
        return when {
            "treadmill" in n -> HealthExercise.RUNNING_TREADMILL
            "elliptical" in n || "cross trainer" in n -> HealthExercise.ELLIPTICAL
            "row" in n -> HealthExercise.ROWING_MACHINE
            "stair" in n || "step mill" in n || "stepmill" in n || "climber" in n -> HealthExercise.STAIR_CLIMBING_MACHINE
            "bike" in n || "cycl" in n || "spin" in n -> HealthExercise.BIKING_STATIONARY
            "swim" in n -> HealthExercise.SWIMMING_POOL
            "walk" in n -> HealthExercise.WALKING
            "run" in n || "jog" in n -> HealthExercise.RUNNING
            else -> HealthExercise.OTHER
        }
    }

    fun forActivity(type: ActivityType) = when (type) {
        ActivityType.RUN -> HealthExercise.RUNNING
        ActivityType.WALK -> HealthExercise.WALKING
        ActivityType.HIKE -> HealthExercise.HIKING
        ActivityType.RIDE -> HealthExercise.BIKING
    }

    /**
     * Null when the session has no usable end (Health Connect needs end > start): a cardio entry without an end
     * uses its logged duration; a gym session without an end is left out rather than given a made-up length.
     */
    fun session(s: SessionSummary): HealthItem? {
        val cardio = s.kind == SessionKind.CARDIO
        val end = s.endedAt?.takeIf { it > s.startedAt }
            ?: s.durationSec?.takeIf { cardio && it > 0 }?.let { s.startedAt + it * 1000 }
            ?: return null
        return HealthItem(
            clientId = sessionId(s.uuid),
            updatedAt = s.updatedAt,
            exercise = if (cardio) cardioExercise(s.firstExercise ?: s.name) else HealthExercise.STRENGTH,
            title = s.name,
            notes = s.notes,
            start = s.startedAt,
            end = maxOf(end, s.startedAt + if (cardio) 1_000 else MIN_SESSION_MS),
            zoneId = s.zoneId,
            origin = if (s.imported) {
                HealthOrigin.IMPORTED
            } else if (cardio) {
                HealthOrigin.MANUAL
            } else {
                HealthOrigin.LIVE
            },
            distanceM = s.distanceM?.takeIf { cardio && it > 0 },
            calories = s.calories?.takeIf { cardio && it > 0 },
        )
    }

    fun activity(a: ActivitySummary): HealthItem? {
        val end = a.endedAt?.takeIf { it > a.startedAt } ?: return null
        return HealthItem(
            clientId = activityId(a.uuid),
            updatedAt = a.updatedAt,
            exercise = forActivity(a.type),
            title = a.type.label,
            notes = a.notes,
            start = a.startedAt,
            end = end,
            zoneId = a.zoneId,
            origin = if (a.imported) HealthOrigin.IMPORTED else HealthOrigin.LIVE,
            distanceM = a.distanceM.takeIf { it > 0 },
            activityId = a.id,
        )
    }

    /**
     * [send]: items in the chosen date range. [allIds]: every item that still exists, in range or not, so moving
     * the start date later never deletes what was already sent. Deleted locally = deleted in Health Connect.
     */
    fun plan(send: List<HealthItem>, allIds: Set<String>, synced: List<SyncedItem>): HealthPlan {
        val byId = synced.associateBy { it.clientId }
        val write = send.mapNotNull { item ->
            val old = byId[item.clientId]
            when {
                old == null -> HealthWrite(item, item.updatedAt)
                old.fingerprint == item.fingerprint -> null
                else -> HealthWrite(item, maxOf(item.updatedAt, old.version + 1))
            }
        }
        val delete = synced.map { it.clientId }.filter { it !in allIds }
        return HealthPlan(write, delete)
    }
}

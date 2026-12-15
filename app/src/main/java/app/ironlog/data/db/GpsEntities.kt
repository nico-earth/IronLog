package app.ironlog.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import app.ironlog.domain.model.ActivityStatus
import app.ironlog.domain.model.ActivityType

/**
 * GPS activity (SPEC §5.4). While recording, [activeSince] is the wall-clock start of the current moving
 * segment (null while paused) and [movingTimeSec] holds the moving time of the segments before it, so moving
 * time survives a process death. Summary columns are final once [status] is FINISHED.
 */
@Entity(
    tableName = "gps_activity",
    indices = [
        Index(value = ["uuid"], unique = true),
        Index("startedAt"),
        Index("status"),
        Index(value = ["importSource", "sourceId"], unique = true),
    ],
)
data class GpsActivityEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val type: ActivityType = ActivityType.RUN,
    val startedAt: Long,
    val endedAt: Long? = null,
    val zoneId: String,
    val status: ActivityStatus = ActivityStatus.RECORDING,
    val distanceM: Double = 0.0,
    val movingTimeSec: Long = 0,
    val elapsedTimeSec: Long = 0,
    val elevationGainM: Double? = null,
    val avgPaceSecPerKm: Double? = null,
    val bestKmSec: Double? = null,
    val notes: String? = null,
    /** Simplified route (Google polyline encoding) for thumbnails. */
    val polylineEncoded: String? = null,
    val activeSince: Long? = null,
    /** Current segment number; increments on every resume (F7.8). */
    val segment: Int = 0,
    /** Program day this run was started from (advances the rotation on finish, F3.4a). */
    val programDayId: Long? = null,
    val sessionId: Long? = null,
    val createdAt: Long,
    val updatedAt: Long,
    /** M5 imports: "gpx" or "adidas"; null for runs recorded here. With [sourceId] it makes re-imports add nothing. */
    val importSource: String? = null,
    val sourceId: String? = null,
    /** Like [SessionEntity.caloriesManual]. */
    val caloriesManual: Int? = null,
)

/** Raw fix (SPEC §5.4), kept for re-processing and GPX export; [accepted] = passed the GpsFilter. */
@Entity(
    tableName = "gps_point",
    foreignKeys = [ForeignKey(GpsActivityEntity::class, ["id"], ["activityId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["activityId", "t"])],
)
data class GpsPointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val activityId: Long,
    val t: Long,
    val lat: Double,
    val lon: Double,
    val altitudeM: Double? = null,
    val accuracyM: Double,
    val speedMps: Double? = null,
    val bearing: Double? = null,
    val segment: Int,
    val accepted: Boolean,
)

/** Split per km or mile (whichever the distance unit was when the run finished). */
@Entity(
    tableName = "gps_split",
    foreignKeys = [ForeignKey(GpsActivityEntity::class, ["id"], ["activityId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("activityId")],
)
data class GpsSplitEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val activityId: Long,
    val index: Int,
    val distanceM: Double,
    val durationSec: Double,
    val elevationDeltaM: Double? = null,
)

/** In-app diagnostics log for GPS tracking (F7.4a: stalls, re-subscribes, interruptions). */
@Entity(tableName = "diag_log", indices = [Index("t")])
data class DiagLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val t: Long,
    val activityId: Long? = null,
    val event: String,
    val detail: String? = null,
)

/**
 * Fastest stretch of a standard distance inside one activity (F7.14 running PRs, M5). Derived from the points, so
 * not in backups: recomputed after a restore or import ([app.ironlog.data.repo.RunRepository.backfillEfforts]).
 */
@Entity(
    tableName = "gps_best_effort",
    foreignKeys = [ForeignKey(GpsActivityEntity::class, ["id"], ["activityId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("activityId"), Index(value = ["distanceM", "durationSec"])],
)
data class GpsBestEffortEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val activityId: Long,
    val distanceM: Double,
    val durationSec: Double,
)

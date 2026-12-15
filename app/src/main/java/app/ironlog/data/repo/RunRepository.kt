package app.ironlog.data.repo

import androidx.room.withTransaction
import app.ironlog.data.backup.AutoBackupScheduler
import app.ironlog.data.db.DiagLogEntity
import app.ironlog.data.db.GpsActivityEntity
import app.ironlog.data.db.GpsBestEffortEntity
import app.ironlog.data.db.GpsDao
import app.ironlog.data.db.GpsPointEntity
import app.ironlog.data.db.GpsSplitEntity
import app.ironlog.data.db.IronLogDatabase
import app.ironlog.domain.calc.BestEfforts
import app.ironlog.domain.calc.Gpx
import app.ironlog.domain.calc.GpxTrack
import app.ironlog.domain.calc.Polyline
import app.ironlog.domain.calc.Simplify
import app.ironlog.domain.calc.TrackMath
import app.ironlog.domain.calc.TrackPoint
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.ActivityStatus
import app.ironlog.domain.model.ActivityType
import app.ironlog.domain.model.DistanceUnit
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

/**
 * GPS activities (SPEC F7). All writes are transactions; points are appended in batches by the live
 * [app.ironlog.service.RunController] (every 10 points / 15 s, and on pause/stop: F7.9).
 */
@Singleton
class RunRepository @Inject constructor(
    private val db: IronLogDatabase,
    private val dao: GpsDao,
    private val programs: ProgramRepository,
    private val time: TimeSource,
    private val autoBackup: AutoBackupScheduler = AutoBackupScheduler.None,
) {
    val finished: Flow<List<GpsActivityEntity>> = dao.observeFinished()
    val unfinishedFlow: Flow<GpsActivityEntity?> = dao.observeUnfinished()
    val diagnostics = dao.observeDiag()
    val runEfforts = dao.observeRunEfforts()

    fun observeEfforts(id: Long) = dao.observeEfforts(id)

    suspend fun unfinished(): GpsActivityEntity? = dao.unfinished()

    /** What the next one most likely is: the type of the last one, a run when there is none. */
    suspend fun lastType(): ActivityType = dao.lastType() ?: ActivityType.RUN

    suspend fun get(id: Long) = dao.getActivity(id)

    fun observe(id: Long) = dao.observeActivity(id)

    fun observeSplits(id: Long) = dao.observeSplits(id)

    suspend fun points(id: Long) = dao.pointsOf(id)

    /** Starts recording. Only one unfinished activity at a time: an existing one is returned instead. */
    suspend fun create(type: ActivityType, programDayId: Long?): GpsActivityEntity = db.withTransaction {
        dao.unfinished()?.let { return@withTransaction it }
        val now = time.now()
        val a = GpsActivityEntity(
            uuid = UUID.randomUUID().toString(),
            type = type,
            startedAt = now,
            zoneId = time.zone().id,
            activeSince = now,
            programDayId = programDayId,
            createdAt = now,
            updatedAt = now,
        )
        a.copy(id = dao.insertActivity(a))
    }

    /** Batch flush from the recorder: raw points plus the live distance (one transaction). */
    suspend fun append(activityId: Long, points: List<GpsPointEntity>, distanceM: Double) = db.withTransaction {
        if (points.isNotEmpty()) dao.insertPoints(points)
        val a = dao.getActivity(activityId) ?: return@withTransaction
        dao.updateActivity(a.copy(distanceM = distanceM, updatedAt = time.now()))
    }

    suspend fun pause(activityId: Long, at: Long = time.now()) = update(activityId) { a ->
        val since = a.activeSince ?: return@update a
        a.copy(status = ActivityStatus.PAUSED, activeSince = null, movingTimeSec = a.movingTimeSec + (at - since).coerceAtLeast(0) / 1000)
    }

    /** New segment (F7.8): the distance doesn't bridge the pause. */
    suspend fun resume(activityId: Long, at: Long = time.now()) = update(activityId) { a ->
        if (a.activeSince != null) a else a.copy(status = ActivityStatus.RECORDING, activeSince = at, segment = a.segment + 1)
    }

    /**
     * After a process death (F7.9): the clock stopped at the last stored point, not now, so the dead time
     * isn't counted as moving time. Leaves the activity PAUSED, ready for Resume or Finish.
     */
    suspend fun closeInterrupted(activityId: Long) = db.withTransaction {
        val a = dao.getActivity(activityId) ?: return@withTransaction null
        val since = a.activeSince
        val updated = if (since == null) {
            a
        } else {
            val lastT = dao.pointsOf(activityId).lastOrNull()?.t ?: since
            a.copy(
                status = ActivityStatus.PAUSED,
                activeSince = null,
                movingTimeSec = a.movingTimeSec + (lastT - since).coerceAtLeast(0) / 1000,
                updatedAt = time.now(),
            )
        }
        dao.updateActivity(updated)
        updated
    }

    /** Ends the activity: summary from the accepted points, splits per [unit], route thumbnail, program day (F3.4a). */
    suspend fun finish(activityId: Long, unit: DistanceUnit, at: Long = time.now()): GpsActivityEntity? {
        val result = db.withTransaction {
            val a0 = dao.getActivity(activityId) ?: return@withTransaction null
            val a = a0.activeSince?.let { since -> a0.copy(movingTimeSec = a0.movingTimeSec + (at - since).coerceAtLeast(0) / 1000) } ?: a0
            val track = dao.pointsOf(activityId).filter { it.accepted }.map { it.toTrackPoint() }
            val stats = TrackMath.stats(track, Units.splitMeters(unit), movingSecOverride = a.movingTimeSec.toDouble())
            dao.deleteSplits(activityId)
            dao.insertSplits(
                stats.splits.map {
                    GpsSplitEntity(
                        activityId = activityId,
                        index = it.index,
                        distanceM = it.distanceM,
                        durationSec = it.durationSec,
                        elevationDeltaM = it.elevationDeltaM
                    )
                }
            )
            val done = a.copy(
                status = ActivityStatus.FINISHED,
                endedAt = at,
                activeSince = null,
                distanceM = stats.distanceM,
                elapsedTimeSec = (at - a.startedAt) / 1000,
                elevationGainM = stats.elevationGainM,
                avgPaceSecPerKm = stats.avgPaceSecPerKm,
                bestKmSec = stats.bestKmSec,
                polylineEncoded = encodeRoute(track),
                updatedAt = time.now(),
            )
            dao.updateActivity(done)
            saveEfforts(activityId, track)
            done
        }
        result?.let {
            programs.advanceIfCurrent(it.programDayId)
            autoBackup.dataChanged()
        }
        return result
    }

    /**
     * Imports one GPX track as a finished activity (M5): every point kept as accepted (the recording device already
     * filtered it), summary, splits, route and best efforts in one transaction. Moving time = time between points
     * of the same segment, so a watch's auto-pause gaps (separate segments) don't count.
     */
    suspend fun importTrack(
        track: GpxTrack,
        type: ActivityType,
        unit: DistanceUnit,
        source: String,
        sourceId: String,
        zoneId: String = time.zone().id,
        /** false for bulk imports, which tell auto-backup once at the end. */
        notifyBackup: Boolean = true,
    ): ImportOutcome {
        if (!track.timed) return ImportOutcome.NoTimes
        val pts = track.points.sortedBy { it.t }
        if (pts.size < 2) return ImportOutcome.Empty
        val outcome = db.withTransaction {
            if (dao.bySource(source, sourceId) != null) return@withTransaction ImportOutcome.Duplicate
            val stats = TrackMath.stats(pts, Units.splitMeters(unit))
            val now = time.now()
            val a = GpsActivityEntity(
                uuid = UUID.randomUUID().toString(),
                type = type,
                startedAt = pts.first().t,
                endedAt = pts.last().t,
                zoneId = zoneId,
                status = ActivityStatus.FINISHED,
                distanceM = stats.distanceM,
                movingTimeSec = stats.movingSec.toLong(),
                elapsedTimeSec = (pts.last().t - pts.first().t) / 1000,
                elevationGainM = stats.elevationGainM,
                avgPaceSecPerKm = stats.avgPaceSecPerKm,
                bestKmSec = stats.bestKmSec,
                notes = track.name,
                polylineEncoded = encodeRoute(pts),
                segment = pts.maxOf { it.segment },
                createdAt = now,
                updatedAt = now,
                importSource = source,
                sourceId = sourceId,
            )
            val id = dao.insertActivity(a)
            dao.insertPoints(
                pts.map {
                    GpsPointEntity(
                        activityId = id,
                        t = it.t,
                        lat = it.lat,
                        lon = it.lon,
                        altitudeM = it.altitudeM,
                        accuracyM = 0.0,
                        segment = it.segment,
                        accepted = true,
                    )
                },
            )
            dao.insertSplits(
                stats.splits.map {
                    GpsSplitEntity(
                        activityId = id,
                        index = it.index,
                        distanceM = it.distanceM,
                        durationSec = it.durationSec,
                        elevationDeltaM = it.elevationDeltaM,
                    )
                },
            )
            saveEfforts(id, pts)
            ImportOutcome.Added(id)
        }
        if (outcome is ImportOutcome.Added && notifyBackup) autoBackup.dataChanged()
        return outcome
    }

    /** Fills in best efforts that are missing (after the v7 upgrade, a restore or an import). Returns how many runs. */
    suspend fun backfillEfforts(): Int {
        val ids = dao.missingEfforts()
        ids.forEach { id ->
            db.withTransaction {
                val track = dao.pointsOf(id).filter { it.accepted }.map { it.toTrackPoint() }
                saveEfforts(id, track)
            }
        }
        return ids.size
    }

    private suspend fun saveEfforts(activityId: Long, track: List<TrackPoint>) {
        dao.deleteEfforts(activityId)
        val efforts = BestEfforts.compute(track)
        if (efforts.isNotEmpty()) {
            dao.insertEfforts(
                efforts.map {
                    GpsBestEffortEntity(activityId = activityId, distanceM = it.distanceM, durationSec = it.durationSec)
                }
            )
        }
    }

    /** Recomputes splits in another unit (when the distance unit changes) without touching anything else. */
    suspend fun resplit(activityId: Long, unit: DistanceUnit) = db.withTransaction {
        val track = dao.pointsOf(activityId).filter { it.accepted }.map { it.toTrackPoint() }
        val splits = TrackMath.splits(TrackMath.timeline(track), Units.splitMeters(unit))
        dao.deleteSplits(activityId)
        dao.insertSplits(
            splits.map {
                GpsSplitEntity(
                    activityId = activityId,
                    index = it.index,
                    distanceM = it.distanceM,
                    durationSec = it.durationSec,
                    elevationDeltaM = it.elevationDeltaM
                )
            }
        )
    }

    /** Discard an unfinished run or delete a finished one (UI confirms). Points and splits cascade. */
    suspend fun delete(activityId: Long) {
        val finished = dao.getActivity(activityId)?.status == ActivityStatus.FINISHED
        dao.deleteActivity(activityId)
        if (finished) autoBackup.dataChanged() // Health Connect deletes it too (M5)
    }

    suspend fun setNotes(activityId: Long, notes: String) = update(activityId) { it.copy(notes = notes.ifBlank { null }) }

    suspend fun setType(activityId: Long, type: ActivityType) {
        update(activityId) { it.copy(type = type) }
        autoBackup.dataChanged()
    }

    suspend fun gpx(activityId: Long): String? {
        val a = dao.getActivity(activityId) ?: return null
        val track = dao.pointsOf(activityId).filter { it.accepted }.map { it.toTrackPoint() }
        return Gpx.write("${a.type.label} ${java.time.Instant.ofEpochMilli(a.startedAt)}", a.type.label, track)
    }

    suspend fun log(event: String, detail: String? = null, activityId: Long? = null) {
        dao.insertDiag(DiagLogEntity(t = time.now(), activityId = activityId, event = event, detail = detail))
        dao.pruneDiag(time.now() - DIAG_KEEP_MS)
    }

    suspend fun clearDiagnostics() = dao.clearDiag()

    private suspend fun update(id: Long, f: (GpsActivityEntity) -> GpsActivityEntity) = db.withTransaction {
        val a = dao.getActivity(id) ?: return@withTransaction
        val n = f(a)
        if (n != a) dao.updateActivity(n.copy(updatedAt = time.now()))
    }

    companion object {
        private const val DIAG_KEEP_MS = 30L * 24 * 3600 * 1000
        private const val THUMB_TOLERANCE_M = 8.0

        fun encodeRoute(track: List<TrackPoint>): String? =
            track.takeIf {
                it.size >= 2
            }?.let { Polyline.encode(Simplify.douglasPeucker(it, THUMB_TOLERANCE_M).map { p -> p.lat to p.lon }) }
    }
}

/** Result of importing one track. */
sealed interface ImportOutcome {
    data class Added(val activityId: Long) : ImportOutcome

    /** Already imported (same source and id). */
    data object Duplicate : ImportOutcome

    /** Some points have no time (a planned route, not a recording). */
    data object NoTimes : ImportOutcome

    data object Empty : ImportOutcome
}

fun GpsPointEntity.toTrackPoint() = TrackPoint(t, lat, lon, segment, altitudeM)

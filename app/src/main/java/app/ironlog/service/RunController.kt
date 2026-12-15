package app.ironlog.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import app.ironlog.data.db.GpsActivityEntity
import app.ironlog.data.db.GpsPointEntity
import app.ironlog.data.repo.RunRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.TimeSource
import app.ironlog.data.repo.toTrackPoint
import app.ironlog.domain.calc.Fix
import app.ironlog.domain.calc.LiveTrack
import app.ironlog.domain.calc.Pace
import app.ironlog.domain.calc.TrackMath
import app.ironlog.domain.calc.TrackPoint
import app.ironlog.domain.calc.Units
import app.ironlog.domain.model.ActivityStatus
import app.ironlog.domain.model.ActivityType
import app.ironlog.domain.model.DistanceUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class RunStatus { RECORDING, PAUSED, AUTO_PAUSED }

/** The live run (S17, notification). Wall-clock times, same as the activity row. */
data class LiveRun(
    val activityId: Long,
    val type: ActivityType,
    val startedAt: Long,
    val status: RunStatus,
    /** Moving time of the segments before the current one. */
    val movingSecBase: Long,
    /** Start of the current moving segment, null while paused. */
    val activeSince: Long?,
    val segment: Int,
    val distanceM: Double,
    val currentPaceSecPerKm: Double?,
    val route: List<TrackPoint>,
    val lastFixAt: Long?,
    val accuracyM: Double?,
    val acceptedFixes: Int,
    val totalFixes: Int,
    /** Moving time when the current km/mile split started. */
    val splitStartSec: Long = 0,
) {
    fun movingSec(now: Long): Long = movingSecBase + (activeSince?.let { (now - it).coerceAtLeast(0) / 1000 } ?: 0)

    fun avgPaceSecPerKm(now: Long): Double? = Pace.secPerKm(movingSec(now).toDouble(), distanceM)
}

/** Spoken every km or mile (F7.12). */
data class SplitCue(val number: Int, val unit: DistanceUnit, val totalSec: Long, val splitSec: Long, val avgPaceSecPerKm: Double?)

/**
 * Single source of truth for GPS recording (SPEC F7). The UI calls start/pause/resume/finish; the
 * [RunTrackingService] feeds fixes into [onFix] and mirrors [state] in its notification. Points are buffered
 * and flushed to Room every 10 points or 15 s and on pause/stop (F7.9), so a process death loses at most 15 s.
 */
@Singleton
class RunController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repo: RunRepository,
    private val settings: SettingsRepository,
    private val time: TimeSource,
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow<LiveRun?>(null)
    val state: StateFlow<LiveRun?> = _state.asStateFlow()
    private val _cues = MutableSharedFlow<SplitCue>(extraBufferCapacity = 4)
    val cues: SharedFlow<SplitCue> = _cues

    private var track: LiveTrack? = null
    private val buffer = mutableListOf<GpsPointEntity>()
    private var lastFlushAt = 0L
    private var lastSplitMovingSec = 0L
    private var splitsAnnounced = 0

    /** Starts recording (F7.1). Must be called while the app is in the foreground (location FGS rule). */
    suspend fun start(type: ActivityType, programDayId: Long?): Long = mutex.withLock {
        _state.value?.let { return@withLock it.activityId }
        val a = repo.create(type, programDayId)
        attach(a, emptyList())
        repo.log("Run started", "type=${type.name}", a.id)
        startService()
        a.id
    }

    /** Re-attaches to an interrupted run (F7.9 "Resume"): closes the dead time, then starts a new segment. */
    suspend fun resumeInterrupted(activityId: Long): Boolean = mutex.withLock {
        if (_state.value != null) return@withLock true
        val closed = repo.closeInterrupted(activityId) ?: return@withLock false
        repo.resume(activityId)
        val a = repo.get(activityId) ?: return@withLock false
        val accepted = repo.points(activityId).filter { it.accepted }.map { it.toTrackPoint() }
        attach(a, accepted)
        repo.log("Interrupted run resumed", "at %.2f km".format(closed.distanceM / 1000), activityId)
        startService()
        true
    }

    private suspend fun attach(a: GpsActivityEntity, accepted: List<TrackPoint>) {
        track = LiveTrack(a.type, accepted)
        buffer.clear()
        lastFlushAt = time.now()
        val split = Units.splitMeters(settings.current().unitDistance)
        splitsAnnounced = LiveTrack.splitIndex(track!!.distanceM, split)
        // After a recovery the current split started at the last km/mi boundary, not now: rebuild it from the track.
        lastSplitMovingSec = if (splitsAnnounced == 0) {
            0
        } else {
            TrackMath.splits(TrackMath.timeline(accepted), split).take(splitsAnnounced).sumOf { it.durationSec }.toLong()
                .coerceAtMost(a.movingTimeSec)
        }
        _state.value = LiveRun(
            activityId = a.id,
            type = a.type,
            startedAt = a.startedAt,
            status = if (a.status == ActivityStatus.PAUSED) RunStatus.PAUSED else RunStatus.RECORDING,
            movingSecBase = a.movingTimeSec,
            activeSince = a.activeSince,
            segment = a.segment,
            distanceM = track!!.distanceM,
            currentPaceSecPerKm = null,
            route = accepted,
            lastFixAt = null,
            accuracyM = null,
            acceptedFixes = accepted.size,
            totalFixes = accepted.size,
            splitStartSec = lastSplitMovingSec,
        )
    }

    suspend fun onFix(fix: Fix) = mutex.withLock {
        val s = _state.value ?: return@withLock
        val t = track ?: return@withLock
        val now = time.now()
        when (s.status) {
            RunStatus.PAUSED -> return@withLock
            RunStatus.AUTO_PAUSED -> {
                t.observe(fix) // only feeds the speed rule; the point is not stored
                if (t.shouldAutoResume()) resumeLocked(auto = true)
                _state.value = _state.value?.copy(lastFixAt = fix.t, accuracyM = fix.accuracyM)
                return@withLock
            }
            RunStatus.RECORDING -> Unit
        }
        val accepted = t.add(fix, s.segment)
        buffer += GpsPointEntity(
            activityId = s.activityId,
            t = fix.t,
            lat = fix.lat,
            lon = fix.lon,
            altitudeM = fix.altitudeM,
            accuracyM = fix.accuracyM,
            speedMps = fix.speedMps,
            bearing = fix.bearing,
            segment = s.segment,
            accepted = accepted,
        )
        var next = s.copy(
            lastFixAt = fix.t,
            accuracyM = fix.accuracyM,
            totalFixes = s.totalFixes + 1,
            currentPaceSecPerKm = t.currentPaceSecPerKm(fix.t),
        )
        if (accepted) next = next.copy(distanceM = t.distanceM, route = t.route, acceptedFixes = s.acceptedFixes + 1)
        _state.value = next
        if (accepted) checkSplit(next, now)
        if (buffer.size >= FLUSH_POINTS || now - lastFlushAt >= FLUSH_MS) flushLocked()
        if (settings.current().gpsAutoPause && t.shouldAutoPause(fix.t)) pauseLocked(auto = true)
    }

    private suspend fun checkSplit(s: LiveRun, now: Long) {
        val unit = settings.current().unitDistance
        val index = LiveTrack.splitIndex(s.distanceM, Units.splitMeters(unit))
        if (index > splitsAnnounced) {
            splitsAnnounced = index
            val moving = s.movingSec(now)
            _cues.tryEmit(SplitCue(index, unit, moving, moving - lastSplitMovingSec, s.avgPaceSecPerKm(now)))
            lastSplitMovingSec = moving
            _state.value = _state.value?.copy(splitStartSec = moving)
        }
    }

    /** Periodic flush (the service calls this every few seconds so a quiet GPS still persists the buffer). */
    suspend fun flush() = mutex.withLock { flushLocked() }

    private suspend fun flushLocked() {
        val s = _state.value ?: return
        val batch = buffer.toList()
        buffer.clear()
        lastFlushAt = time.now()
        repo.append(s.activityId, batch, s.distanceM)
    }

    suspend fun pause() = mutex.withLock { pauseLocked(auto = false) }

    suspend fun resume() = mutex.withLock { resumeLocked(auto = false) }

    suspend fun togglePause() = mutex.withLock {
        if (_state.value?.status == RunStatus.RECORDING) pauseLocked(auto = false) else resumeLocked(auto = false)
    }

    private suspend fun pauseLocked(auto: Boolean) {
        val s = _state.value ?: return
        if (s.status != RunStatus.RECORDING) {
            if (!auto && s.status == RunStatus.AUTO_PAUSED) _state.value = s.copy(status = RunStatus.PAUSED)
            return
        }
        flushLocked()
        val now = time.now()
        repo.pause(s.activityId, now)
        _state.value = s.copy(
            status = if (auto) RunStatus.AUTO_PAUSED else RunStatus.PAUSED,
            movingSecBase = s.movingSec(now),
            activeSince = null,
            currentPaceSecPerKm = null,
        )
        repo.log(if (auto) "Auto-paused" else "Paused", null, s.activityId)
    }

    private suspend fun resumeLocked(auto: Boolean) {
        val s = _state.value ?: return
        if (s.status == RunStatus.RECORDING) return
        val now = time.now()
        repo.resume(s.activityId, now)
        track?.resetAutoPause()
        _state.value = s.copy(status = RunStatus.RECORDING, activeSince = now, segment = s.segment + 1)
        repo.log(if (auto) "Auto-resumed" else "Resumed", null, s.activityId)
    }

    /** Stop → summary (F7.10). Returns the finished activity id. */
    suspend fun finish(): Long? = mutex.withLock {
        val s = _state.value ?: return@withLock null
        flushLocked()
        repo.finish(s.activityId, settings.current().unitDistance)
        repo.log("Run finished", "%.2f km".format(s.distanceM / 1000), s.activityId)
        clear()
        s.activityId
    }

    /** Discard the live run (UI confirms: destructive). */
    suspend fun discard() = mutex.withLock {
        val s = _state.value ?: return@withLock
        repo.delete(s.activityId)
        repo.log("Run discarded", null, s.activityId)
        clear()
    }

    /** Recovery dialog "Finish" for a run whose process died (F7.9): no service needed. */
    suspend fun finishInterrupted(activityId: Long): Long? {
        repo.closeInterrupted(activityId) ?: return null
        repo.finish(activityId, settings.current().unitDistance, at = repo.points(activityId).lastOrNull()?.t ?: time.now())
        repo.log("Interrupted run finished", null, activityId)
        return activityId
    }

    suspend fun discardInterrupted(activityId: Long) {
        repo.delete(activityId)
        repo.log("Interrupted run discarded", null, activityId)
    }

    private fun clear() {
        track = null
        buffer.clear()
        _state.value = null
    }

    private fun startService() {
        ContextCompat.startForegroundService(context, Intent(context, RunTrackingService::class.java))
    }

    companion object {
        const val FLUSH_POINTS = 10
        const val FLUSH_MS = 15_000L
    }
}

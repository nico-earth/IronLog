package app.ironlog.domain.calc

import app.ironlog.domain.model.ActivityType

/**
 * Incremental state of a run being recorded (SPEC F7.6–F7.8), pure so it can be unit-tested: the point
 * filter, distance (same rules as [TrackMath.timeline]: no distance across pauses or gaps > 60 s), the rolling
 * 30 s pace, split crossings and the auto-pause speed rule.
 */
class LiveTrack(type: ActivityType, restored: List<TrackPoint> = emptyList()) {
    private val filter = GpsFilter(type.maxSpeedMps)
    private val recent = ArrayDeque<Pair<Long, Double>>()
    private var lowSpeedSince: Long? = null
    private var lastFix: Fix? = null

    var distanceM: Double = TrackMath.distance(restored)
        private set

    /** Accepted points, oldest first (the live map). */
    var route: List<TrackPoint> = restored
        private set

    /**
     * Feeds one fix of [segment]. Returns whether it was accepted. Distance only grows between accepted
     * points of the same segment less than [TrackMath.GAP_MS] apart.
     */
    fun add(fix: Fix, segment: Int): Boolean {
        observe(fix)
        if (!filter.accept(fix, segment)) return false
        val p = TrackPoint(fix.t, fix.lat, fix.lon, segment, fix.altitudeM)
        val prev = route.lastOrNull()
        if (prev != null && prev.segment == segment && p.t - prev.t <= TrackMath.GAP_MS) distanceM += Geo.distance(prev, p)
        if (prev == null || prev.segment != segment) recent.clear()
        route = route + p
        recent.addLast(p.t to distanceM)
        while (recent.size > 2 && recent.first().first < p.t - WINDOW_KEEP_MS) recent.removeFirst()
        return true
    }

    /** Pace over the last 30 s of accepted fixes in this segment; null when standing still or no fix for 10 s. */
    fun currentPaceSecPerKm(now: Long): Double? {
        val end = recent.lastOrNull() ?: return null
        if (now - end.first > STALE_MS) return null
        val start = recent.lastOrNull { it.first <= end.first - WINDOW_MS } ?: recent.first()
        return Pace.secPerKm((end.first - start.first) / 1000.0, end.second - start.second)
    }

    /** Auto-pause (F7.8 SHOULD): true once the speed has stayed under 0.5 m/s for 10 s. */
    fun shouldAutoPause(now: Long): Boolean = lowSpeedSince?.let { now - it >= AUTO_PAUSE_MS } ?: false

    /** Auto-resume once moving clearly again (> 1 m/s). */
    fun shouldAutoResume(): Boolean = lastSpeed > RESUME_SPEED_MPS

    fun resetAutoPause() {
        lowSpeedSince = null
    }

    private var lastSpeed = 0.0

    /** Updates only the speed rule (used while auto-paused, when fixes aren't recorded). */
    fun observe(fix: Fix) {
        val prev = lastFix
        lastFix = fix
        val derived = if (prev != null && fix.t > prev.t) {
            Geo.distance(prev.lat, prev.lon, fix.lat, fix.lon) / ((fix.t - prev.t) / 1000.0)
        } else {
            null
        }
        lastSpeed = fix.speedMps ?: derived ?: 0.0
        if (lastSpeed < GpsFilter.STATIONARY_SPEED_MPS) {
            if (lowSpeedSince == null) lowSpeedSince = fix.t
        } else {
            lowSpeedSince = null
        }
    }

    companion object {
        private const val WINDOW_MS = 30_000L
        private const val WINDOW_KEEP_MS = 60_000L
        private const val STALE_MS = 10_000L
        private const val AUTO_PAUSE_MS = 10_000L
        private const val RESUME_SPEED_MPS = 1.0

        /** Index of the split [distanceM] is in (0 for the first km/mile). */
        fun splitIndex(distanceM: Double, splitM: Double): Int = (distanceM / splitM).toInt()
    }
}

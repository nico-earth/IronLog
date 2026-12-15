package app.ironlog.domain.calc

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/** One location fix as delivered by a provider (SPEC §5.4 gps_point, before filtering). */
data class Fix(
    val t: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Double,
    val altitudeM: Double? = null,
    val speedMps: Double? = null,
    val bearing: Double? = null,
)

/** An accepted fix with its pause segment: what distance, splits and the map are computed from. */
data class TrackPoint(val t: Long, val lat: Double, val lon: Double, val segment: Int, val altitudeM: Double? = null)

object Geo {
    private const val EARTH_RADIUS_M = 6_371_008.8

    /** Haversine distance in meters (F7.6). */
    fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * EARTH_RADIUS_M * atan2(sqrt(a), sqrt(1 - a))
    }

    fun distance(a: TrackPoint, b: TrackPoint) = distance(a.lat, a.lon, b.lat, b.lon)
}

/**
 * Point filter (SPEC F7.6), stateful but pure: feed fixes in time order with the current pause segment.
 * Rejects fixes that are inaccurate (> 25 m), duplicate or out of order, imply an impossible speed for the
 * activity, or move less than the jitter threshold (half the accuracy, at least 2 m). Rejected jitter doesn't
 * move the reference point, so slow real movement still adds up once it clears the threshold. When the
 * provider reports standing still, a fix has to move more than 2.5 × its accuracy (Doppler speed is reliable at a standstill).
 */
class GpsFilter(private val maxSpeedMps: Double) {
    private var last: Fix? = null
    private var lastSegment = Int.MIN_VALUE

    fun accept(f: Fix, segment: Int): Boolean {
        if (f.accuracyM > MAX_ACCURACY_M || f.accuracyM.isNaN()) return false
        val prev = last
        if (prev == null || segment != lastSegment) return take(f, segment)
        if (f.t <= prev.t) return false
        val d = Geo.distance(prev.lat, prev.lon, f.lat, f.lon)
        val dt = (f.t - prev.t) / MS
        if (d / dt > maxSpeedMps) return false
        val stationary = f.speedMps != null && f.speedMps < STATIONARY_SPEED_MPS
        val jitter = if (stationary) {
            max(MIN_JITTER_M, f.accuracyM * STATIONARY_FACTOR)
        } else {
            max(MIN_JITTER_M, min(f.accuracyM, prev.accuracyM) / 2)
        }
        if (d < jitter) return false
        return take(f, segment)
    }

    private fun take(f: Fix, segment: Int): Boolean {
        last = f
        lastSegment = segment
        return true
    }

    companion object {
        const val MAX_ACCURACY_M = 25.0
        const val MIN_JITTER_M = 2.0
        const val STATIONARY_SPEED_MPS = 0.5
        private const val STATIONARY_FACTOR = 2.5
        private const val MS = 1000.0
    }
}

/** Cumulative moving time and distance at an accepted point. */
data class Sample(val movingSec: Double, val distanceM: Double, val altitudeM: Double?)

data class Split(val index: Int, val distanceM: Double, val durationSec: Double, val elevationDeltaM: Double?)

/** Summary of a track (F7.10). */
data class TrackStats(
    val distanceM: Double,
    val movingSec: Double,
    val splits: List<Split>,
    val bestKmSec: Double?,
    val elevationGainM: Double?,
) {
    val avgPaceSecPerKm: Double? get() = Pace.secPerKm(movingSec, distanceM)
}

object TrackMath {
    /** F7.4a: a gap without fixes longer than this isn't bridged with a straight line. */
    const val GAP_MS = 60_000L
    private const val ALT_WINDOW = 5
    private const val CLIMB_THRESHOLD_M = 3.0
    const val KM = 1000.0

    /**
     * Cumulative moving time and distance per point. Time and distance only accrue between consecutive points
     * of the same segment (pauses don't count); across a gap > [GAP_MS] the time counts (the clock was
     * running) but the distance doesn't.
     */
    fun timeline(points: List<TrackPoint>): List<Sample> {
        val alt = smoothedAltitudes(points)
        var moving = 0.0
        var dist = 0.0
        return points.mapIndexed { i, p ->
            if (i > 0) {
                val prev = points[i - 1]
                if (prev.segment == p.segment && p.t > prev.t) {
                    moving += (p.t - prev.t) / 1000.0
                    if (p.t - prev.t <= GAP_MS) dist += Geo.distance(prev, p)
                }
            }
            Sample(moving, dist, alt[i])
        }
    }

    fun distance(points: List<TrackPoint>): Double = timeline(points).lastOrNull()?.distanceM ?: 0.0

    fun stats(points: List<TrackPoint>, splitM: Double = KM, movingSecOverride: Double? = null): TrackStats {
        val tl = timeline(points)
        val last = tl.lastOrNull()
        return TrackStats(
            distanceM = last?.distanceM ?: 0.0,
            movingSec = movingSecOverride ?: last?.movingSec ?: 0.0,
            splits = splits(tl, splitM),
            bestKmSec = bestEffortSec(tl, KM),
            elevationGainM = elevationGain(tl),
        )
    }

    /** Full splits of [splitM] plus the remainder (SPEC §5.4 gps_split), times interpolated at each boundary. */
    fun splits(tl: List<Sample>, splitM: Double): List<Split> {
        if (tl.size < 2) return emptyList()
        val out = mutableListOf<Split>()
        var startTime = 0.0
        var startAlt = tl.first().altitudeM
        var boundary = splitM
        for (i in 1 until tl.size) {
            val a = tl[i - 1]
            val b = tl[i]
            while (b.distanceM >= boundary && b.distanceM > a.distanceM) {
                val f = (boundary - a.distanceM) / (b.distanceM - a.distanceM)
                val time = a.movingSec + f * (b.movingSec - a.movingSec)
                val alt = interpolate(a.altitudeM, b.altitudeM, f)
                out += Split(out.size, splitM, time - startTime, delta(startAlt, alt))
                startTime = time
                startAlt = alt
                boundary += splitM
            }
        }
        val end = tl.last()
        val rest = end.distanceM - (boundary - splitM)
        if (rest > 1.0) out += Split(out.size, rest, end.movingSec - startTime, delta(startAlt, end.altitudeM))
        return out
    }

    /** Fastest [meters] anywhere in the track (best km, F7.10 / F7.14), or null if the track is shorter. */
    fun bestEffortSec(tl: List<Sample>, meters: Double): Double? {
        if (tl.isEmpty() || tl.last().distanceM < meters) return null
        var best = Double.MAX_VALUE
        var i = 0
        for (j in tl.indices) {
            val target = tl[j].distanceM - meters
            if (target < 0) continue
            while (i + 1 < j && tl[i + 1].distanceM <= target) i++
            val a = tl[i]
            val b = tl[i + 1]
            val f = if (b.distanceM > a.distanceM) ((target - a.distanceM) / (b.distanceM - a.distanceM)).coerceIn(0.0, 1.0) else 0.0
            val start = a.movingSec + f * (b.movingSec - a.movingSec)
            best = min(best, tl[j].movingSec - start)
        }
        return best.takeIf { it < Double.MAX_VALUE && it > 0 }
    }

    /** Climb from GPS altitude (approximate, F7.10): smoothed, counting rises of at least 3 m. */
    fun elevationGain(tl: List<Sample>): Double? {
        val alts = tl.mapNotNull { it.altitudeM }
        if (alts.size < 2) return null
        var gain = 0.0
        var ref = alts.first()
        for (a in alts) {
            if (a - ref >= CLIMB_THRESHOLD_M) {
                gain += a - ref
                ref = a
            } else if (a < ref) {
                ref = a
            }
        }
        return gain
    }

    /** Current pace (F7.7): over the last [windowSec] of moving time; null when not moving. */
    fun rollingPaceSecPerKm(tl: List<Sample>, windowSec: Double = 30.0): Double? {
        val end = tl.lastOrNull() ?: return null
        val start = tl.lastOrNull { it.movingSec <= end.movingSec - windowSec } ?: tl.first()
        return Pace.secPerKm(end.movingSec - start.movingSec, end.distanceM - start.distanceM)
    }

    private fun smoothedAltitudes(points: List<TrackPoint>): List<Double?> = points.indices.map { i ->
        if (points[i].altitudeM == null) return@map null
        val from = max(0, i - ALT_WINDOW / 2)
        val to = min(points.lastIndex, i + ALT_WINDOW / 2)
        (from..to).mapNotNull { points[it].altitudeM }.average()
    }

    private fun interpolate(a: Double?, b: Double?, f: Double) = if (a != null && b != null) a + f * (b - a) else b ?: a

    private fun delta(from: Double?, to: Double?) = if (from != null && to != null) to - from else null
}

object Pace {
    /** Seconds per km, or null below a meaningful distance (10 m). */
    fun secPerKm(seconds: Double, meters: Double): Double? = if (meters < 10 || seconds <= 0) null else seconds / meters * 1000.0

    /** km/h, or null without distance or time. */
    fun kmh(seconds: Double, meters: Double): Double? = if (meters <= 0 || seconds <= 0) null else meters / seconds * 3.6
}

/** Douglas-Peucker simplification with a tolerance in meters (route thumbnails). */
object Simplify {
    fun douglasPeucker(points: List<TrackPoint>, toleranceM: Double): List<TrackPoint> {
        if (points.size < 3) return points
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.lastIndex] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to points.lastIndex)
        while (stack.isNotEmpty()) {
            val (s, e) = stack.removeLast()
            var maxD = 0.0
            var idx = -1
            for (i in s + 1 until e) {
                val d = perpendicular(points[i], points[s], points[e])
                if (d > maxD) {
                    maxD = d
                    idx = i
                }
            }
            if (idx >= 0 && maxD > toleranceM) {
                keep[idx] = true
                stack.addLast(s to idx)
                stack.addLast(idx to e)
            }
        }
        return points.filterIndexed { i, _ -> keep[i] }
    }

    /** Distance from [p] to segment [a]–[b] on a local equirectangular projection (fine at route scale). */
    private fun perpendicular(p: TrackPoint, a: TrackPoint, b: TrackPoint): Double {
        val k = cos(Math.toRadians(a.lat)) * METERS_PER_DEG
        val ax = 0.0
        val ay = 0.0
        val bx = (b.lon - a.lon) * k
        val by = (b.lat - a.lat) * METERS_PER_DEG
        val px = (p.lon - a.lon) * k
        val py = (p.lat - a.lat) * METERS_PER_DEG
        val len2 = bx * bx + by * by
        val t = if (len2 == 0.0) 0.0 else ((px - ax) * bx + (py - ay) * by) / len2
        val cx = ax + t.coerceIn(0.0, 1.0) * bx
        val cy = ay + t.coerceIn(0.0, 1.0) * by
        return sqrt((px - cx) * (px - cx) + (py - cy) * (py - cy))
    }

    private const val METERS_PER_DEG = 111_320.0
}

/** Google encoded polyline (precision 5) for compact route storage. */
object Polyline {
    private const val FACTOR = 1e5

    fun encode(points: List<Pair<Double, Double>>): String {
        val sb = StringBuilder()
        var lastLat = 0L
        var lastLon = 0L
        for ((lat, lon) in points) {
            val la = (lat * FACTOR).roundToLong()
            val lo = (lon * FACTOR).roundToLong()
            encodeValue(la - lastLat, sb)
            encodeValue(lo - lastLon, sb)
            lastLat = la
            lastLon = lo
        }
        return sb.toString()
    }

    fun decode(encoded: String): List<Pair<Double, Double>> {
        val out = mutableListOf<Pair<Double, Double>>()
        var i = 0
        var lat = 0L
        var lon = 0L
        while (i < encoded.length) {
            val (dLat, i1) = decodeValue(encoded, i)
            val (dLon, i2) = decodeValue(encoded, i1)
            lat += dLat
            lon += dLon
            i = i2
            out += lat / FACTOR to lon / FACTOR
        }
        return out
    }

    @Suppress("MagicNumber")
    private fun encodeValue(v: Long, sb: StringBuilder) {
        var x = if (v < 0) (v shl 1).inv() else v shl 1
        while (x >= 0x20) {
            sb.append(((0x20 or (x and 0x1f).toInt()) + 63).toChar())
            x = x shr 5
        }
        sb.append((x + 63).toInt().toChar())
    }

    @Suppress("MagicNumber")
    private fun decodeValue(s: String, start: Int): Pair<Long, Int> {
        var result = 0L
        var shift = 0
        var i = start
        while (true) {
            val b = s[i++].code - 63
            result = result or ((b and 0x1f).toLong() shl shift)
            shift += 5
            if (b < 0x20) break
        }
        val v = if (result and 1L != 0L) (result shr 1).inv() else result shr 1
        return v to i
    }
}

/** A parsed GPX track (M5 import). [type] is the free text of <type> ("running", "Run", "9"…). */
data class GpxTrack(val name: String?, val type: String?, val points: List<TrackPoint>, val timed: Boolean)

/** GPX 1.1 writer and tolerant reader (F7.13 export, M5 import; debug playback and test fixtures read it back). */
object Gpx {
    fun write(name: String, typeLabel: String, points: List<TrackPoint>): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        append("""<gpx version="1.1" creator="IronLog" xmlns="http://www.topografix.com/GPX/1/1">""").append('\n')
        append("  <trk>\n    <name>").append(escape(name)).append("</name>\n    <type>").append(escape(typeLabel)).append("</type>\n")
        points.groupBy { it.segment }.toSortedMap().values.forEach { seg ->
            append("    <trkseg>\n")
            seg.forEach { p ->
                append(
                    """      <trkpt lat="${"%.7f".format(
                        java.util.Locale.ROOT,
                        p.lat
                    )}" lon="${"%.7f".format(java.util.Locale.ROOT, p.lon)}">"""
                )
                p.altitudeM?.let { append("<ele>").append("%.1f".format(java.util.Locale.ROOT, it)).append("</ele>") }
                append("<time>").append(java.time.Instant.ofEpochMilli(p.t)).append("</time></trkpt>\n")
            }
            append("    </trkseg>\n")
        }
        append("  </trk>\n</gpx>\n")
    }

    // Tolerant reader (M5 GPX import): any attribute order, single or double quotes, namespace prefixes
    // (<gpx:trkpt>), self-closing points, extensions. Never resolves entities or DTDs (plain regex, no XML parser).
    private val trkpt = Regex(
        """<(?:\w+:)?trkpt\b([^>]*?)(?:/>|>(.*?)</(?:\w+:)?trkpt\s*>)""",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val lat = Regex("""\blat\s*=\s*["']\s*([-+0-9.eE]+)\s*["']""")
    private val lon = Regex("""\blon\s*=\s*["']\s*([-+0-9.eE]+)\s*["']""")
    private val ele = Regex("""<(?:\w+:)?ele\s*>\s*([-+0-9.eE]+)\s*</""")
    private val time = Regex("""<(?:\w+:)?time\s*>\s*([^<\s]+)\s*</""")
    private val seg = Regex("""<(?:\w+:)?trkseg\b[^>]*>(.*?)</(?:\w+:)?trkseg\s*>""", RegexOption.DOT_MATCHES_ALL)
    private val trk = Regex("""<(?:\w+:)?trk\b[^>]*>(.*?)</(?:\w+:)?trk\s*>""", RegexOption.DOT_MATCHES_ALL)
    private val nameTag = Regex("""<(?:\w+:)?name\s*>(.*?)</(?:\w+:)?name\s*>""", RegexOption.DOT_MATCHES_ALL)
    private val typeTag = Regex("""<(?:\w+:)?type\s*>(.*?)</(?:\w+:)?type\s*>""", RegexOption.DOT_MATCHES_ALL)

    /** Reads every trkpt (lat, lon, ele, time); segments are numbered in order. Points without time get t = index s. */
    fun read(xml: String): List<TrackPoint> = parse(xml).points

    /**
     * Parses a GPX file for import: the track's name and type (text before the first segment, so a point's
     * <name> isn't taken) and its points. [GpxTrack.timed] is false when any point has no usable time (route
     * files, some exports), which import rejects: pace and moving time would be made up.
     */
    fun parse(xml: String): GpxTrack {
        val trkBody = trk.find(xml)?.groupValues?.get(1) ?: xml
        val header = trkBody.substringBefore("trkseg")
        var timed = true
        val points = seg.findAll(trkBody).toList().flatMapIndexed { segment, m ->
            trkpt.findAll(m.groupValues[1]).mapIndexedNotNull { i, p ->
                val attrs = p.groupValues[1]
                val body = p.groupValues[2]
                val la = lat.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull()
                val lo = lon.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull()
                if (la == null || lo == null || la !in -90.0..90.0 || lo !in -180.0..180.0) return@mapIndexedNotNull null
                val t = time.find(body)?.groupValues?.get(1)?.let(::instant)
                if (t == null) timed = false
                TrackPoint(t ?: (i * 1000L), la, lo, segment, ele.find(body)?.groupValues?.get(1)?.toDoubleOrNull())
            }.toList()
        }
        return GpxTrack(
            name = nameTag.find(header)?.groupValues?.get(1)?.let(::unescape)?.trim()?.ifBlank { null },
            type = typeTag.find(header)?.groupValues?.get(1)?.let(::unescape)?.trim()?.ifBlank { null },
            points = points,
            timed = timed && points.isNotEmpty(),
        )
    }

    /** ISO 8601 with Z or an offset, with or without fractions ("2026-05-01T07:12:03.5+02:00"). */
    private fun instant(s: String): Long? = runCatching { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() }
        .recoverCatching { java.time.LocalDateTime.parse(s).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }
        .getOrNull()

    private fun unescape(s: String) = s.removePrefix("<![CDATA[").removeSuffix("]]>")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}

/** Manual cardio (F6.2): pace for running-type machines, speed for bikes. */
object CardioCalc {
    private val speedWords = listOf("bike", "bicycl", "cycl", "spin")

    fun usesSpeed(exerciseName: String): Boolean = speedWords.any { exerciseName.contains(it, ignoreCase = true) }
}

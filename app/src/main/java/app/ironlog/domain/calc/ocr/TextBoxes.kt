package app.ironlog.domain.calc.ocr

import kotlin.math.abs
import kotlin.math.hypot

/**
 * From the detection model's map ("how likely is text at this pixel") to one rotated rectangle per line of text. Same steps
 * as PaddleOCR's DBPostProcess with its published settings, with the smallest rectangle around each blob of text.
 */
object TextBoxes {
    private const val PIXEL = 0.3f
    private const val BOX = 0.6
    private const val UNCLIP = 1.5
    private const val MIN_SIDE = 3.0
    private const val MAX_BOXES = 1000

    /** Only lines this much longer than high are checked for a bow. */
    private const val CURVE_FROM = 6
    private const val MIN_BOW = 0.12
    private const val BINS = 24
    private const val HALF = 0.5
    private const val EPS = 1e-12

    /** [scaleX] and [scaleY]: from map pixels to photo pixels. */
    fun find(map: FloatArray, w: Int, h: Int, scaleX: Double, scaleY: Double): List<Quad> {
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        val out = mutableListOf<Quad>()
        for (start in map.indices) {
            if (seen[start] || map[start] <= PIXEL) continue
            var top = 0
            var sum = 0.0
            var count = 0
            val edge = mutableListOf<Pt>()
            stack[top++] = start
            seen[start] = true
            while (top > 0) {
                val i = stack[--top]
                val x = i % w
                val y = i / w
                sum += map[i]
                count++
                var inner = 0
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        val nx = x + dx
                        val ny = y + dy
                        if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                        val n = ny * w + nx
                        if (map[n] <= PIXEL) continue
                        inner++
                        if (!seen[n]) {
                            seen[n] = true
                            stack[top++] = n
                        }
                    }
                }
                if (inner < FULL) corners(x, y, edge)
            }
            if (sum / count >= BOX) (curved(edge) ?: rect(edge))?.let { out += it.scaled(scaleX, scaleY) }
            if (out.size >= MAX_BOXES) break
        }
        return out
    }

    private fun corners(x: Int, y: Int, into: MutableList<Pt>) {
        into += Pt(x.toDouble(), y.toDouble())
        into += Pt(x + 1.0, y.toDouble())
        into += Pt(x.toDouble(), y + 1.0)
        into += Pt(x + 1.0, y + 1.0)
    }

    private fun Quad.scaled(sx: Double, sy: Double): Quad {
        fun f(p: Pt) = Pt(p.x * sx, p.y * sy)
        return Quad(f(tl), f(tr), f(br), f(bl), bow * sy)
    }

    /** The smallest rectangle around the points, grown the way the model expects (it marks only the core of the text). */
    private fun rect(points: List<Pt>): Quad? {
        val hull = hull(points)
        if (hull.size < 3) return null
        var best: DoubleArray? = null
        var bestArea = Double.MAX_VALUE
        for (i in hull.indices) {
            val a = hull[i]
            val b = hull[(i + 1) % hull.size]
            val len = hypot(b.x - a.x, b.y - a.y)
            if (len == 0.0) continue
            val ux = (b.x - a.x) / len
            val uy = (b.y - a.y) / len
            val along = hull.map { it.x * ux + it.y * uy }
            val across = hull.map { -it.x * uy + it.y * ux }
            val area = (along.max() - along.min()) * (across.max() - across.min())
            if (area < bestArea) {
                bestArea = area
                best = doubleArrayOf(ux, uy, along.min(), along.max(), across.min(), across.max())
            }
        }
        val (ux, uy, l0, l1) = best ?: return null
        val c0 = best[4]
        val c1 = best[5]
        if (minOf(l1 - l0, c1 - c0) < MIN_SIDE) return null
        val grow = (l1 - l0) * (c1 - c0) * UNCLIP / (2 * (l1 - l0 + c1 - c0))
        fun at(l: Double, c: Double) = Pt(l * ux - c * uy, l * uy + c * ux)
        return order(listOf(at(l0 - grow, c0 - grow), at(l1 + grow, c0 - grow), at(l1 + grow, c1 + grow), at(l0 - grow, c1 + grow)))
    }

    /**
     * A long line that bows around a pot: null when the line is straight. A parabola through the middle of the blob gives the
     * ends of the line and how far its middle hangs.
     */
    private fun curved(points: List<Pt>): Quad? {
        val box = rect(points) ?: return null
        if (box.width < CURVE_FROM * box.height / 2) return null
        val len = box.width
        val ux = (box.tr.x - box.tl.x) / len
        val uy = (box.tr.y - box.tl.y) / len
        val low = DoubleArray(BINS) { Double.MAX_VALUE }
        val high = DoubleArray(BINS) { -Double.MAX_VALUE }
        val along = points.map { it.x * ux + it.y * uy }
        val from = along.min()
        val to = along.max()
        for ((i, p) in points.withIndex()) {
            val bin = ((along[i] - from) / (to - from) * BINS).toInt().coerceIn(0, BINS - 1)
            val c = p.y * ux - p.x * uy
            low[bin] = minOf(low[bin], c)
            high[bin] = maxOf(high[bin], c)
        }
        val used = (0 until BINS).filter { high[it] >= low[it] }
        if (used.size < BINS / 2) return null
        val thick = used.map { high[it] - low[it] }.sorted()[used.size / 2]
        val (a, b, c) = parabola(used.map { (it + HALF) / BINS }, used.map { (low[it] + high[it]) / 2 }) ?: return null
        val start = c
        val end = a + b + c
        val bow = -a / 4
        if (abs(bow) < thick * MIN_BOW || thick < MIN_SIDE) return null
        val grow = (to - from) * thick * UNCLIP / (2 * (to - from + thick))
        fun at(l: Double, d: Double) = Pt(l * ux - d * uy, l * uy + d * ux)
        val half = thick / 2 + grow
        return Quad(at(from - grow, start - half), at(to + grow, end - half), at(to + grow, end + half), at(from - grow, start + half), bow)
    }

    /** Least squares y = a·x² + b·x + c. */
    private fun parabola(x: List<Double>, y: List<Double>): Triple<Double, Double, Double>? {
        fun s(p: Int) = x.sumOf { v -> Math.pow(v, p.toDouble()) }
        fun t(p: Int) = x.indices.sumOf { Math.pow(x[it], p.toDouble()) * y[it] }
        fun det(m: List<Double>) =
            m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6])
        val base = listOf(s(4), s(3), s(2), s(3), s(2), s(1), s(2), s(1), s(0))
        val d = det(base)
        if (abs(d) < EPS) return null
        val right = listOf(t(2), t(1), t(0))
        fun solve(col: Int) = det(base.mapIndexed { i, v -> if (i % 3 == col) right[i / 3] else v }) / d
        return Triple(solve(0), solve(1), solve(2))
    }

    /** Clockwise from the top left. Which side is "up" is taken from the side closest to horizontal. */
    private fun order(p: List<Pt>): Quad {
        // The two directions of the rectangle; the one closer to horizontal is the reading direction.
        val firstIsFlat = abs(p[1].x - p[0].x) * hypot(p[2].x - p[1].x, p[2].y - p[1].y) >=
            abs(p[2].x - p[1].x) * hypot(p[1].x - p[0].x, p[1].y - p[0].y)
        val q = if (firstIsFlat) p else listOf(p[3], p[0], p[1], p[2])
        return if (q[1].x >= q[0].x) Quad(q[0], q[1], q[2], q[3]) else Quad(q[2], q[3], q[0], q[1])
    }

    /** Convex hull (Andrew's monotone chain). */
    internal fun hull(points: List<Pt>): List<Pt> {
        val p = points.distinct().sortedWith(compareBy({ it.x }, { it.y }))
        if (p.size < 3) return p
        fun cross(o: Pt, a: Pt, b: Pt) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
        fun half(list: List<Pt>): MutableList<Pt> {
            val out = mutableListOf<Pt>()
            for (q in list) {
                while (out.size >= 2 && cross(out[out.size - 2], out.last(), q) <= 0) out.removeAt(out.lastIndex)
                out += q
            }
            out.removeAt(out.lastIndex)
            return out
        }
        return half(p) + half(p.asReversed())
    }

    /** A pixel whose whole neighbourhood is text isn't on the edge. */
    private const val FULL = 9
}

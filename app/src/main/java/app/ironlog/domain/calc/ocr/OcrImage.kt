package app.ironlog.domain.calc.ocr

import kotlin.math.hypot
import kotlin.math.roundToInt

data class Pt(val x: Double, val y: Double)

/**
 * A rotated rectangle in image pixels: corners clockwise from the top left as the text reads. [bow] = how far the middle of
 * the line hangs below its ends (text around a pot or bottle), in pixels; negative when it arches up.
 */
data class Quad(val tl: Pt, val tr: Pt, val br: Pt, val bl: Pt, val bow: Double = 0.0) {
    val width: Double get() = hypot(tr.x - tl.x, tr.y - tl.y)
    val height: Double get() = hypot(bl.x - tl.x, bl.y - tl.y)
    val upsideDown: Quad get() = Quad(br, bl, tl, tr, -bow)
    val center: Pt get() = Pt((tl.x + br.x) / 2, (tl.y + br.y) / 2)
}

/** Text found in a photo, with where it was. */
data class OcrLine(val text: String, val score: Double, val box: Quad)

/** Plain ARGB pixels, so reading text needs nothing from Android and can be tested on a computer. */
class OcrImage(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(argb.size == width * height)
    }

    /** Turned clockwise by [turns] quarter turns. */
    fun rotated(turns: Int): OcrImage = when (turns.mod(4)) {
        1 -> build(height, width) { x, y -> argb[(height - 1 - x) * width + y] }
        2 -> build(width, height) { x, y -> argb[(height - 1 - y) * width + (width - 1 - x)] }
        3 -> build(height, width) { x, y -> argb[x * width + (width - 1 - y)] }
        else -> this
    }

    fun cropped(left: Int, top: Int, w: Int, h: Int): OcrImage = build(w, h) { x, y -> argb[(top + y) * width + left + x] }

    private inline fun build(w: Int, h: Int, f: (Int, Int) -> Int): OcrImage {
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) out[y * w + x] = f(x, y)
        return OcrImage(w, h, out)
    }

    /**
     * The picture inside [quad], straightened to [w] × [h], as a model input: three planes in blue, green, red order (what
     * PaddleOCR was trained on), each value (v / 255 − mean) / std. Each output pixel averages the source pixels it covers,
     * so fine print isn't lost when shrinking.
     */
    fun planes(quad: Quad, w: Int, h: Int, mean: FloatArray, std: FloatArray): FloatArray {
        val out = FloatArray(3 * w * h)
        val taps = (maxOf(quad.width / w, quad.height / h)).roundToInt().coerceIn(1, MAX_TAPS)
        val rgb = FloatArray(3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                rgb.fill(0f)
                for (j in 0 until taps) {
                    for (i in 0 until taps) {
                        val u = (x + (i + HALF) / taps) / w
                        val v = (y + (j + HALF) / taps) / h + quad.bow / quad.height * 4 * u * (1 - u)
                        val top = lerp(quad.tl, quad.tr, u)
                        val bottom = lerp(quad.bl, quad.br, u)
                        add(top.first + (bottom.first - top.first) * v, top.second + (bottom.second - top.second) * v, rgb)
                    }
                }
                for (c in 0 until 3) out[c * w * h + y * w + x] = (rgb[c] / (taps * taps) / MAX - mean[c]) / std[c]
            }
        }
        return out
    }

    private fun lerp(a: Pt, b: Pt, t: Double) = (a.x + (b.x - a.x) * t) to (a.y + (b.y - a.y) * t)

    /** Adds the blended colour at a point between pixels, as blue, green, red. */
    private fun add(px: Double, py: Double, into: FloatArray) {
        val x = (px - HALF).coerceIn(0.0, (width - 1).toDouble())
        val y = (py - HALF).coerceIn(0.0, (height - 1).toDouble())
        val x0 = x.toInt()
        val y0 = y.toInt()
        val x1 = minOf(x0 + 1, width - 1)
        val y1 = minOf(y0 + 1, height - 1)
        val fx = (x - x0).toFloat()
        val fy = (y - y0).toFloat()
        val a = argb[y0 * width + x0]
        val b = argb[y0 * width + x1]
        val c = argb[y1 * width + x0]
        val d = argb[y1 * width + x1]
        for (ch in 0 until 3) {
            val s = ch * 8
            val top = (a shr s and 0xff) * (1 - fx) + (b shr s and 0xff) * fx
            val bottom = (c shr s and 0xff) * (1 - fx) + (d shr s and 0xff) * fx
            into[ch] += top * (1 - fy) + bottom * fy
        }
    }

    private companion object {
        const val MAX_TAPS = 4
        const val HALF = 0.5
        const val MAX = 255f
    }
}

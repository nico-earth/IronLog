package app.ironlog.data.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import app.ironlog.domain.calc.ocr.LabelReader
import app.ironlog.domain.calc.ocr.LabelScan
import app.ironlog.domain.calc.ocr.OcrImage
import app.ironlog.domain.calc.ocr.OcrLine
import app.ironlog.domain.calc.ocr.Pt
import app.ironlog.domain.calc.ocr.Quad
import app.ironlog.domain.calc.ocr.TextBoxes
import java.nio.FloatBuffer
import kotlin.math.roundToInt

/**
 * Reads the text in a photo on the phone: PaddleOCR's PP-OCRv5 mobile models (Apache-2.0) with Microsoft's ONNX Runtime.
 * One model finds the lines, the other reads each of them. Nothing is sent anywhere. Uses some memory: [close] it after use.
 */
class TextReader(det: ByteArray, rec: ByteArray, chars: List<String>) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val detSession: OrtSession
    private val recSession: OrtSession

    /** Output classes of the reading model: nothing, then its alphabet, then a space. */
    private val classes = listOf("") + chars + " "

    init {
        val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(THREADS) }
        detSession = env.createSession(det, options)
        recSession = env.createSession(rec, options)
    }

    override fun close() {
        detSession.close()
        recSession.close()
    }

    /** The text and the numbers of a nutrition label; tries other sizes while the numbers don't add up. */
    fun label(photo: OcrImage): Pair<List<OcrLine>, LabelScan> {
        var best: Pair<List<OcrLine>, LabelScan>? = null
        val start = System.nanoTime()
        for (size in SIZES) {
            if (System.nanoTime() - start > MAX_NANOS) break
            val lines = readAnyWayUp(photo, size)
            val scan = LabelReader.read(lines)
            if (best == null || LabelReader.sense(scan) > LabelReader.sense(best.second)) best = lines to scan
            if (best.second.run { missing.isEmpty() && adds && per != null }) break
        }
        return checkNotNull(best)
    }

    /** All text of a photo, whichever way up it was taken. */
    private fun readAnyWayUp(photo: OcrImage, size: Size): List<OcrLine> {
        var image = photo
        var found = boxes(image, size)
        val (tall, wide) = found.filter { maxOf(it.width, it.height) > 2 * minOf(it.width, it.height) }.partition { it.height > it.width }
        if (tall.size > wide.size) {
            image = image.rotated(1)
            found = boxes(image, size)
        }
        // Upside down? Read a few of the longest lines both ways and keep the surer one.
        val sample = found.sortedByDescending { it.width }.take(SAMPLE)
        val asIs = sample.sumOf { line(image, it)?.second ?: 0.0 }
        val turned = sample.sumOf { line(image, it.upsideDown)?.second ?: 0.0 }
        if (turned > asIs) {
            image = image.rotated(2)
            found = boxes(image, size)
        }
        // A label that fills only part of the photo: look at that part again, larger.
        val part = area(image, found) ?: return read(image, found)
        return read(part, boxes(part, size))
    }

    private fun area(image: OcrImage, found: List<Quad>): OcrImage? {
        if (found.isEmpty()) return null
        val corners = found.flatMap { listOf(it.tl, it.tr, it.br, it.bl) }
        val margin = found.map { it.height }.average()
        val left = (corners.minOf { it.x } - margin).toInt().coerceIn(0, image.width - 1)
        val top = (corners.minOf { it.y } - margin).toInt().coerceIn(0, image.height - 1)
        val right = (corners.maxOf { it.x } + margin).toInt().coerceIn(left + 1, image.width)
        val bottom = (corners.maxOf { it.y } + margin).toInt().coerceIn(top + 1, image.height)
        val shrunk = maxOf(right - left, bottom - top) < PART * maxOf(image.width, image.height)
        return if (shrunk) image.cropped(left, top, right - left, bottom - top) else null
    }

    private fun boxes(image: OcrImage, size: Size): List<Quad> {
        val scale = minOf(size.enlarge, size.longSide / maxOf(image.width, image.height))
        val w = multiple(image.width * scale)
        val h = multiple(image.height * scale)
        val whole = Quad(
            Pt(0.0, 0.0),
            Pt(image.width.toDouble(), 0.0),
            Pt(image.width.toDouble(), image.height.toDouble()),
            Pt(0.0, image.height.toDouble()),
        )
        val map = run(detSession, image.planes(whole, w, h, DET_MEAN, DET_STD), w, h) { it }.first
        return TextBoxes.find(map, w, h, image.width.toDouble() / w, image.height.toDouble() / h)
    }

    private fun read(image: OcrImage, boxes: List<Quad>): List<OcrLine> =
        boxes.mapNotNull { box -> line(image, box)?.let { (text, score) -> OcrLine(text, score, box) } }

    /** Narrow letters in a long line are too close together for the model, so an unsure line is read again, stretched. */
    private fun line(image: OcrImage, box: Quad): Pair<String, Double>? {
        val plain = line(image, box, 1.0)
        if (box.width < LONG * box.height || (plain?.second ?: 0.0) >= SURE) return plain
        return (STRETCH.mapNotNull { line(image, box, it) } + listOfNotNull(plain)).maxByOrNull { it.second }
    }

    private fun line(image: OcrImage, box: Quad, stretch: Double): Pair<String, Double>? {
        val w = (REC_HEIGHT * box.width / box.height * stretch).roundToInt().coerceIn(REC_MIN_WIDTH, REC_MAX_WIDTH)
        val (out, shape) = run(recSession, image.planes(box, w, REC_HEIGHT, REC_MEAN, REC_STD), w, REC_HEIGHT) { it }
        val (text, score) = decode(out, shape[1].toInt(), shape[2].toInt())
        return (text.trim() to score).takeIf { text.isNotBlank() && score >= MIN_SCORE }
    }

    /** The likeliest character at each step; repeats and "nothing" drop out (CTC). */
    private fun decode(out: FloatArray, steps: Int, n: Int): Pair<String, Double> {
        val text = StringBuilder()
        var score = 0.0
        var kept = 0
        var last = 0
        for (t in 0 until steps) {
            var best = 0
            for (c in 1 until n) if (out[t * n + c] > out[t * n + best]) best = c
            if (best != 0 && best != last) {
                text.append(classes.getOrElse(best) { "" })
                score += out[t * n + best]
                kept++
            }
            last = best
        }
        return text.toString() to if (kept == 0) 0.0 else score / kept
    }

    private fun run(s: OrtSession, planes: FloatArray, w: Int, h: Int, f: (FloatArray) -> FloatArray): Pair<FloatArray, LongArray> =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(planes), longArrayOf(1, 3, h.toLong(), w.toLong())).use { input ->
            s.run(mapOf(s.inputNames.first() to input)).use { r ->
                val t = r[0] as OnnxTensor
                val buffer = t.floatBuffer
                f(FloatArray(buffer.remaining()).also { buffer.get(it) }) to t.info.shape
            }
        }

    private fun multiple(v: Double) = ((v / STEP).roundToInt() * STEP).coerceAtLeast(STEP)

    /** How large a photo is looked at to find its lines: its long side in pixels, and how much a small one may be enlarged. */
    private data class Size(val longSide: Double, val enlarge: Double)

    private companion object {
        const val THREADS = 4
        const val SAMPLE = 6
        const val PART = 0.8
        const val MAX_NANOS = 5_000_000_000L

        /** PaddleOCR's own size is 960; a label's fine print often needs more, and sometimes less works better. */
        val SIZES = listOf(Size(1280.0, 2.0), Size(960.0, 1.0), Size(1800.0, 1.3))
        const val STEP = 32

        const val REC_HEIGHT = 48
        const val REC_MIN_WIDTH = 16
        const val REC_MAX_WIDTH = 2400
        const val MIN_SCORE = 0.5
        const val LONG = 5
        const val SURE = 0.95
        val STRETCH = listOf(1.5, 2.2)
        val DET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        val DET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)
        val REC_MEAN = floatArrayOf(0.5f, 0.5f, 0.5f)
        val REC_STD = floatArrayOf(0.5f, 0.5f, 0.5f)
    }
}

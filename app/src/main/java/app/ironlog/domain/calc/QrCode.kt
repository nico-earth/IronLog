package app.ironlog.domain.calc

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.max

/** A finished QR symbol: [size] × [size] modules, no quiet zone. */
class QrMatrix(val size: Int, private val dark: BooleanArray, val version: Int) {
    fun isDark(x: Int, y: Int): Boolean = x in 0 until size && y in 0 until size && dark[y * size + x]
}

/**
 * Small QR Code encoder (ISO 18004), written here so the app needs no QR library (to avoid a
 * dependency). Byte mode (UTF-8), error correction level M, versions 1–10 (up to 213 bytes), best of the 8 masks by the
 * standard penalty score. Pure Kotlin; checked by a round-trip test that reads the symbol back.
 */
object QrCode {
    const val MAX_VERSION = 10
    const val MAX_BYTES = 213

    // Level M: error-correction codewords per block and number of blocks, indexed by version (index 0 unused).
    private val ECC_PER_BLOCK = intArrayOf(-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26)
    private val NUM_BLOCKS = intArrayOf(-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5)

    private const val FORMAT_M = 0
    private const val PAD0 = 0xEC
    private const val PAD1 = 0x11
    private const val GF_POLY = 0x11D
    private const val FORMAT_POLY = 0x537
    private const val FORMAT_MASK = 0x5412
    private const val VERSION_POLY = 0x1F25
    private const val MASKS = 8
    private const val PENALTY_N1 = 3
    private const val PENALTY_N2 = 3
    private const val PENALTY_N3 = 40
    private const val PENALTY_N4 = 10

    /** Encodes [text] as UTF-8 bytes, or null when it doesn't fit version 10-M ([MAX_BYTES] bytes). */
    fun encode(text: String): QrMatrix? {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val version = (1..MAX_VERSION).firstOrNull { dataCodewords(it) * 8 >= 4 + countBits(it) + bytes.size * 8 } ?: return null
        val all = addEccAndInterleave(dataBits(bytes, version), version)
        return Builder(version).build(all)
    }

    private fun countBits(version: Int) = if (version <= 9) 8 else 16

    private fun rawModules(version: Int): Int {
        var result = (16 * version + 128) * version + 64
        if (version >= 2) {
            val align = version / 7 + 2
            result -= (25 * align - 10) * align - 55
            if (version >= 7) result -= 36
        }
        return result
    }

    private fun dataCodewords(version: Int) = rawModules(version) / 8 - ECC_PER_BLOCK[version] * NUM_BLOCKS[version]

    private fun dataBits(bytes: ByteArray, version: Int): ByteArray {
        val bits = ArrayList<Boolean>()
        fun put(value: Int, count: Int) {
            for (i in count - 1 downTo 0) bits.add((value ushr i) and 1 == 1)
        }
        put(0b0100, 4)
        put(bytes.size, countBits(version))
        bytes.forEach { put(it.toInt() and 0xFF, 8) }
        val capacity = dataCodewords(version) * 8
        put(0, minOf(4, capacity - bits.size))
        put(0, (8 - bits.size % 8) % 8)
        var pad = PAD0
        while (bits.size < capacity) {
            put(pad, 8)
            pad = if (pad == PAD0) PAD1 else PAD0
        }
        val out = ByteArray(bits.size / 8)
        bits.forEachIndexed { i, b -> if (b) out[i / 8] = (out[i / 8].toInt() or (1 shl (7 - i % 8))).toByte() }
        return out
    }

    /** Splits the data into blocks, appends Reed-Solomon codewords to each and interleaves them. */
    internal fun addEccAndInterleave(data: ByteArray, version: Int): ByteArray {
        val numBlocks = NUM_BLOCKS[version]
        val eccLen = ECC_PER_BLOCK[version]
        val raw = rawModules(version) / 8
        val shortBlocks = numBlocks - raw % numBlocks
        val shortLen = raw / numBlocks
        val divisor = rsDivisor(eccLen)
        val blocks = ArrayList<ByteArray>()
        var k = 0
        for (i in 0 until numBlocks) {
            val dat = data.copyOfRange(k, k + shortLen - eccLen + if (i < shortBlocks) 0 else 1)
            k += dat.size
            val block = dat.copyOf(shortLen + 1)
            rsRemainder(dat, divisor).copyInto(block, block.size - eccLen)
            blocks.add(block)
        }
        val out = ByteArray(raw)
        var n = 0
        for (i in 0..shortLen) {
            for (j in 0 until numBlocks) {
                if (i != shortLen - eccLen || j >= shortBlocks) out[n++] = blocks[j][i]
            }
        }
        return out
    }

    private fun gfMul(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * GF_POLY)
            z = z xor (((y ushr i) and 1) * x)
        }
        return z
    }

    /** Coefficients of the generator polynomial of degree [degree], highest term (always 1) omitted. */
    internal fun rsDivisor(degree: Int): IntArray {
        val result = IntArray(degree)
        result[degree - 1] = 1
        var root = 1
        repeat(degree) {
            for (j in 0 until degree) {
                result[j] = gfMul(result[j], root)
                if (j + 1 < degree) result[j] = result[j] xor result[j + 1]
            }
            root = gfMul(root, 2)
        }
        return result
    }

    internal fun rsRemainder(data: ByteArray, divisor: IntArray): ByteArray {
        val result = IntArray(divisor.size)
        for (b in data) {
            val factor = (b.toInt() xor result[0]) and 0xFF
            for (i in 0 until result.size - 1) result[i] = result[i + 1]
            result[result.size - 1] = 0
            for (i in result.indices) result[i] = result[i] xor gfMul(divisor[i], factor)
        }
        return ByteArray(result.size) { result[it].toByte() }
    }

    internal fun formatBits(mask: Int): Int {
        val data = (FORMAT_M shl 3) or mask
        var rem = data
        repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * FORMAT_POLY) }
        return ((data shl 10) or rem) xor FORMAT_MASK
    }

    internal fun versionBits(version: Int): Int {
        var rem = version
        repeat(12) { rem = (rem shl 1) xor ((rem ushr 11) * VERSION_POLY) }
        return (version shl 12) or rem
    }

    internal fun alignmentPositions(version: Int): IntArray {
        if (version == 1) return IntArray(0)
        val n = version / 7 + 2
        val size = version * 4 + 17
        val step = (version * 8 + n * 3 + 5) / (n * 4 - 4) * 2
        val result = IntArray(n)
        result[0] = 6
        var pos = size - 7
        for (i in n - 1 downTo 1) {
            result[i] = pos
            pos -= step
        }
        return result
    }

    internal fun maskApplies(mask: Int, x: Int, y: Int): Boolean = when (mask) {
        0 -> (x + y) % 2 == 0
        1 -> y % 2 == 0
        2 -> x % 3 == 0
        3 -> (x + y) % 3 == 0
        4 -> (x / 3 + y / 2) % 2 == 0
        5 -> x * y % 2 + x * y % 3 == 0
        6 -> (x * y % 2 + x * y % 3) % 2 == 0
        else -> ((x + y) % 2 + x * y % 3) % 2 == 0
    }

    private class Builder(val version: Int) {
        val size = version * 4 + 17
        val modules = BooleanArray(size * size)
        val isFunction = BooleanArray(size * size)

        fun build(codewords: ByteArray): QrMatrix {
            drawFunctionPatterns()
            drawCodewords(codewords)
            var best = 0
            var bestScore = Int.MAX_VALUE
            for (mask in 0 until MASKS) {
                applyMask(mask)
                drawFormat(mask)
                val score = penalty()
                if (score < bestScore) {
                    best = mask
                    bestScore = score
                }
                applyMask(mask)
            }
            applyMask(best)
            drawFormat(best)
            return QrMatrix(size, modules, version)
        }

        fun set(x: Int, y: Int, dark: Boolean) {
            modules[y * size + x] = dark
            isFunction[y * size + x] = true
        }

        fun get(x: Int, y: Int) = modules[y * size + x]

        fun drawFunctionPatterns() {
            for (i in 0 until size) {
                set(6, i, i % 2 == 0)
                set(i, 6, i % 2 == 0)
            }
            finder(3, 3)
            finder(size - 4, 3)
            finder(3, size - 4)
            val pos = alignmentPositions(version)
            for (i in pos.indices) {
                for (j in pos.indices) {
                    val onFinder = (i == 0 && j == 0) || (i == 0 && j == pos.size - 1) || (i == pos.size - 1 && j == 0)
                    if (!onFinder) alignment(pos[i], pos[j])
                }
            }
            drawFormat(0)
            drawVersion()
        }

        fun finder(cx: Int, cy: Int) {
            for (dy in -4..4) {
                for (dx in -4..4) {
                    val d = max(abs(dx), abs(dy))
                    val x = cx + dx
                    val y = cy + dy
                    if (x in 0 until size && y in 0 until size) set(x, y, d != 2 && d != 4)
                }
            }
        }

        fun alignment(cx: Int, cy: Int) {
            for (dy in -2..2) for (dx in -2..2) set(cx + dx, cy + dy, max(abs(dx), abs(dy)) != 1)
        }

        fun drawFormat(mask: Int) {
            val bits = formatBits(mask)
            fun bit(i: Int) = (bits ushr i) and 1 == 1
            for (i in 0..5) set(8, i, bit(i))
            set(8, 7, bit(6))
            set(8, 8, bit(7))
            set(7, 8, bit(8))
            for (i in 9..14) set(14 - i, 8, bit(i))
            for (i in 0..7) set(size - 1 - i, 8, bit(i))
            for (i in 8..14) set(8, size - 15 + i, bit(i))
            set(8, size - 8, true)
        }

        fun drawVersion() {
            if (version < 7) return
            val bits = versionBits(version)
            for (i in 0 until 18) {
                val bit = (bits ushr i) and 1 == 1
                val a = size - 11 + i % 3
                val b = i / 3
                set(a, b, bit)
                set(b, a, bit)
            }
        }

        fun drawCodewords(data: ByteArray) {
            var i = 0
            var right = size - 1
            while (right >= 1) {
                if (right == 6) right = 5
                for (vert in 0 until size) {
                    for (j in 0..1) {
                        val x = right - j
                        val upward = ((right + 1) and 2) == 0
                        val y = if (upward) size - 1 - vert else vert
                        if (!isFunction[y * size + x] && i < data.size * 8) {
                            modules[y * size + x] = (data[i ushr 3].toInt() ushr (7 - (i and 7))) and 1 == 1
                            i++
                        }
                    }
                }
                right -= 2
            }
        }

        fun applyMask(mask: Int) {
            for (y in 0 until size) {
                for (x in 0 until size) {
                    if (!isFunction[y * size + x] && maskApplies(mask, x, y)) modules[y * size + x] = !modules[y * size + x]
                }
            }
        }

        /** The four standard rules: runs, 2×2 blocks, finder-like patterns, dark/light balance. */
        fun penalty(): Int {
            var score = 0
            for (horizontal in listOf(true, false)) {
                for (a in 0 until size) {
                    var run = 1
                    for (b in 1 until size) {
                        val same = line(horizontal, a, b) == line(horizontal, a, b - 1)
                        if (same) {
                            run++
                        } else {
                            if (run >= 5) score += PENALTY_N1 + run - 5
                            run = 1
                        }
                    }
                    if (run >= 5) score += PENALTY_N1 + run - 5
                    for (b in 0..size - FINDER_LEN) if (finderLike(horizontal, a, b)) score += PENALTY_N3
                }
            }
            for (y in 0 until size - 1) {
                for (x in 0 until size - 1) {
                    val c = get(x, y)
                    if (c == get(x + 1, y) && c == get(x, y + 1) && c == get(x + 1, y + 1)) score += PENALTY_N2
                }
            }
            val dark = modules.count { it }
            val total = size * size
            val k = (abs(dark * 20 - total * 10) + total - 1) / total - 1
            return score + k * PENALTY_N4
        }

        fun line(horizontal: Boolean, a: Int, b: Int) = if (horizontal) get(b, a) else get(a, b)

        fun finderLike(horizontal: Boolean, a: Int, b: Int): Boolean {
            val forward = FINDER_PATTERN.indices.all { line(horizontal, a, b + it) == FINDER_PATTERN[it] }
            val backward = FINDER_PATTERN.indices.all { line(horizontal, a, b + it) == FINDER_PATTERN[FINDER_LEN - 1 - it] }
            return forward || backward
        }
    }

    private const val FINDER_LEN = 11
    private val FINDER_PATTERN = listOf(true, false, true, true, true, false, true, false, false, false, false)
}

/** What the "Show QR code" button in Settings encodes: `<user_id>/mobile/<mmddyyyy-HHmmss>`, time in UTC. */
object MobileQrPayload {
    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("MMddyyyy-HHmmss").withZone(ZoneOffset.UTC)

    fun timestamp(now: Instant): String = STAMP.format(now)

    fun build(userId: String, now: Instant): String = "${userId.trim()}/mobile/${timestamp(now)}"
}

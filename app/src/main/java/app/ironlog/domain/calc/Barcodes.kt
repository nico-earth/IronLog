package app.ironlog.domain.calc

/** Product barcodes (N3.3): one normalised form per product, so the same item always hits the same cached food. */
object Barcodes {
    private const val EAN13 = 13
    private const val UPCA = 12
    private const val EAN8 = 8
    private const val GTIN14 = 14

    /** Last digit = mod-10 check over the others, weights 3,1,3… from the right. */
    fun checkDigitOk(code: String): Boolean {
        if (code.length < EAN8 || !code.all { it.isDigit() }) return false
        val sum = code.dropLast(1).reversed().mapIndexed { i, c -> (c - '0') * if (i % 2 == 0) 3 else 1 }.sum()
        return (10 - sum % 10) % 10 == code.last() - '0'
    }

    /** UPC-E (8 digits with number system and check digit) → UPC-A. */
    fun expandUpcE(e: String): String? {
        if (e.length != EAN8 || !e.all { it.isDigit() } || e[0] !in "01") return null
        val d = e.substring(1, 7)
        val body = when (d[5]) {
            '0', '1', '2' -> "${d.substring(0, 2)}${d[5]}0000${d.substring(2, 5)}"
            '3' -> "${d.substring(0, 3)}00000${d.substring(3, 5)}"
            '4' -> "${d.substring(0, 4)}00000${d[4]}"
            else -> "${d.substring(0, 5)}0000${d[5]}"
        }
        return "${e[0]}$body${e[7]}"
    }

    /** EAN-13 (UPC-A gets a leading 0, UPC-E is expanded), EAN-8 as is; null if it isn't a valid product code. */
    fun normalise(raw: String, upcE: Boolean = false): String? {
        val d = raw.filter { it.isDigit() }
        return when (d.length) {
            EAN13 -> d.takeIf { checkDigitOk(it) }
            UPCA -> "0$d".takeIf { checkDigitOk(it) }
            GTIN14 -> d.takeIf { checkDigitOk(it) }?.let { if (it[0] == '0') it.drop(1) else it }
            EAN8 -> {
                val expanded = expandUpcE(d)?.let { "0$it" }?.takeIf { checkDigitOk(it) }
                if (upcE) expanded else d.takeIf { checkDigitOk(it) } ?: expanded
            }
            else -> null
        }
    }
}

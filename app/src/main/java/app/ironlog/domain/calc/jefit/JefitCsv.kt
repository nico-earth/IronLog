package app.ironlog.domain.calc.jefit

/** One CSV table inside a Jefit section; rows are read by column name, never by position. */
data class JefitTable(val header: List<String>, val rows: List<Map<String, String>>)

/** A Jefit export: sections (`### EXERCISE LOGS ###…`), each holding one or more tables. */
class JefitFile(val sections: Map<String, List<JefitTable>>) {
    /** Rows of the first table of [section] (the big sections have exactly one). */
    fun rows(section: String): List<Map<String, String>> = sections[section]?.firstOrNull()?.rows.orEmpty()

    /** Every table of [section] (ROUTINES stacks hundreds of small ones). */
    fun tables(section: String): List<JefitTable> = sections[section].orEmpty()

    val isJefit: Boolean get() = EXERCISE_LOGS in sections

    companion object {
        const val SETTING = "SETTING"
        const val PROFILE = "PROFILE"
        const val ROUTINES = "ROUTINES"
        const val WORKOUT_SESSIONS = "WORKOUT SESSIONS"
        const val EXERCISE_LOGS = "EXERCISE LOGS"
        const val EXERCISE_SET_LOGS = "EXERCISE SET LOGS"
        const val CUSTOM_EXERCISES = "CUSTOM EXERCISES"
        const val NOTES = "NOTES"
    }
}

/**
 * Reader for Jefit's multi-section CSV export (SPEC §8): sections start with `### NAME ####` and end with a line of
 * `#`; inside, blank lines separate tables, and each table starts with its own header row. Fields follow RFC 4180
 * (quotes, doubled quotes, commas and newlines inside quotes).
 */
object JefitCsv {
    private val SECTION_START = Regex("""^###\s+([A-Z][A-Z ]*?)\s+#+\s*$""")
    private val SECTION_END = Regex("""^#{6,}\s*$""")

    fun parse(text: String): JefitFile {
        val sections = linkedMapOf<String, MutableList<JefitTable>>()
        var current: MutableList<JefitTable>? = null
        var header: List<String>? = null
        var rows = mutableListOf<Map<String, String>>()

        fun closeTable() {
            val h = header ?: return
            current?.add(JefitTable(h, rows))
            header = null
            rows = mutableListOf()
        }

        for (record in records(text)) {
            val single = record.singleOrNull()
            val start = single?.let { SECTION_START.matchEntire(it) }
            when {
                start != null -> {
                    closeTable()
                    current = sections.getOrPut(start.groupValues[1].trim()) { mutableListOf() }
                }
                single != null && SECTION_END.matches(single) -> {
                    closeTable()
                    current = null
                }
                current == null -> Unit
                single != null && single.isBlank() -> closeTable()
                header == null -> header = record.map { it.trim() }
                else -> {
                    val h = header!!
                    rows.add(h.indices.associate { i -> h[i] to record.getOrElse(i) { "" } })
                }
            }
        }
        closeTable()
        return JefitFile(sections)
    }

    /** RFC 4180 records; a blank line is a record with one empty field. */
    fun records(text: String): List<List<String>> {
        val out = mutableListOf<List<String>>()
        val fields = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        fun endField() {
            fields.add(field.toString())
            field.setLength(0)
        }
        fun endRecord() {
            endField()
            out.add(fields.toList())
            fields.clear()
        }
        while (i < text.length) {
            val c = text[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(c)
                }
            } else {
                when (c) {
                    '"' -> if (field.isEmpty()) inQuotes = true else field.append(c)
                    ',' -> endField()
                    '\r' -> Unit
                    '\n' -> endRecord()
                    else -> field.append(c)
                }
            }
            i++
        }
        if (field.isNotEmpty() || fields.isNotEmpty()) endRecord()
        return out
    }
}

package app.ironlog.domain.calc.jefit

import java.time.LocalDate

/** One EXERCISE LOGS row: all sets of one exercise on one day, packed in [logs] (e.g. `100x10,110x8`). */
data class JLog(
    val id: Long,
    val date: LocalDate,
    val eid: Long,
    /** true = Jefit catalog exercise, false = the user's custom exercise (eid points into CUSTOM EXERCISES). */
    val catalog: Boolean,
    val name: String,
    val logs: String,
    /** WORKOUT SESSIONS `_id`, null when the log predates Jefit's session table. */
    val sessionId: Long?,
    /** Epoch seconds when the exercise was logged. */
    val logTime: Long?,
)

data class JSession(val id: Long, val dayId: Long?, val startSec: Long?, val endSec: Long?)

/** One PROFILE row; zero means "not measured". Values are in the account unit of that time. */
data class JBody(val date: LocalDate, val logTime: Long?, val values: Map<String, Double>)

data class JNote(val date: LocalDate, val eid: Long, val catalog: Boolean, val text: String, val logTime: Long?)

data class JCustom(val id: Long, val name: String)

/** Typed view of the parts of a Jefit export the importer uses (columns verified against a real export). */
data class JefitData(
    val userId: String,
    /** "lbs" / "kg" as the account is set now. */
    val massUnitNow: String,
    val logs: List<JLog>,
    val sessions: Map<Long, JSession>,
    /** Routine day `_id` -> name ("Chest day"), used to name sessions. */
    val dayNames: Map<Long, String>,
    /** (exercise log id, set index) -> Jefit set type ("default", "drop", …); only exists since late 2024. */
    val setTypes: Map<Pair<Long, Int>, String>,
    val body: List<JBody>,
    val notes: List<JNote>,
    val customs: List<JCustom>,
) {
    companion object {
        /** PROFILE columns that hold measurements (besides weight). */
        val BODY_COLUMNS = listOf(
            "weight", "fatpercent", "chest", "arms", "waist", "calves", "hips", "thighs", "shoulders", "neck", "forearms",
        )

        fun from(file: JefitFile): JefitData {
            val setting = file.rows(JefitFile.SETTING).firstOrNull().orEmpty()
            val logs = file.rows(JefitFile.EXERCISE_LOGS).mapNotNull { r ->
                val date = r.date("mydate") ?: return@mapNotNull null
                JLog(
                    id = r.long("_id") ?: return@mapNotNull null,
                    date = date,
                    eid = r.long("eid") ?: 0,
                    catalog = r["belongSys"]?.trim() != "0",
                    name = r["ename"].orEmpty().trim(),
                    logs = r["logs"].orEmpty(),
                    sessionId = r.long("belongsession")?.takeIf { it > 0 },
                    logTime = r.long("logTime")?.takeIf { it > 0 },
                )
            }
            val sessions = file.rows(JefitFile.WORKOUT_SESSIONS).mapNotNull { r ->
                val id = r.long("_id") ?: return@mapNotNull null
                JSession(id, r.long("day_id"), r.long("starttime")?.takeIf { it > 0 }, r.long("endtime")?.takeIf { it > 0 })
            }.associateBy { it.id }
            val dayNames = file.tables(JefitFile.ROUTINES)
                .filter { "dayIndex" in it.header && "name" in it.header }
                .flatMap { it.rows }
                .mapNotNull { r -> r.long("_id")?.let { id -> id to r["name"].orEmpty().trim() } }
                .filter { it.second.isNotEmpty() }
                .toMap()
            val setTypes = file.rows(JefitFile.EXERCISE_SET_LOGS).mapNotNull { r ->
                val log = r.long("exercise_log_id") ?: return@mapNotNull null
                val idx = r.long("set_index")?.toInt() ?: return@mapNotNull null
                (log to idx) to r["set_type"].orEmpty().trim()
            }.toMap()
            val body = file.rows(JefitFile.PROFILE).mapNotNull { r ->
                val date = r.date("mydate") ?: return@mapNotNull null
                val values = BODY_COLUMNS.mapNotNull { c -> r.double(c)?.takeIf { it > 0 }?.let { c to it } }.toMap()
                JBody(date, r.long("logTime")?.takeIf { it > 0 }, values)
            }
            val notes = file.rows(JefitFile.NOTES).mapNotNull { r ->
                val date = r.date("mydate") ?: return@mapNotNull null
                val text = r["mynote"].orEmpty().trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                JNote(date, r.long("eid") ?: 0, r["belongSys"]?.trim() != "0", text, r.long("logTime")?.takeIf { it > 0 })
            }
            val customs = file.rows(JefitFile.CUSTOM_EXERCISES).mapNotNull { r ->
                val id = r.long("_id") ?: return@mapNotNull null
                JCustom(id, r["name"].orEmpty().trim())
            }
            return JefitData(
                userId = setting["USERID"].orEmpty().trim().ifEmpty { "unknown" },
                massUnitNow = setting["mass"].orEmpty().trim(),
                logs = logs,
                sessions = sessions,
                dayNames = dayNames,
                setTypes = setTypes,
                body = body,
                notes = notes,
                customs = customs,
            )
        }

        private fun Map<String, String>.long(key: String): Long? = this[key]?.trim()?.toDoubleOrNull()?.toLong()

        private fun Map<String, String>.double(key: String): Double? = this[key]?.trim()?.toDoubleOrNull()

        private fun Map<String, String>.date(key: String): LocalDate? =
            this[key]?.trim()?.takeIf { it.length == ISO_DATE_LENGTH }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

        private const val ISO_DATE_LENGTH = 10
    }
}

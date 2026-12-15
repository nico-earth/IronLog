package app.ironlog.domain.calc

import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.domain.model.ExerciseUsage
import java.text.Normalizer

/**
 * Exercise search (SPEC F2.4): name + aliases, case/diacritic-insensitive, token-prefix match
 * ("inc db" -> "Incline Dumbbell Bench Press"). Ranking: exact > prefix > token match, then usage.
 */
object ExerciseSearch {

    enum class MatchLevel { NONE, TOKEN, PREFIX, EXACT }

    /** Gym shorthand typed in search, expanded to full words. */
    private val ABBREVIATIONS = mapOf(
        "db" to "dumbbell",
        "dbs" to "dumbbell",
        "bb" to "barbell",
        "kb" to "kettlebell",
        "ez" to "ez",
        "sm" to "smith",
        "ohp" to "overhead press",
        "rdl" to "romanian deadlift",
        "sldl" to "stiff legged deadlift",
        "bw" to "bodyweight",
        "ext" to "extension",
        "lat" to "lat",
        "tri" to "triceps",
        "bi" to "biceps",
    )

    fun normalize(s: String): String {
        val noAccents = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        return noAccents.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
    }

    fun tokens(s: String): List<String> = normalize(s).split(' ').filter { it.isNotEmpty() }

    fun matchLevel(query: String, exercise: ExerciseInfo): MatchLevel {
        val q = normalize(query)
        if (q.isEmpty()) return MatchLevel.NONE
        val names = listOf(exercise.name) + exercise.aliases
        var best = MatchLevel.NONE
        for (n in names) {
            val level = matchOne(q, normalize(n))
            if (level > best) best = level
            if (best == MatchLevel.EXACT) break
        }
        return best
    }

    private fun matchOne(q: String, name: String): MatchLevel {
        if (name == q) return MatchLevel.EXACT
        if (name.startsWith(q)) return MatchLevel.PREFIX
        val nameTokens = name.split(' ')
        val qTokens = q.split(' ').flatMap { t -> (ABBREVIATIONS[t] ?: t).split(' ') }
        return if (qTokens.all { qt -> tokenMatches(qt, nameTokens) }) MatchLevel.TOKEN else MatchLevel.NONE
    }

    /** qt prefixes a name token, or a run of consecutive tokens ("pullup" matches "pull up"). */
    private fun tokenMatches(qt: String, nameTokens: List<String>): Boolean {
        for (i in nameTokens.indices) {
            if (nameTokens[i].startsWith(qt)) return true
            val sb = StringBuilder(nameTokens[i])
            var j = i + 1
            while (sb.length < qt.length && j < nameTokens.size) {
                sb.append(nameTokens[j])
                j++
            }
            if (sb.length >= qt.length && sb.startsWith(qt)) return true
        }
        return false
    }

    fun search(
        query: String,
        exercises: List<ExerciseInfo>,
        usage: Map<Long, ExerciseUsage>,
    ): List<ExerciseInfo> = exercises.asSequence()
        .filter { !it.isDeleted }
        .map { it to matchLevel(query, it) }
        .filter { it.second != MatchLevel.NONE }
        .sortedWith(
            compareByDescending<Pair<ExerciseInfo, MatchLevel>> { it.second }
                .thenBy { it.first.isHidden }
                .thenByDescending { usage[it.first.id]?.setCount90d ?: 0 }
                .thenByDescending { usage[it.first.id]?.lastUsedAt ?: 0L }
                .thenByDescending { it.first.isCommon }
                .thenBy { it.first.name.length }
                .thenBy { it.first.name },
        )
        .map { it.first }
        .toList()
}

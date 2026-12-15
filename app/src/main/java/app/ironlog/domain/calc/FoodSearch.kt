package app.ironlog.domain.calc

import java.text.Normalizer

/**
 * Local food search (N2.4, MF0 groundwork): every typed word must start a word of the food's name, brand or
 * aliases, diacritics and case ignored. "white rice cooked" finds "Rice, white, long-grain, regular, enriched,
 * cooked". MF1 adds ranking (recent / slot / shorter names first).
 */
object FoodSearch {
    fun tokens(text: String): List<String> =
        Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
            .replace(DIACRITICS, "")
            .split(NON_WORD)
            .filter { it.isNotEmpty() }

    fun matches(query: String, vararg fields: String?): Boolean {
        val q = tokens(query)
        if (q.isEmpty()) return false
        val words = fields.filterNotNull().flatMap { tokens(it) }
        return q.all { t -> words.any { it.startsWith(t) } }
    }

    private val DIACRITICS = Regex("\\p{Mn}+")
    private val NON_WORD = Regex("[^a-z0-9%]+")
}

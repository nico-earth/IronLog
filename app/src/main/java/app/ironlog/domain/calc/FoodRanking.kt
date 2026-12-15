package app.ironlog.domain.calc

import app.ironlog.domain.model.FoodSource

/** Picker tabs (N2.1). Always opens on [RECENT]; there is no "All": the whole database is reached by search. */
enum class FoodTab(
    val label: String
) {
    RECENT("Recent"),
    RECIPES("Recipes"),
    FREQUENT("Frequent"),
    FAVOURITES("Favourites"),
    MINE("My foods"),
    TEMPLATES("Templates")
}

/** Use of a food in one meal slot. */
data class FoodUse(val foodId: Long, val slotId: Long, val lastAt: Long, val count90: Int)

/** A food prepared for search: words split once, not on every keystroke. */
class SearchableFood(
    val id: Long,
    val name: String,
    brand: String?,
    aliases: String?,
    val source: FoodSource,
    val favourite: Boolean,
    val archived: Boolean = false,
) {
    val nameWords: List<String> = FoodSearch.tokens(name)
    private val words: List<String> =
        (nameWords + FoodSearch.tokens(brand.orEmpty()) + FoodSearch.tokens(aliases.orEmpty())).distinct()

    fun matches(q: List<String>): Boolean = q.all { t -> words.any { it.startsWith(t) } }
}

object FoodRanking {
    const val RECENT_LIMIT = 40
    const val SEARCH_LIMIT = 60

    /** Foods used in this slot first, then the others, each by last use (N2.2). */
    fun recent(uses: List<FoodUse>, slotId: Long?): List<Long> {
        val here = uses.filter { it.slotId == slotId }.sortedByDescending { it.lastAt }.map { it.foodId }
        val other = uses.sortedByDescending { it.lastAt }.map { it.foodId }
        return (here + other).distinct().take(RECENT_LIMIT)
    }

    /** By uses in the last 90 days; uses in this slot count double. */
    fun frequent(uses: List<FoodUse>, slotId: Long?): List<Long> =
        uses.groupBy { it.foodId }
            .mapValues { (_, u) -> u.sumOf { it.count90 * if (it.slotId == slotId) 2 else 1 } to u.maxOf { it.lastAt } }
            .filterValues { it.first > 0 }.entries
            .sortedWith(compareByDescending<Map.Entry<Long, Pair<Int, Long>>> { it.value.first }.thenByDescending { it.value.second })
            .take(RECENT_LIMIT).map { it.key }

    /** Used foods, favourites and own foods first, then names that start with the query, then the shortest names. */
    fun search(foods: List<SearchableFood>, query: String, lastUse: Map<Long, Long>): List<SearchableFood> {
        val q = FoodSearch.tokens(query)
        if (q.isEmpty()) return emptyList()
        return foods.filter { it.matches(q) }.sortedWith(
            compareByDescending<SearchableFood> { lastUse[it.id] ?: 0L }
                .thenBy { if (it.favourite) 0 else 1 }
                .thenBy { if (it.source == FoodSource.GENERIC) 1 else 0 }
                .thenBy { if (it.nameWords.firstOrNull()?.startsWith(q.first()) == true) 0 else 1 }
                .thenBy { it.nameWords.size }
                .thenBy { it.name },
        ).take(SEARCH_LIMIT)
    }
}

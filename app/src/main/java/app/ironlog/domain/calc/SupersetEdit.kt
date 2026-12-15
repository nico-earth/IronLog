package app.ironlog.domain.calc

/**
 * Superset grouping edits in a live workout, on the cards' group numbers in card order. A superset is a run of
 * adjacent cards sharing a number (same rule as [WorkoutFlow.groupMembers] and the routine editor).
 */
object SupersetEdit {
    /** Joins card [index] with its neighbour ([delta] -1 = previous, +1 = next); either side's superset grows. */
    fun link(groups: List<Int?>, index: Int, delta: Int): List<Int?> {
        val other = index + delta
        if (index !in groups.indices || other !in groups.indices || other == index) return groups
        val a = groups[index]
        val b = groups[other]
        val target = b ?: a ?: ((groups.filterNotNull().maxOrNull() ?: 0) + 1)
        val out = groups.mapIndexed { i, g ->
            if (i == index || i == other || (a != null && g == a) || (b != null && g == b)) target else g
        }
        return normalize(out)
    }

    /** Takes card [index] out of its superset; a partner left alone leaves it too. */
    fun unlink(groups: List<Int?>, index: Int): List<Int?> {
        if (index !in groups.indices) return groups
        return normalize(groups.mapIndexed { i, g -> if (i == index) null else g })
    }

    /**
     * Valid groups only: a run of one card isn't a superset (null), and a number used by two separate runs
     * (after a drag or an unlink in the middle) gives the later run a new number, so labels A/B stay honest.
     */
    fun normalize(groups: List<Int?>): List<Int?> {
        val out = MutableList<Int?>(groups.size) { null }
        val used = mutableSetOf<Int>()
        var next = (groups.filterNotNull().maxOrNull() ?: 0) + 1
        var i = 0
        while (i < groups.size) {
            val g = groups[i]
            var j = i
            while (g != null && j + 1 < groups.size && groups[j + 1] == g) j++
            if (g != null && j > i) {
                val id = if (g in used) next++ else g
                used += id
                for (k in i..j) out[k] = id
            }
            i = j + 1
        }
        return out
    }
}

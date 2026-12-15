package app.ironlog.domain.calc.jefit

import app.ironlog.domain.calc.ExerciseSearch
import app.ironlog.domain.model.Equipment
import app.ironlog.domain.model.TrackingType
import kotlinx.serialization.Serializable

/** `assets/import/jefit_map.json`: the hand-checked Jefit name table (validated by `tools/jefit/check_map.py`). */
@Serializable
data class JefitMapFile(val version: Int, val entries: List<JefitMapEntry>)

/** Exactly one of [to] (a library exercise), [create] or [same] (another Jefit name in the table) is set. */
@Serializable
data class JefitMapEntry(
    val jefit: String,
    val to: String? = null,
    val create: JefitCreate? = null,
    val same: String? = null,
)

/** A new exercise of the user's own, copying equipment, muscles, pattern and tracking from [like] unless overridden. */
@Serializable
data class JefitCreate(
    val like: String,
    val name: String? = null,
    val equipment: String? = null,
    val tracking: String? = null,
)

/** An exercise already in the database, as the matcher sees it. */
data class MatchTarget(val id: Long, val name: String, val aliases: List<String> = emptyList())

/** How a proposal was found; USER = picked in the import wizard. */
enum class MatchHow { ALIAS, TABLE, EXACT, TOKENS, CREATE, USER }

sealed interface JefitProposal {
    val how: MatchHow

    data class Existing(val exerciseId: Long, override val how: MatchHow) : JefitProposal

    /** [likeId] null = no model exercise (blank custom exercise). */
    data class Create(
        val name: String,
        val likeId: Long? = null,
        val equipment: Equipment? = null,
        val tracking: TrackingType? = null,
    ) : JefitProposal {
        override val how: MatchHow get() = MatchHow.CREATE
    }
}

/**
 * Proposes an IronLog exercise for each Jefit exercise name. Names are compared normalised (case, accents and
 * punctuation ignored, as in search). Precedence:
 * 1. an alias of an existing exercise (the user's own mappings and earlier imports win),
 * 2. the hand-checked table,
 * 3. the exact name of an existing exercise,
 * 4. the same words in another order, when exactly one exercise has them,
 * 5. otherwise a new exercise with the Jefit name.
 * No fuzzy similarity: in a real export it merged different exercises (Reverse Fly into Fly, External into
 * Internal Rotation).
 */
class JefitMatcher(table: List<JefitMapEntry>, library: List<MatchTarget>) {
    private val entries = table.associateBy { key(it.jefit) }
    private val byName = library.associateBy { key(it.name) }
    private val byAlias = library.flatMap { t -> t.aliases.map { key(it) to t } }.distinctBy { it.first }.toMap()
    private val byTokens = library.groupBy { tokens(it.name) }

    fun match(jefitName: String): JefitProposal {
        val key = key(jefitName)
        byAlias[key]?.let { return JefitProposal.Existing(it.id, MatchHow.ALIAS) }
        resolve(key)?.let { entry -> fromTable(entry)?.let { return it } }
        byName[key]?.let { return JefitProposal.Existing(it.id, MatchHow.EXACT) }
        byTokens[tokens(jefitName)]?.singleOrNull()?.let { return JefitProposal.Existing(it.id, MatchHow.TOKENS) }
        return JefitProposal.Create(jefitName.trim())
    }

    /** Follows `same` links to the entry that decides; null when the name is not in the table or a link is broken. */
    private fun resolve(key: String): JefitMapEntry? {
        var entry = entries[key] ?: return null
        val seen = mutableSetOf(key)
        while (entry.same != null) {
            val next = key(entry.same!!)
            if (!seen.add(next)) return null
            entry = entries[next] ?: return null
        }
        return entry
    }

    private fun fromTable(entry: JefitMapEntry): JefitProposal? {
        entry.to?.let { to -> return byName[key(to)]?.let { JefitProposal.Existing(it.id, MatchHow.TABLE) } }
        val c = entry.create ?: return null
        val name = c.name ?: entry.jefit
        // Created by an earlier import, or the user already made one with this name: reuse it.
        byName[key(name)]?.let { return JefitProposal.Existing(it.id, MatchHow.TABLE) }
        return JefitProposal.Create(
            name = name.trim(),
            likeId = byName[key(c.like)]?.id,
            equipment = c.equipment?.let { e -> Equipment.entries.firstOrNull { it.name == e } },
            tracking = c.tracking?.let { t -> TrackingType.entries.firstOrNull { it.name == t } },
        )
    }

    private companion object {
        fun key(name: String): String = ExerciseSearch.normalize(name)

        fun tokens(name: String): Set<String> = key(name).split(' ').filter { it.isNotEmpty() }.toSet()
    }
}

package app.ironlog.domain.calc

/**
 * "Update routine with today's changes" (SPEC F4.8): which exercises the routine has afterwards, in which order.
 *
 * - An exercise deleted from the workout leaves the routine; one only skipped or not logged stays.
 * - An exercise added to the workout joins it where it stood, if at least one set was logged.
 * - Order and supersets follow the workout.
 * - A swap doesn't count: the slot keeps its exercise ("Always use in routine" changes that, F5.5).
 */
object RoutineWriteBack {
    /** A workout card, in card order. [slotId] is the routine slot it was started from, null when added during the workout. */
    data class Card(
        val slotId: Long?,
        val exerciseId: Long,
        val supersetGroup: Int? = null,
        val logged: Boolean = true,
        val swappedOut: Boolean = false,
    )

    /** An exercise of the routine, in routine order. */
    data class Slot(val id: Long, val exerciseId: Long, val supersetGroup: Int? = null)

    /** A line of the updated routine: slot [slotId] (null = new), from card [card] (null = not in the workout). */
    data class Line(val slotId: Long?, val card: Int?, val supersetGroup: Int?)

    /**
     * [keepMissing]: slots without a card stay. Used when the routine was edited during the workout, as such a slot
     * may be new rather than deleted from the workout.
     */
    fun plan(cards: List<Card>, slots: List<Slot>, keepMissing: Boolean = false): List<Line> {
        val slotOf = claimSlots(cards, slots)
        val lines = cards.mapIndexedNotNull { i, c ->
            val slot = slotOf[i]
            when {
                slot != null -> Line(slot, i, c.supersetGroup).takeIf { i == mainCard(cards, slotOf, slots.first { it.id == slot }) }
                // A slot that's gone was deleted in the routine editor meanwhile: don't bring it back.
                c.slotId == null && c.logged && !c.swappedOut -> Line(null, i, c.supersetGroup)
                else -> null
            }
        }.toMutableList()
        if (keepMissing) {
            slots.forEachIndexed { i, s ->
                if (lines.none { it.slotId == s.id }) {
                    val before = slots.getOrNull(i - 1)?.id
                    lines.add(if (before == null) 0 else lines.indexOfFirst { it.slotId == before } + 1, Line(s.id, null, s.supersetGroup))
                }
            }
        }
        // Never empty a routine from here: a workout cleared of every exercise says nothing about the next one.
        val kept = lines.ifEmpty { slots.map { Line(it.id, null, it.supersetGroup) } }
        val groups = SupersetEdit.normalize(kept.map { it.supersetGroup })
        return kept.mapIndexed { i, l -> l.copy(supersetGroup = groups[i]) }
    }

    /**
     * The slot of each card. An exercise deleted and added back, or added after its slot was swapped to another one,
     * takes its old slot again, so it isn't listed twice and keeps its rest, notes and progression.
     */
    private fun claimSlots(cards: List<Card>, slots: List<Slot>): List<Long?> {
        val ids = slots.map { it.id }.toSet()
        val out = cards.map { c -> c.slotId?.takeIf { it in ids } }.toMutableList()
        cards.forEachIndexed { i, c ->
            if (out[i] == null && !c.swappedOut) {
                out[i] = slots.firstOrNull { s ->
                    s.exerciseId == c.exerciseId && cards.indices.none { out[it] == s.id && cards[it].exerciseId == s.exerciseId }
                }?.id
            }
        }
        return out
    }

    /** Several cards can share a slot (a swap): the one doing the slot's own exercise counts, else the swapped-in one. */
    private fun mainCard(cards: List<Card>, slotOf: List<Long?>, slot: Slot): Int? {
        val sharing = cards.indices.filter { slotOf[it] == slot.id }
        return sharing.firstOrNull { !cards[it].swappedOut && cards[it].exerciseId == slot.exerciseId }
            ?: sharing.firstOrNull { !cards[it].swappedOut }
            ?: sharing.firstOrNull()
    }
}

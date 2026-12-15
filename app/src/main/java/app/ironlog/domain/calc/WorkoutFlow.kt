package app.ironlog.domain.calc

/** Minimal view of the live workout used to decide focus and rest after a ✓ (SPEC F4.1, F4.9). */
data class FlowExercise(
    val id: Long,
    val supersetGroup: Int?,
    /** Set ids in display order with their completion state. */
    val sets: List<FlowSet>,
    val skipped: Boolean = false,
)

data class FlowSet(val id: Long, val completed: Boolean)

data class FlowDecision(
    /** Set to focus next, or null when the workout has no incomplete set left. */
    val nextSetId: Long?,
    /** Whether to start the rest timer now (supersets rest only after the last exercise of the round). */
    val startRest: Boolean,
)

/** Where a tap on a set row really lands once strict set order is applied (see [WorkoutFlow.resolveTap]). */
data class TapResolution(val setId: Long, val redirected: Boolean)

object WorkoutFlow {

    /**
     * Sets of one exercise are logged in order: set 2 can't be ticked or filled in before set 1.
     * A tap on a set past the next incomplete one is sent to that next set instead ([TapResolution.redirected]).
     * Already completed sets stay editable (to fix a typo), and the ✓ of the last completed set can still be
     * undone; a ✓ tap on any other completed set also goes to the next set. Returns null if [tappedId] isn't in [sets].
     */
    fun resolveTap(sets: List<FlowSet>, tappedId: Long, isToggle: Boolean): TapResolution? {
        val tapped = sets.firstOrNull { it.id == tappedId } ?: return null
        val next = sets.firstOrNull { !it.completed }
        val lastCompleted = sets.lastOrNull { it.completed }
        val allowed = when {
            tapped.id == next?.id -> true
            !tapped.completed -> false
            isToggle -> tapped.id == lastCompleted?.id
            else -> true
        }
        return when {
            allowed -> TapResolution(tapped.id, redirected = false)
            next != null -> TapResolution(next.id, redirected = true)
            else -> null
        }
    }

    /**
     * Called after set [completedSetId] of exercise [exerciseId] was ticked. Supersets (consecutive
     * exercises sharing a group): jump to the next member that still has an incomplete set, without rest;
     * after the last member of the round, rest and go back to the first member with sets left.
     */
    fun afterComplete(exercises: List<FlowExercise>, exerciseId: Long, completedSetId: Long): FlowDecision {
        val active = exercises.filterNot { it.skipped }
        val idx = active.indexOfFirst { it.id == exerciseId }
        if (idx < 0) return FlowDecision(firstIncomplete(active), startRest = true)
        val current = active[idx]
        val group = current.supersetGroup
        if (group != null) {
            val members = groupMembers(active, idx)
            val pos = members.indexOfFirst { it.id == exerciseId }
            val laterWithWork = members.drop(pos + 1).firstOrNull { it.nextIncomplete() != null }
            if (laterWithWork != null) return decide(laterWithWork.nextIncomplete(), startRest = false)
            val firstWithWork = members.firstOrNull { it.nextIncomplete() != null }
            if (firstWithWork != null) return decide(firstWithWork.nextIncomplete(), startRest = true)
            val after = active.drop(active.indexOf(members.last()) + 1)
            return FlowDecision(firstIncomplete(after) ?: firstIncomplete(active), startRest = true)
        }
        val sameExercise = current.sets.dropWhile { it.id != completedSetId }.drop(1).firstOrNull { !it.completed }
            ?: current.nextIncomplete()
        if (sameExercise != null) return FlowDecision(sameExercise.id, startRest = true)
        val after = active.drop(idx + 1)
        return FlowDecision(firstIncomplete(after) ?: firstIncomplete(active), startRest = true)
    }

    /** Exercises of the superset containing index [idx]: the consecutive run sharing its group number. */
    fun groupMembers(exercises: List<FlowExercise>, idx: Int): List<FlowExercise> {
        val group = exercises[idx].supersetGroup ?: return listOf(exercises[idx])
        var start = idx
        while (start > 0 && exercises[start - 1].supersetGroup == group) start--
        var end = idx
        while (end < exercises.lastIndex && exercises[end + 1].supersetGroup == group) end++
        return exercises.subList(start, end + 1)
    }

    fun firstIncomplete(exercises: List<FlowExercise>): Long? = exercises.firstNotNullOfOrNull { it.nextIncomplete()?.id }

    private fun FlowExercise.nextIncomplete(): FlowSet? = sets.firstOrNull { !it.completed }

    private fun decide(set: FlowSet?, startRest: Boolean) = FlowDecision(set?.id, startRest)
}

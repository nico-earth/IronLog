package app.ironlog.domain.calc

import app.ironlog.domain.model.Equipment
import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.domain.model.ExerciseUsage
import app.ironlog.domain.model.MuscleGroup

/** Picker tabs (SPEC F2.1). The picker ALWAYS opens on [RECENT]. */
enum class PickerTab(val label: String) { RECENT("Recent"), FREQUENT("Frequent"), FAVORITES("Favorites"), ALL("All") }

/** Quick filter chips under the search box (SPEC F2.5); they apply to every tab and to search. */
data class PickerFilters(
    val muscleGroups: Set<MuscleGroup> = emptySet(),
    val equipment: Set<Equipment> = emptySet(),
) {
    fun matches(e: ExerciseInfo): Boolean {
        val muscleOk = muscleGroups.isEmpty() || e.primaryMuscles.any { it.group in muscleGroups }
        val equipmentOk = equipment.isEmpty() || e.equipment in equipment
        return muscleOk && equipmentOk
    }

    val isEmpty: Boolean get() = muscleGroups.isEmpty() && equipment.isEmpty()
}

object PickerRanking {
    const val RECENT_LIMIT = 30

    /** Recent = exercises with a completed set, newest first, up to 30 (F2.2). */
    fun recent(
        exercises: List<ExerciseInfo>,
        usage: Map<Long, ExerciseUsage>,
        filters: PickerFilters = PickerFilters()
    ): List<ExerciseInfo> =
        exercises.filter { usable(it) && filters.matches(it) && usage[it.id]?.lastUsedAt != null }
            .sortedByDescending { usage[it.id]?.lastUsedAt ?: 0L }
            .take(RECENT_LIMIT)

    /** Frequent = by set count in the last 90 days, ties -> recency (F2.3). */
    fun frequent(
        exercises: List<ExerciseInfo>,
        usage: Map<Long, ExerciseUsage>,
        filters: PickerFilters = PickerFilters()
    ): List<ExerciseInfo> =
        exercises.filter { usable(it) && filters.matches(it) && (usage[it.id]?.setCount90d ?: 0) > 0 }
            .sortedWith(
                compareByDescending<ExerciseInfo> { usage[it.id]?.setCount90d ?: 0 }
                    .thenByDescending { usage[it.id]?.lastUsedAt ?: 0L },
            )

    fun favorites(exercises: List<ExerciseInfo>, filters: PickerFilters = PickerFilters()): List<ExerciseInfo> =
        exercises.filter { usable(it) && it.isFavorite && filters.matches(it) }.sortedBy { it.name.lowercase() }

    fun all(exercises: List<ExerciseInfo>, filters: PickerFilters = PickerFilters()): List<ExerciseInfo> =
        exercises.filter { usable(it) && filters.matches(it) }.sortedBy { it.name.lowercase() }

    fun tab(
        tab: PickerTab,
        exercises: List<ExerciseInfo>,
        usage: Map<Long, ExerciseUsage>,
        filters: PickerFilters = PickerFilters(),
    ): List<ExerciseInfo> = when (tab) {
        PickerTab.RECENT -> recent(exercises, usage, filters)
        PickerTab.FREQUENT -> frequent(exercises, usage, filters)
        PickerTab.FAVORITES -> favorites(exercises, filters)
        PickerTab.ALL -> all(exercises, filters)
    }

    /** Search spans ALL exercises (hidden included, ranked last), regardless of the selected tab (F2.4). */
    fun search(
        query: String,
        exercises: List<ExerciseInfo>,
        usage: Map<Long, ExerciseUsage>,
        filters: PickerFilters = PickerFilters(),
    ): List<ExerciseInfo> = ExerciseSearch.search(query, exercises.filter { filters.matches(it) }, usage)

    private fun usable(e: ExerciseInfo) = !e.isHidden && !e.isDeleted
}

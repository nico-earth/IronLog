package app.ironlog.domain.calc

/**
 * The order sets were actually logged in, across exercises: supersets and "A, B, A, B" alternation show
 * as done, not grouped by exercise. Each set's completedAt is the source; sets without one (old imports)
 * follow in plan order (exercise order, then set number).
 */
object LogOrder {
    fun <T> sorted(items: List<T>, completedAt: (T) -> Long?, exerciseOrder: (T) -> Int, setIndex: (T) -> Int): List<T> =
        items.sortedWith(
            compareBy<T> { if (completedAt(it) == null) 1 else 0 }
                .thenBy { completedAt(it) ?: 0L }
                .thenBy(exerciseOrder)
                .thenBy(setIndex),
        )

    /** 1-based position of each item in logged order, by identity of [key]; items without a time get none. */
    fun <T, K> positions(
        items: List<T>,
        key: (T) -> K,
        completedAt: (T) -> Long?,
        exerciseOrder: (T) -> Int,
        setIndex: (T) -> Int
    ): Map<K, Int> =
        sorted(items.filter { completedAt(it) != null }, completedAt, exerciseOrder, setIndex)
            .withIndex()
            .associate { (i, t) -> key(t) to i + 1 }
}

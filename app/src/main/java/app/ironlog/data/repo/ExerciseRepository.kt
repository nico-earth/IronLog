package app.ironlog.data.repo

import androidx.room.withTransaction
import app.ironlog.data.db.ExerciseAlternativeEntity
import app.ironlog.data.db.ExerciseDao
import app.ironlog.data.db.ExerciseEntity
import app.ironlog.data.db.ExerciseHistoryRow
import app.ironlog.data.db.ExerciseMuscleEntity
import app.ironlog.data.db.IronLogDatabase
import app.ironlog.di.AppScope
import app.ironlog.domain.model.AlternativeSource
import app.ironlog.domain.model.ExerciseDraft
import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.domain.model.ExerciseUsage
import app.ironlog.domain.model.MuscleRole
import app.ironlog.domain.model.PastSet
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn

/** Last finished performance of an exercise (picker subtitles, swap sheet). */
data class LastPerformance(val startedAt: Long, val sets: List<PastSet>)

sealed interface SaveExerciseResult {
    data class Saved(val id: Long) : SaveExerciseResult
    data object NameTaken : SaveExerciseResult
    data object NameEmpty : SaveExerciseResult
}

@Singleton
class ExerciseRepository @Inject constructor(
    private val db: IronLogDatabase,
    private val dao: ExerciseDao,
    private val time: TimeSource,
    @AppScope appScope: CoroutineScope,
) {
    /**
     * The whole library, kept in memory once first collected (NFR-1: picker opens < 150 ms).
     * Room re-emits on any exercise/muscle change, so the cache never goes stale.
     */
    val exercises: Flow<List<ExerciseInfo>> = dao.observeAllWithMuscles()
        .map { list -> list.map { it.toInfo() } }
        .shareIn(appScope, SharingStarted.Lazily, replay = 1)

    /** SPEC §5.6 exercise_usage, 90-day window computed when collection starts. */
    fun usage(): Flow<Map<Long, ExerciseUsage>> =
        dao.observeUsage(time.now() - TimeUnit.DAYS.toMillis(90)).map { rows ->
            rows.associate { it.exerciseId to ExerciseUsage(it.exerciseId, it.lastUsedAt, it.sessionCount90d, it.setCount90d) }
        }

    fun lastPerformances(): Flow<Map<Long, LastPerformance>> = dao.observeLastSets().map { rows ->
        rows.groupBy { it.exerciseId }.mapValues { (_, r) -> LastPerformance(r.first().startedAt, r.map { it.toPastSet() }) }
    }

    /** Only the given exercises; cheap enough to load the live workout instantly. */
    fun observeInfos(ids: Collection<Long>): Flow<Map<Long, ExerciseInfo>> =
        dao.observeWithMusclesByIds(ids.toList()).map { list -> list.map { it.toInfo() }.associateBy { it.id } }

    /** Last finished performance per exercise, ignoring [excludeSessionId]. */
    suspend fun lastPerformancesFor(ids: Collection<Long>, excludeSessionId: Long): Map<Long, LastPerformance> =
        ids.mapNotNull { id ->
            val rows = dao.lastSets(id, excludeSessionId)
            rows.firstOrNull()?.let { id to LastPerformance(it.startedAt, rows.map { r -> r.toPastSet() }) }
        }.toMap()

    suspend fun lastSets(exerciseId: Long, excludeSessionId: Long = -1): List<PastSet> =
        dao.lastSets(exerciseId, excludeSessionId).map { it.toPastSet() }

    /** Completed sets of the last [count] finished sessions, newest session first (progression rules, F12). */
    suspend fun recentSessions(exerciseId: Long, excludeSessionId: Long, count: Int): List<List<PastSet>> =
        dao.recentSessionSets(exerciseId, excludeSessionId, count)
            .groupBy { it.sessionId }.values
            .sortedByDescending { it.first().startedAt }
            .map { rows -> rows.map { it.toPastSet() } }

    fun observeExercise(id: Long): Flow<ExerciseInfo?> = dao.observeWithMuscles(id).map { it?.toInfo() }

    suspend fun getEntity(id: Long): ExerciseEntity? = dao.getById(id)

    suspend fun getInfo(id: Long): ExerciseInfo? = dao.getWithMuscles(id)?.toInfo()

    fun history(exerciseId: Long): Flow<List<ExerciseHistoryRow>> = dao.observeHistory(exerciseId)

    suspend fun draftFor(id: Long): ExerciseDraft? {
        val e = dao.getWithMuscles(id) ?: return null
        val info = e.toInfo()
        return ExerciseDraft(
            id = id,
            name = info.name,
            aliases = info.aliases.joinToString("; "),
            trackingType = info.trackingType,
            category = info.category,
            equipment = info.equipment,
            movementPattern = info.movementPattern,
            mechanic = info.mechanic,
            primaryMuscles = info.primaryMuscles,
            secondaryMuscles = info.secondaryMuscles,
            defaultRestSec = e.exercise.defaultRestSec,
            weightIncrementKg = e.exercise.weightIncrementKg,
            weightUnit = e.exercise.weightUnit,
            notes = e.exercise.notes.orEmpty(),
            isUnilateral = e.exercise.isUnilateral,
        )
    }

    /** Create or update (F1.3). Name must be unique among non-deleted exercises, case-insensitive. */
    suspend fun save(draft: ExerciseDraft): SaveExerciseResult = db.withTransaction {
        val name = draft.name.trim()
        if (name.isEmpty()) return@withTransaction SaveExerciseResult.NameEmpty
        val clash = dao.findByName(name)
        if (clash != null && clash.id != draft.id) return@withTransaction SaveExerciseResult.NameTaken
        val now = time.now()
        val aliases = draft.aliases.split(';').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(";").ifEmpty { null }
        val id = if (draft.id == 0L) {
            dao.insert(
                ExerciseEntity(
                    uuid = UUID.randomUUID().toString(),
                    name = name,
                    aliases = aliases,
                    trackingType = draft.trackingType,
                    category = draft.category,
                    equipment = draft.equipment,
                    movementPattern = draft.movementPattern,
                    mechanic = draft.mechanic,
                    defaultRestSec = draft.defaultRestSec,
                    weightIncrementKg = draft.weightIncrementKg,
                    weightUnit = draft.weightUnit,
                    notes = draft.notes.ifBlank { null },
                    isUnilateral = draft.isUnilateral,
                    isCustom = true,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        } else {
            val old = dao.getById(draft.id) ?: return@withTransaction SaveExerciseResult.NameEmpty
            dao.update(
                old.copy(
                    name = name,
                    aliases = aliases,
                    trackingType = draft.trackingType,
                    category = draft.category,
                    equipment = draft.equipment,
                    movementPattern = draft.movementPattern,
                    mechanic = draft.mechanic,
                    defaultRestSec = draft.defaultRestSec,
                    weightIncrementKg = draft.weightIncrementKg,
                    weightUnit = draft.weightUnit,
                    notes = draft.notes.ifBlank { null },
                    isUnilateral = draft.isUnilateral,
                    updatedAt = now,
                ),
            )
            draft.id
        }
        dao.deleteMuscles(id)
        dao.insertMuscles(
            draft.primaryMuscles.map { ExerciseMuscleEntity(id, it, MuscleRole.PRIMARY) } +
                (draft.secondaryMuscles - draft.primaryMuscles).map { ExerciseMuscleEntity(id, it, MuscleRole.SECONDARY) },
        )
        SaveExerciseResult.Saved(id)
    }

    suspend fun setFavorite(id: Long, favorite: Boolean) = dao.setFavorite(id, favorite, time.now())

    /** Log left and right separately (weight and reps per side), remembered for the exercise (Dec 2026). */
    suspend fun setUnilateral(id: Long, on: Boolean) = dao.setUnilateral(id, on, time.now())

    /** Permanent exercise note (also editable in the exercise editor); blank clears it. */
    suspend fun setNotes(id: Long, notes: String) = dao.setNotes(id, notes.trim().ifEmpty { null }, time.now())

    suspend fun setHidden(id: Long, hidden: Boolean) = dao.setHidden(id, hidden, time.now())

    /** True if any session or routine uses it: deletion is then blocked and "Hide" is offered instead (F1.4). */
    suspend fun isInUse(id: Long): Boolean = dao.historyCount(id) > 0 || dao.routineUseCount(id) > 0

    /** Soft delete (F1.4). Returns false when blocked because history exists. */
    suspend fun delete(id: Long): Boolean {
        if (isInUse(id)) return false
        dao.softDelete(id, time.now())
        return true
    }

    // --- Alternatives (F5.1, F5.6, F1.6) ---

    fun observeAlternatives(exerciseId: Long): Flow<List<ExerciseAlternativeEntity>> = dao.observeAlternativesOf(exerciseId)

    suspend fun alternatives(exerciseId: Long): List<ExerciseAlternativeEntity> = dao.alternativesOf(exerciseId)

    /** Every swap increments LEARNED in both directions (F5.6). */
    suspend fun recordSwap(fromId: Long, toId: Long) = db.withTransaction {
        val now = time.now()
        for ((a, b) in listOf(fromId to toId, toId to fromId)) {
            dao.insertAlternativeIgnore(ExerciseAlternativeEntity(a, b, AlternativeSource.LEARNED, 0, now))
            dao.bumpLearned(a, b, now)
        }
    }

    suspend fun pin(exerciseId: Long, alternativeId: Long) {
        dao.insertAlternativeIgnore(ExerciseAlternativeEntity(exerciseId, alternativeId, AlternativeSource.USER, 0, time.now()))
    }

    suspend fun unpin(exerciseId: Long, alternativeId: Long) = dao.unpin(exerciseId, alternativeId)

    /**
     * Merge [fromId] into [intoId] (SPEC F1.5, e.g. after a Jefit import): every session, routine slot and
     * alternative of [fromId] now points at [intoId]; [fromId]'s name becomes an alias of [intoId] (so search
     * and future imports still find it) and [fromId] is soft-deleted. Returns false if either is missing.
     */
    suspend fun merge(fromId: Long, intoId: Long): Boolean = db.withTransaction {
        if (fromId == intoId) return@withTransaction false
        val from = dao.getById(fromId) ?: return@withTransaction false
        val into = dao.getById(intoId) ?: return@withTransaction false
        val now = time.now()
        dao.repointSessionExercises(fromId, intoId)
        dao.repointSwappedFrom(fromId, intoId)
        dao.repointRoutineExercises(fromId, intoId)
        dao.copyAlternativesFrom(fromId, intoId)
        dao.copyAlternativesTo(fromId, intoId)
        dao.deleteAlternativesOf(fromId)
        val aliases = (into.aliases?.split(';').orEmpty() + from.name + from.aliases?.split(';').orEmpty())
            .map { it.trim() }.filter { it.isNotEmpty() && !it.equals(into.name, ignoreCase = true) }
            .distinctBy { it.lowercase() }
        dao.update(
            into.copy(
                aliases = aliases.joinToString(";").ifEmpty { null },
                isFavorite = into.isFavorite || from.isFavorite,
                photoPath = into.photoPath ?: from.photoPath,
                notes = listOfNotNull(into.notes, from.notes).joinToString("\n").ifEmpty { null },
                updatedAt = now,
            ),
        )
        dao.softDelete(fromId, now)
        true
    }
}

package app.ironlog.data.repo

import androidx.room.withTransaction
import app.ironlog.data.db.CompletedSetRow
import app.ironlog.data.db.IronLogDatabase
import app.ironlog.data.db.ProgressDao
import app.ironlog.data.db.SessionVolumeRow
import app.ironlog.domain.calc.LoggedSet
import app.ironlog.domain.calc.PrHit
import app.ironlog.domain.calc.PrKind
import app.ironlog.domain.calc.Records
import app.ironlog.domain.model.E1rmFormula
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

/** History queries for PRs and charts (SPEC F9). The `set_log.isPr` column is only a cache of [Records]. */
@Singleton
class ProgressRepository @Inject constructor(
    private val db: IronLogDatabase,
    private val dao: ProgressDao,
    private val settings: SettingsRepository,
) {
    fun observeCompletedSets(): Flow<List<CompletedSetRow>> = dao.observeCompletedSets()

    fun observeCompletedSets(exerciseId: Long): Flow<List<CompletedSetRow>> = dao.observeCompletedSetsOf(exerciseId)

    fun observeSessionVolumes(): Flow<List<SessionVolumeRow>> = dao.observeSessionVolumes()

    private suspend fun formula(): E1rmFormula = settings.current().e1rmFormula

    /** Recompute the PR flags of every set of these exercises (after finish, edit, delete, merge, import). */
    suspend fun recomputePrs(exerciseIds: Collection<Long>) {
        if (exerciseIds.isEmpty()) return
        val f = formula()
        db.withTransaction {
            val rows = exerciseIds.chunked(CHUNK).flatMap { dao.completedSetsOf(it) }
            val prIds = Records.compute(rows.map { it.toLogged() }, f).mapNotNull { it.setId }.toSet()
            val toSet = rows.filter { it.setId in prIds && !it.isPr }.map { it.setId }
            val toClear = rows.filter { it.setId !in prIds && it.isPr }.map { it.setId }
            toSet.chunked(CHUNK).forEach { dao.setIsPr(it, true) }
            toClear.chunked(CHUNK).forEach { dao.setIsPr(it, false) }
        }
    }

    suspend fun recomputeForSession(sessionId: Long) = recomputePrs(dao.exerciseIdsOf(sessionId))

    /** Everything, e.g. after the e1RM formula changed or a backup was imported. */
    suspend fun recomputeAll() {
        val ids = db.exerciseDao().getAllWithMuscles().map { it.exercise.id }
        recomputePrs(ids)
    }

    /** PRs of one session vs every session that started before it (finish summary, F4.8 / F9.2). */
    suspend fun sessionPrs(sessionId: Long): List<PrHit> {
        val mine = dao.completedSetsOfSession(sessionId)
        if (mine.isEmpty()) return emptyList()
        val f = formula()
        val startedAt = mine.first().startedAt
        val exerciseIds = mine.map { it.exerciseId }.distinct()
        val earlier = exerciseIds.chunked(CHUNK).flatMap { dao.completedSetsOf(it) }
            .filter { it.sessionId != sessionId && it.startedAt < startedAt }
        val bests = Records.bests(earlier.map { it.toLogged() }, f)
        return mine.map { it.toLogged() }.groupBy { it.exerciseId }.flatMap { (exId, sets) -> Records.sessionHits(sets, bests[exId], f) }
    }

    /** F4.12: PR kinds [setId] just broke (vs history and the rest of this session), most impressive first. */
    suspend fun liveKinds(sessionId: Long, setId: Long): List<PrKind> {
        val mine = dao.completedSetsOfSession(sessionId)
        val set = mine.firstOrNull { it.setId == setId } ?: return emptyList()
        val f = formula()
        val history = dao.completedSetsOf(listOf(set.exerciseId)).filter { it.sessionId != sessionId && it.startedAt < set.startedAt }
        val prior = Records.bests(history.map { it.toLogged() }, f)[set.exerciseId]
        val others = mine.filter { it.exerciseId == set.exerciseId && it.setId != setId }.map { it.toLogged() }
        return Records.liveKinds(set.toLogged(), prior, others, f).sortedBy { it.ordinal }
    }

    companion object {
        /** SQLite's bound-parameter limit is 999. */
        private const val CHUNK = 500
    }
}

/** Sets inside a session are ordered by completion time, then position. */
fun CompletedSetRow.toLogged(): LoggedSet = LoggedSet(
    setId = setId,
    sessionId = sessionId,
    sessionStartedAt = startedAt,
    exerciseId = exerciseId,
    setType = setType,
    weightKg = weightKg,
    reps = reps,
    order = completedAt ?: (startedAt + sortOrder * 1_000L + setIndex),
)

fun localDateOf(epochMs: Long, zoneId: String): LocalDate {
    val zone = runCatching { ZoneId.of(zoneId) }.getOrDefault(ZoneId.systemDefault())
    return Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()
}

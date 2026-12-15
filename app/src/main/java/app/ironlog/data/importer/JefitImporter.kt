package app.ironlog.data.importer

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import app.ironlog.data.db.BodyMetricEntity
import app.ironlog.data.db.ExerciseEntity
import app.ironlog.data.db.IronLogDatabase
import app.ironlog.data.db.SessionEntity
import app.ironlog.data.db.SessionExerciseEntity
import app.ironlog.data.db.SetLogEntity
import app.ironlog.data.repo.ProgressRepository
import app.ironlog.data.repo.TimeSource
import app.ironlog.domain.calc.ExerciseSearch
import app.ironlog.domain.calc.jefit.JefitCsv
import app.ironlog.domain.calc.jefit.JefitData
import app.ironlog.domain.calc.jefit.JefitEras
import app.ironlog.domain.calc.jefit.JefitKind
import app.ironlog.domain.calc.jefit.JefitMapEntry
import app.ironlog.domain.calc.jefit.JefitMapFile
import app.ironlog.domain.calc.jefit.JefitMatcher
import app.ironlog.domain.calc.jefit.JefitPlanner
import app.ironlog.domain.calc.jefit.JefitProposal
import app.ironlog.domain.calc.jefit.JefitSets
import app.ironlog.domain.calc.jefit.MatchTarget
import app.ironlog.domain.model.BodyFatMethod
import app.ironlog.domain.model.Equipment
import app.ironlog.domain.model.ExerciseCategory
import app.ironlog.domain.model.SessionKind
import app.ironlog.domain.model.SessionStatus
import app.ironlog.domain.model.TrackingType
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** One distinct Jefit exercise name; spellings that differ only in case or punctuation share a row. */
data class JefitNameRow(
    /** Normalised name, the key of the import choices. */
    val key: String,
    /** The most used spelling. */
    val jefitName: String,
    val logs: Int,
    /** Jefit custom exercise (not from Jefit's catalog). */
    val custom: Boolean,
    val proposal: JefitProposal,
)

data class JefitReport(
    val sessionsAdded: Int,
    val sessionsAlreadyImported: Int,
    val cardioSessions: Int,
    val setsAdded: Int,
    val bodyAdded: Int,
    val bodyAlreadyThere: Int,
    val exercisesCreated: Int,
    val exercisesMapped: Int,
    val notesAttached: Int,
    val minutesFixed: Int,
    val emptyLogs: Int,
    val skipped: List<String>,
    val distancesFixed: List<String> = emptyList(),
    val firstDate: String?,
    val lastDate: String?,
) {
    /** The saveable import log (jefit-import-log.txt). */
    fun toText(): String = buildString {
        appendLine("IronLog: Jefit import")
        firstDate?.let { appendLine("History: $it to $lastDate") }
        appendLine("Workouts added: $sessionsAdded (of which cardio only: $cardioSessions)")
        appendLine("Workouts already imported earlier: $sessionsAlreadyImported")
        appendLine("Sets added: $setsAdded")
        appendLine("Body entries added: $bodyAdded (already there: $bodyAlreadyThere)")
        appendLine("Exercises: $exercisesMapped mapped to existing ones, $exercisesCreated created")
        appendLine("Notes attached: $notesAttached")
        appendLine("Cardio times typed in minutes, corrected: $minutesFixed")
        appendLine("Exercise entries without any usable set: $emptyLogs")
        if (distancesFixed.isNotEmpty()) {
            appendLine()
            appendLine("Cardio distances with a misplaced decimal point (${distancesFixed.size}):")
            distancesFixed.forEach { appendLine("- $it") }
        }
        appendLine()
        appendLine("Left out (${skipped.size}):")
        skipped.forEach { appendLine("- $it") }
    }
}

/** What [JefitImporter.import] would do, for the wizard's confirm step. */
data class JefitPreview(
    val sessions: Int,
    val alreadyImported: Int,
    val cardioSessions: Int,
    val sets: Int,
    val body: Int,
    val exercisesToCreate: Int,
    val skipped: Int,
    val firstDate: String?,
    val lastDate: String?,
)

/**
 * Jefit CSV import (SPEC F13.4, S21). [proposals] suggests an exercise for every Jefit name; [import] writes
 * everything in one transaction, then recomputes PRs. Re-importing the same (or a newer) export only adds what is
 * new: sessions, sets and body entries get uuids derived from the Jefit account and Jefit's own ids.
 */
@Singleton
class JefitImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: IronLogDatabase,
    private val progress: ProgressRepository,
    private val time: TimeSource,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val table: List<JefitMapEntry> by lazy {
        context.assets.open(MAP_ASSET).use { json.decodeFromString<JefitMapFile>(it.readBytes().decodeToString()).entries }
    }

    /** null when the file is not a Jefit export. */
    suspend fun read(uri: Uri): JefitData? = withContext(Dispatchers.IO) {
        val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } ?: return@withContext null
        parse(text)
    }

    fun parse(text: String): JefitData? = JefitCsv.parse(text).takeIf { it.isJefit }?.let(JefitData::from)

    /** The same matcher the history import uses (aliases saved by it first), for the plan import. */
    suspend fun matcher(): JefitMatcher = JefitMatcher(table, library())

    /** Name, alias and word matching against the library only (no Jefit name table), for other apps' imports. */
    suspend fun libraryMatcher(): JefitMatcher = JefitMatcher(emptyList(), library())

    private suspend fun library(): List<MatchTarget> = db.exerciseDao().getAllWithMuscles().map { e ->
        MatchTarget(
            e.exercise.id,
            e.exercise.name,
            e.exercise.aliases?.split(';')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty(),
        )
    }

    suspend fun proposals(data: JefitData): List<JefitNameRow> {
        val library = db.exerciseDao().getAllWithMuscles().map { e ->
            MatchTarget(
                e.exercise.id,
                e.exercise.name,
                e.exercise.aliases?.split(';')?.map {
                    it.trim()
                }?.filter { it.isNotEmpty() }.orEmpty()
            )
        }
        return withContext(Dispatchers.Default) {
            val matcher = JefitMatcher(table, library)
            data.logs.groupBy { key(it.name) }.map { (key, logs) ->
                val name = logs.groupingBy { it.name }.eachCount().maxBy { it.value }.key.ifBlank { UNNAMED }
                var proposal = matcher.match(name)
                if (proposal is JefitProposal.Create && proposal.likeId == null && proposal.tracking == null) {
                    proposal = proposal.copy(tracking = JefitSets.guessTracking(logs.map { it.logs }))
                }
                JefitNameRow(key, name, logs.size, logs.none { it.catalog }, proposal)
            }.sortedByDescending { it.logs }
        }
    }

    suspend fun preview(data: JefitData, eras: JefitEras, choices: Map<String, JefitProposal>): JefitPreview {
        val dao = db.exerciseDao()
        val tracking = choices.mapValues { (_, p) ->
            when (p) {
                is JefitProposal.Existing -> dao.getById(p.exerciseId)?.trackingType
                is JefitProposal.Create -> p.tracking ?: p.likeId?.let { dao.getById(it)?.trackingType }
            } ?: TrackingType.WEIGHT_REPS
        }
        val toCreate = choices.values.filterIsInstance<JefitProposal.Create>().map { it.name }.distinctBy(::key)
            .count { dao.findByName(it) == null }
        val existing = db.backupDao().sessionUuids().map { it.uuid }.toHashSet()
        return withContext(Dispatchers.Default) {
            val plan = JefitPlanner.plan(data, eras) { JefitSets.kindOf(tracking[key(it)] ?: TrackingType.WEIGHT_REPS) }
            JefitPreview(
                sessions = plan.sessions.size,
                alreadyImported = plan.sessions.count { uuid(data.userId, it.key) in existing },
                cardioSessions = plan.sessions.count { s -> s.exercises.size == 1 && s.exercises.single().kind == JefitKind.CARDIO },
                sets = plan.setCount,
                body = plan.body.size,
                exercisesToCreate = toCreate,
                skipped = plan.skipped.size,
                firstDate = plan.sessions.minOfOrNull { it.date }?.toString(),
                lastDate = plan.sessions.maxOfOrNull { it.date }?.toString(),
            )
        }
    }

    /** Names of library exercises, for the wizard's mapping list. */
    suspend fun names(ids: Collection<Long>): Map<Long, String> =
        ids.distinct().chunked(NAME_CHUNK).flatMap { db.exerciseDao().getByIds(it) }.associate { it.id to it.name }

    /**
     * Imports [data] with the confirmed [eras] and one choice per [JefitNameRow.key]. [onProgress] gets
     * (sessions written, sessions planned).
     */
    suspend fun import(
        data: JefitData,
        eras: JefitEras,
        choices: Map<String, JefitProposal>,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): JefitReport = withContext(Dispatchers.IO) {
        val now = time.now()
        val touched = mutableSetOf<Long>()
        val report = db.withTransaction {
            val exercises = resolveExercises(data, choices, now)
            val tracking = exercises.ids.values.distinct().associateWith { db.exerciseDao().getById(it)!! }
            val plan = JefitPlanner.plan(data, eras) { name ->
                val ex = exercises.ids[key(name)]?.let(tracking::get)
                JefitSets.kindOf(ex?.trackingType ?: TrackingType.WEIGHT_REPS)
            }
            val dao = db.backupDao()
            val skipped = plan.skipped.toMutableList()
            val existingSessions = dao.sessionUuids().map { it.uuid }.toHashSet()
            var added = 0
            var already = 0
            var cardio = 0
            var sets = 0
            for ((i, s) in plan.sessions.withIndex()) {
                if (i % PROGRESS_EVERY == 0) onProgress(i, plan.sessions.size)
                val uuid = uuid(data.userId, s.key)
                if (uuid in existingSessions) {
                    already++
                    continue
                }
                val isCardio = s.exercises.size == 1 && s.exercises.single().kind == JefitKind.CARDIO
                val firstExercise = exercises.ids[key(s.exercises.first().jefitName)]?.let(tracking::get)
                val sessionId = dao.insertSession(
                    SessionEntity(
                        uuid = uuid,
                        name = s.dayName ?: if (isCardio && firstExercise != null) firstExercise.name else DEFAULT_SESSION_NAME,
                        startedAt = s.startedAt,
                        endedAt = s.endedAt,
                        zoneId = s.zone.id,
                        notes = s.notes,
                        status = SessionStatus.FINISHED,
                        kind = if (isCardio) SessionKind.CARDIO else SessionKind.GYM,
                        importSource = SOURCE,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                added++
                if (isCardio) cardio++
                s.exercises.forEachIndexed { order, e ->
                    val exerciseId = exercises.ids[key(e.jefitName)]
                    if (exerciseId == null) {
                        skipped += "${s.date} ${e.jefitName}: no exercise chosen"
                        return@forEachIndexed
                    }
                    val seId = dao.insertSessionExercise(
                        SessionExerciseEntity(sessionId = sessionId, exerciseId = exerciseId, sortOrder = order, notes = e.note),
                    )
                    val doneAt = e.loggedAt?.takeIf { it in s.startedAt..s.endedAt } ?: s.endedAt
                    dao.insertSetLogs(
                        e.sets.mapIndexed { idx, p ->
                            SetLogEntity(
                                uuid = uuid(data.userId, "set:${e.logId}:$idx"),
                                sessionExerciseId = seId,
                                setIndex = idx,
                                setType = p.setType,
                                weightKg = p.weightKg,
                                reps = p.reps,
                                durationSec = p.durationSec,
                                distanceM = p.distanceM,
                                isCompleted = true,
                                completedAt = doneAt,
                                calories = p.calories,
                            )
                        },
                    )
                    sets += e.sets.size
                    touched += exerciseId
                }
            }
            onProgress(plan.sessions.size, plan.sessions.size)
            // Body: skip what an earlier import wrote, and days where that measurement was already entered in IronLog.
            val existingBody = dao.bodyMetrics()
            val bodyUuids = existingBody.map { it.uuid }.toHashSet()
            val bodyDays = existingBody.map { it.date to it.type }.toHashSet()
            val newBody = plan.body.filter { uuid(data.userId, it.key) !in bodyUuids && (it.date.toString() to it.type) !in bodyDays }
            dao.insertBodyMetrics(
                newBody.map {
                    BodyMetricEntity(
                        uuid = uuid(data.userId, it.key),
                        date = it.date.toString(),
                        type = it.type,
                        value = it.value,
                        createdAt = now,
                        updatedAt = now,
                        method = BodyFatMethod.unstated(it.type),
                    )
                },
            )
            JefitReport(
                sessionsAdded = added,
                sessionsAlreadyImported = already,
                cardioSessions = cardio,
                setsAdded = sets,
                bodyAdded = newBody.size,
                bodyAlreadyThere = plan.body.size - newBody.size,
                exercisesCreated = exercises.created,
                exercisesMapped = exercises.mapped,
                notesAttached = plan.notesAttached,
                minutesFixed = plan.minutesFixed,
                emptyLogs = plan.emptyLogs,
                skipped = skipped,
                distancesFixed = plan.distancesFixed,
                firstDate = plan.sessions.minOfOrNull { it.date }?.toString(),
                lastDate = plan.sessions.maxOfOrNull { it.date }?.toString(),
            )
        }
        progress.recomputePrs(touched)
        report
    }

    private class Resolved(val ids: Map<String, Long>, val created: Int, val mapped: Int)

    /** Creates the new exercises and saves every Jefit spelling as an alias, so the next import maps them by itself. */
    private suspend fun resolveExercises(data: JefitData, choices: Map<String, JefitProposal>, now: Long): Resolved {
        val dao = db.exerciseDao()
        val byName = mutableMapOf<String, Long>()
        var created = 0
        var mapped = 0
        val ids = choices.mapValues { (_, p) ->
            when (p) {
                is JefitProposal.Existing -> p.exerciseId.also { mapped++ }
                is JefitProposal.Create -> byName.getOrPut(key(p.name)) {
                    dao.findByName(p.name)?.id ?: createExercise(p, now).also { created++ }
                }
            }
        }
        val spellings = data.logs.map { it.name }.filter { it.isNotBlank() }.distinct().groupBy(::key)
        ids.entries.groupBy({ it.value }, { it.key }).forEach { (id, keys) ->
            val e = dao.getById(id) ?: return@forEach
            val current = e.aliases?.split(';')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            val known = (current + e.name).map(::key).toMutableSet()
            val add = keys.flatMap { spellings[it].orEmpty() }.filter { known.add(key(it)) }
            if (add.isNotEmpty()) dao.update(e.copy(aliases = (current + add).joinToString(";"), updatedAt = now))
        }
        return Resolved(ids, created, mapped)
    }

    suspend fun createExercise(c: JefitProposal.Create, now: Long): Long {
        val dao = db.exerciseDao()
        val like = c.likeId?.let { dao.getWithMuscles(it) }
        val base = like?.exercise
        val tracking = c.tracking ?: base?.trackingType ?: TrackingType.WEIGHT_REPS
        val id = dao.insert(
            ExerciseEntity(
                uuid = UUID.randomUUID().toString(),
                name = c.name,
                trackingType = tracking,
                category = base?.category
                    ?: if (tracking == TrackingType.DISTANCE_DURATION) ExerciseCategory.CARDIO else ExerciseCategory.STRENGTH,
                equipment = c.equipment ?: base?.equipment ?: Equipment.OTHER,
                movementPattern = base?.movementPattern,
                mechanic = base?.mechanic,
                isUnilateral = base?.isUnilateral ?: false,
                defaultRestSec = base?.defaultRestSec,
                isCustom = true,
                createdAt = now,
                updatedAt = now,
            ),
        )
        like?.muscles?.takeIf { it.isNotEmpty() }?.let { m -> dao.insertMuscles(m.map { it.copy(exerciseId = id) }) }
        return id
    }

    companion object {
        const val SOURCE = "jefit"
        const val MAP_ASSET = "import/jefit_map.json"
        const val DEFAULT_SESSION_NAME = "Jefit workout"
        private const val UNNAMED = "Jefit exercise"
        private const val PROGRESS_EVERY = 25
        private const val NAME_CHUNK = 500

        fun key(name: String): String = ExerciseSearch.normalize(name)

        /** Same account + same Jefit key -> same uuid, so a re-import skips what is already there. */
        fun uuid(userId: String, key: String): String = UUID.nameUUIDFromBytes("jefit:$userId:$key".toByteArray()).toString()
    }
}

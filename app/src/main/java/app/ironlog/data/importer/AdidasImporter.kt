package app.ironlog.data.importer

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import app.ironlog.data.backup.AutoBackupScheduler
import app.ironlog.data.db.IronLogDatabase
import app.ironlog.data.db.SessionEntity
import app.ironlog.data.db.SessionExerciseEntity
import app.ironlog.data.db.SetLogEntity
import app.ironlog.data.repo.ImportOutcome
import app.ironlog.data.repo.ProgressRepository
import app.ironlog.data.repo.RunRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.TimeSource
import app.ironlog.domain.calc.GpxTrack
import app.ironlog.domain.calc.adidas.AdidasExercises
import app.ironlog.domain.calc.adidas.AdidasExport
import app.ironlog.domain.calc.adidas.AdidasSession
import app.ironlog.domain.calc.adidas.AdidasSide
import app.ironlog.domain.calc.adidas.AdidasSport
import app.ironlog.domain.calc.jefit.JefitProposal
import app.ironlog.domain.model.ActivityType
import app.ironlog.domain.model.Equipment
import app.ironlog.domain.model.SessionKind
import app.ironlog.domain.model.SessionStatus
import app.ironlog.domain.model.TrackingType
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the export holds, before importing; counts exclude nothing (the importer skips what is already there). */
data class AdidasPreview(
    val sessions: List<AdidasSession>,
    val gpsStems: Set<String>,
    val runs: Int,
    val walks: Int,
    val trainings: Int,
    val withoutGps: Int,
    val other: Int,
    val runM: Double,
    val walkM: Double,
    val firstDate: String?,
    val lastDate: String?,
    /** Sessions an earlier Adidas import already added. */
    val alreadyImported: Int,
    /** Runs/walks that overlap one recorded in IronLog (or imported from GPX): skipped. */
    val overlapping: Int,
    val exercisesMatched: Int,
    val exercisesNew: Int,
    val unnamedSets: Int,
)

data class AdidasReport(
    val runs: Int,
    val walks: Int,
    val cardio: Int,
    val trainings: Int,
    val sets: Int,
    val exercisesCreated: Int,
    val alreadyImported: Int,
    val overlapping: Int,
    val failed: List<String>,
)

/**
 * Adidas Running export import (M5, F13.5): runs and walks with GPS become finished GPS activities (route, splits,
 * best efforts); runs/walks without GPS become cardio entries; Adidas Training workouts become gym sessions of
 * bodyweight exercises (sets with time, and the target reps for rep-based exercises). Re-importing adds nothing.
 */
@Singleton
class AdidasImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: IronLogDatabase,
    private val runs: RunRepository,
    private val jefit: JefitImporter,
    private val progress: ProgressRepository,
    private val settings: SettingsRepository,
    private val autoBackup: AutoBackupScheduler,
    private val time: TimeSource,
) {
    private val copy: File get() = File(context.cacheDir, "adidas-import.zip")

    /** Copies the picked ZIP to the cache (ZipFile needs random access) and reads every session. null = not an Adidas export. */
    suspend fun read(uri: Uri): AdidasPreview? = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(uri)?.use { input -> copy.outputStream().use { input.copyTo(it) } }
            ?: return@withContext null
        val (sessions, gps) = ZipFile(copy).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
            val sessions = names.filter(AdidasExport::isSessionEntry).mapNotNull { name ->
                val entry = zip.getEntry(name)
                if (entry.size > MAX_SESSION_BYTES) return@mapNotNull null
                AdidasExport.parseSession(AdidasExport.stemOf(name), zip.getInputStream(entry).use { it.readBytes().decodeToString() })
            }
            sessions to names.filter { it.startsWith(AdidasExport.GPS_DIR) && it.endsWith(".json") }.map(AdidasExport::stemOf).toSet()
        }
        // The export can hold the same session twice (same id, two files): keep one.
        val unique = sessions.distinctBy { it.id }
        if (unique.isEmpty()) {
            copy.delete()
            return@withContext null
        }
        preview(unique, gps)
    }

    private suspend fun preview(sessions: List<AdidasSession>, gps: Set<String>): AdidasPreview {
        val existing = existingUuids()
        val imported = db.gpsDao().finished().filter { it.importSource == SOURCE }.mapNotNull { it.sourceId }.toSet()
        val recorded = recordedSpans()
        val tracked = sessions.filter { it.sport == AdidasSport.RUN || it.sport == AdidasSport.WALK }
        val withGps = tracked.filter { it.fileStem in gps }
        val decisions = decide(sessions)
        val matched = decisions.values.count { it is Decision.Use }
        val dates = sessions.map { Instant.ofEpochMilli(it.startMs).atZone(ZoneId.of(it.zoneId)).toLocalDate() }
        return AdidasPreview(
            sessions = sessions,
            gpsStems = gps,
            runs = withGps.count { it.sport == AdidasSport.RUN },
            walks = withGps.count { it.sport == AdidasSport.WALK },
            trainings = sessions.count { it.sport == AdidasSport.TRAINING && it.training != null },
            withoutGps = tracked.size - withGps.size,
            other = sessions.count { it.sport == AdidasSport.OTHER },
            runM = withGps.filter { it.sport == AdidasSport.RUN }.sumOf { it.distanceM ?: 0.0 },
            walkM = withGps.filter { it.sport == AdidasSport.WALK }.sumOf { it.distanceM ?: 0.0 },
            firstDate = dates.minOrNull()?.toString(),
            lastDate = dates.maxOrNull()?.toString(),
            alreadyImported = sessions.count { it.id in imported || uuid(it.id) in existing },
            overlapping = withGps.count { s -> s.id !in imported && recorded.any { it.overlaps(s) } },
            exercisesMatched = matched,
            exercisesNew = decisions.size - matched,
            unnamedSets = sessions.sumOf { it.training?.unnamedSets ?: 0 },
        )
    }

    suspend fun import(
        preview: AdidasPreview,
        include: Set<AdidasSport>,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): AdidasReport = withContext(Dispatchers.IO) {
        val unit = settings.current().unitDistance
        val recorded = recordedSpans()
        val existing = existingUuids()
        val todo = preview.sessions.filter { it.sport in include }.sortedBy { it.startMs }
        var runCount = 0
        var walkCount = 0
        var cardio = 0
        var trainings = 0
        var sets = 0
        var already = 0
        var overlapping = 0
        val failed = mutableListOf<String>()
        val exercises = if (AdidasSport.TRAINING in include) resolveExercises(todo) else Resolved(emptyMap(), emptySet(), 0)
        val touched = mutableSetOf<Long>()
        ZipFile(copy).use { zip ->
            todo.forEachIndexed { i, s ->
                if (i % PROGRESS_EVERY == 0) onProgress(i, todo.size)
                if (uuid(s.id) in existing) {
                    already++
                    return@forEachIndexed
                }
                runCatching {
                    when (s.sport) {
                        AdidasSport.RUN, AdidasSport.WALK -> {
                            val points = if (s.fileStem in preview.gpsStems) {
                                val entry = zip.getEntry(AdidasExport.gpsEntryFor(s.fileStem))
                                AdidasExport.splitTooFast(
                                    AdidasExport.parseTrack(
                                        zip.getInputStream(entry).use {
                                            it.readBytes().decodeToString()
                                        }
                                    )
                                )
                            } else {
                                emptyList()
                            }
                            if (points.size < 2) {
                                if (insertCardio(s, existing)) cardio++ else already++
                                return@runCatching
                            }
                            if (recorded.any { it.overlaps(s) }) {
                                overlapping++
                                return@runCatching
                            }
                            val type = if (s.sport == AdidasSport.RUN) ActivityType.RUN else ActivityType.WALK
                            val track = GpxTrack(name = s.notes, type = null, points = points, timed = true)
                            when (runs.importTrack(track, type, unit, SOURCE, s.id, s.zoneId, notifyBackup = false)) {
                                is ImportOutcome.Added -> if (type == ActivityType.RUN) runCount++ else walkCount++
                                ImportOutcome.Duplicate -> already++
                                else -> failed += "${date(s)} ${type.label}: no usable GPS points"
                            }
                        }
                        AdidasSport.TRAINING -> {
                            val added = insertTraining(s, exercises)
                            if (added > 0) {
                                trainings++
                                sets += added
                                touched += s.training!!.sets.mapNotNull { exercises.ids[it.exerciseId] }
                            }
                        }
                        AdidasSport.OTHER -> Unit
                    }
                }.onFailure { e -> failed += "${date(s)}: ${e.message}" }
            }
        }
        onProgress(todo.size, todo.size)
        progress.recomputePrs(touched)
        autoBackup.dataChanged()
        copy.delete()
        AdidasReport(runCount, walkCount, cardio, trainings, sets, exercises.created, already, overlapping, failed)
    }

    /** Drops the cached copy when the user leaves without importing. */
    fun discard() {
        copy.delete()
    }

    private class Span(val start: Long, val end: Long) {
        fun overlaps(s: AdidasSession) = s.startMs < end && start < s.endMs
    }

    /** Activities not from this importer: a run recorded in IronLog (or imported from GPX) wins over the Adidas copy. */
    private suspend fun recordedSpans(): List<Span> =
        db.gpsDao().finished().filter { it.importSource != SOURCE }.map { Span(it.startedAt, it.endedAt ?: it.startedAt) }

    private suspend fun existingUuids(): Set<String> = db.backupDao().sessionUuids().map { it.uuid }.toHashSet()

    /** Base exercise id → (rep-based sets, time-based sets), over every training workout. */
    private fun trainingExercises(sessions: List<AdidasSession>): Map<String, Pair<Int, Int>> {
        val out = linkedMapOf<String, Pair<Int, Int>>()
        sessions.mapNotNull { it.training }.flatMap { it.sets }.forEach { set ->
            val (reps, timed) = out[set.exerciseId] ?: (0 to 0)
            out[set.exerciseId] = if (set.targetReps != null) reps + 1 to timed else reps to timed + 1
        }
        return out
    }

    private sealed interface Decision {
        data class Use(val exerciseId: Long, val timed: Boolean) : Decision

        data class Create(val name: String, val timed: Boolean) : Decision
    }

    /**
     * Per Adidas exercise: the library exercise when one matches and fits (it records time, or Adidas only ever used
     * reps for it), else a new bodyweight exercise that records time whenever Adidas timed it at least once, so no
     * set shows up empty.
     */
    private suspend fun decide(sessions: List<AdidasSession>): Map<String, Decision> {
        val matcher = jefit.libraryMatcher()
        val dao = db.exerciseDao()
        return trainingExercises(sessions).mapValues { (base, counts) ->
            val usesTime = counts.second > 0
            val found = (matcher.match(AdidasExercises.target(base)) as? JefitProposal.Existing)?.let { dao.getById(it.exerciseId) }
            val foundTimed = found != null && !found.trackingType.usesReps
            when {
                found != null && (foundTimed || !usesTime) -> Decision.Use(found.id, foundTimed)
                else -> {
                    val name = AdidasExercises.displayName(base)
                    val same = dao.findByName(name)
                    if (same != null && (!same.trackingType.usesReps || !usesTime)) {
                        Decision.Use(same.id, !same.trackingType.usesReps)
                    } else if (same == null) {
                        Decision.Create(name, usesTime)
                    } else {
                        // The name is taken by a reps exercise: a timed twin (found again on a re-import).
                        val twin = "$name (timed)"
                        dao.findByName(twin)?.let { Decision.Use(it.id, timed = true) } ?: Decision.Create(twin, timed = true)
                    }
                }
            }
        }
    }

    private class Resolved(val ids: Map<String, Long>, val timed: Set<Long>, val created: Int)

    private suspend fun resolveExercises(sessions: List<AdidasSession>): Resolved {
        val now = time.now()
        var created = 0
        val timed = mutableSetOf<Long>()
        val ids = decide(sessions).mapValues { (_, d) ->
            when (d) {
                is Decision.Use -> d.exerciseId.also { if (d.timed) timed += it }
                is Decision.Create -> {
                    val existing = db.exerciseDao().findByName(d.name)?.id
                    (
                        existing ?: jefit.createExercise(
                            JefitProposal.Create(
                                name = d.name,
                                equipment = Equipment.BODYWEIGHT,
                                tracking = if (d.timed) TrackingType.DURATION else TrackingType.BODYWEIGHT_REPS,
                            ),
                            now,
                        ).also { created++ }
                        ).also { if (d.timed) timed += it }
                }
            }
        }
        return Resolved(ids, timed, created)
    }

    /** One gym session; returns the number of sets written (0 = nothing to write). */
    private suspend fun insertTraining(s: AdidasSession, exercises: Resolved): Int = db.withTransaction {
        val t = s.training ?: return@withTransaction 0
        if (t.sets.isEmpty()) return@withTransaction 0
        val now = time.now()
        val dao = db.backupDao()
        val sessionId = dao.insertSession(
            SessionEntity(
                uuid = uuid(s.id),
                name = TRAINING_NAME,
                startedAt = s.startMs,
                endedAt = s.endMs,
                zoneId = s.zoneId,
                notes = trainingNotes(s),
                status = SessionStatus.FINISHED,
                kind = SessionKind.GYM,
                importSource = SOURCE,
                createdAt = now,
                updatedAt = now,
            ),
        )
        var written = 0
        t.sets.groupBy { it.exerciseId }.entries.forEachIndexed { order, (base, list) ->
            val exerciseId = exercises.ids[base] ?: return@forEachIndexed
            val timed = exerciseId in exercises.timed
            val seId = dao.insertSessionExercise(SessionExerciseEntity(sessionId = sessionId, exerciseId = exerciseId, sortOrder = order))
            dao.insertSetLogs(
                list.mapIndexed { idx, set ->
                    SetLogEntity(
                        uuid = uuid("${s.id}:$base:$idx"),
                        sessionExerciseId = seId,
                        setIndex = idx,
                        reps = set.targetReps,
                        durationSec = set.durationSec,
                        isCompleted = true,
                        completedAt = (s.startMs + set.endOffsetSec * MS).coerceAtMost(s.endMs),
                        // A timed exercise shows no reps column: keep Adidas's target in the note.
                        notes = listOfNotNull(
                            when (set.side) {
                                AdidasSide.LEFT -> "Left"
                                AdidasSide.RIGHT -> "Right"
                                null -> null
                            },
                            set.targetReps?.takeIf { timed }?.let { "target $it reps" },
                        ).joinToString(" · ").ifEmpty { null },
                    )
                },
            )
            written += list.size
        }
        written
    }

    /** A run or walk without GPS (treadmill, indoor): a cardio entry. false = already there. */
    private suspend fun insertCardio(s: AdidasSession, existing: Set<String>): Boolean = db.withTransaction {
        if (uuid(s.id) in existing) return@withTransaction false
        val now = time.now()
        val name = if (s.sport == AdidasSport.RUN) "Treadmill" else "Treadmill Walk"
        val exerciseId = when (val p = jefit.matcher().match(name)) {
            is JefitProposal.Existing -> p.exerciseId
            is JefitProposal.Create -> jefit.createExercise(p.copy(tracking = TrackingType.DISTANCE_DURATION), now)
        }
        val dao = db.backupDao()
        val sessionId = dao.insertSession(
            SessionEntity(
                uuid = uuid(s.id),
                name = name,
                startedAt = s.startMs,
                endedAt = s.endMs,
                zoneId = s.zoneId,
                notes = listOfNotNull(s.notes, "Imported from Adidas Running").joinToString("\n"),
                status = SessionStatus.FINISHED,
                kind = SessionKind.CARDIO,
                importSource = SOURCE,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val seId = dao.insertSessionExercise(SessionExerciseEntity(sessionId = sessionId, exerciseId = exerciseId, sortOrder = 0))
        dao.insertSetLogs(
            listOf(
                SetLogEntity(
                    uuid = uuid("${s.id}:cardio"),
                    sessionExerciseId = seId,
                    setIndex = 0,
                    durationSec = (s.durationMs / MS).toInt(),
                    distanceM = s.distanceM,
                    calories = s.calories,
                    avgHr = s.avgHr,
                    maxHr = s.maxHr,
                    isCompleted = true,
                    completedAt = s.endMs,
                ),
            ),
        )
        true
    }

    private fun date(s: AdidasSession) = Instant.ofEpochMilli(s.startMs).atZone(ZoneId.of(s.zoneId)).toLocalDate().toString()

    companion object {
        const val SOURCE = "adidas"
        const val TRAINING_NAME = "Adidas Training"
        private const val MS = 1000L
        private const val PROGRESS_EVERY = 20
        private const val MAX_SESSION_BYTES = 5L * 1024 * 1024

        private val BODY_PARTS = mapOf(
            "abs_core" to "Abs & core",
            "upper_body" to "Upper body",
            "butt" to "Glutes",
            "arms" to "Arms",
            "legs" to "Legs",
            "full_body" to "Full body",
        )

        /** Same Adidas id → same uuid, so a re-import skips it. */
        fun uuid(key: String): String = UUID.nameUUIDFromBytes("adidas:$key".toByteArray()).toString()

        fun trainingNotes(s: AdidasSession): String {
            val t = s.training
            return buildList {
                s.notes?.let(::add)
                t?.planWeek?.let { add("Adidas training plan, week $it") }
                if (t?.tabata == true) add("Tabata")
                t?.bodyParts?.takeIf { it.isNotEmpty() }?.let { parts ->
                    add("Focus: " + parts.joinToString(", ") { BODY_PARTS[it] ?: it.replace('_', ' ') })
                }
                s.feeling?.let { add("Feeling: ${it.replace('_', ' ')}") }
                s.calories?.let { add("$it kcal") }
                if (t?.completed == false) add("Stopped early in Adidas Training")
                t?.unnamedSets?.takeIf {
                    it > 0
                }?.let { add("$it sets from a video workout had no exercise name in the export and were left out") }
                add("Reps are Adidas's targets; times are the time spent. Imported from Adidas Training.")
            }.joinToString("\n")
        }
    }
}

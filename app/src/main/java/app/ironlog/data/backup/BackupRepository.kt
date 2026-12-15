package app.ironlog.data.backup

import androidx.room.withTransaction
import app.ironlog.data.db.AiReviewEntity
import app.ironlog.data.db.BackupDao
import app.ironlog.data.db.BarEntity
import app.ironlog.data.db.BodyMetricEntity
import app.ironlog.data.db.ExerciseAlternativeEntity
import app.ironlog.data.db.ExerciseEntity
import app.ironlog.data.db.ExerciseMuscleEntity
import app.ironlog.data.db.GpsActivityEntity
import app.ironlog.data.db.GpsDao
import app.ironlog.data.db.GpsPointEntity
import app.ironlog.data.db.GpsSplitEntity
import app.ironlog.data.db.IronLogDatabase
import app.ironlog.data.db.PlateEntity
import app.ironlog.data.db.ProgramDayEntity
import app.ironlog.data.db.ProgramEntity
import app.ironlog.data.db.RoutineEntity
import app.ironlog.data.db.RoutineExerciseEntity
import app.ironlog.data.db.RoutineSetEntity
import app.ironlog.data.db.SessionEntity
import app.ironlog.data.db.SessionExerciseEntity
import app.ironlog.data.db.SetLogEntity
import app.ironlog.data.db.StepDayEntity
import app.ironlog.data.importer.JefitImporter
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.TimeSource
import app.ironlog.domain.calc.CardioPart
import app.ironlog.domain.model.ActivityStatus
import app.ironlog.domain.model.AppSettings
import app.ironlog.domain.model.BodyFatMethod
import app.ironlog.domain.model.ProgressionRule
import app.ironlog.domain.model.SessionStatus
import java.io.InputStream
import java.io.OutputStream
import java.time.DayOfWeek
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

enum class ImportMode { REPLACE_ALL, MERGE }

private const val POINT_CHUNK = 500

data class ImportReport(
    val exercises: Int,
    val routines: Int,
    val programs: Int,
    val sessions: Int,
    val sets: Int,
    val skipped: Int,
    val bodyMetrics: Int = 0,
    val activities: Int = 0,
    /** Meal logger diary entries (v5). */
    val foodLogs: Int = 0,
)

class BackupFormatException(message: String) : Exception(message)

/** Backup data mapping and JSON (SPEC F13.1). Zip files with photos: [BackupArchive]; SAF IO in the UI layer. */
@Singleton
class BackupRepository @Inject constructor(
    private val db: IronLogDatabase,
    private val dao: BackupDao,
    private val gps: GpsDao,
    private val settingsRepository: SettingsRepository,
    private val time: TimeSource,
    private val nutrition: NutritionBackup,
) {
    val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    /** Whole backup as one string: for tests and small data only; real backups stream through [BackupArchive]. */
    suspend fun exportJson(): String = json.encodeToString(BackupFile.serializer(), export())

    /** Streams [file] as compact JSON (a full history is ~100 MB pretty-printed: never build it as one string). */
    @OptIn(ExperimentalSerializationApi::class)
    fun writeJson(file: BackupFile, out: OutputStream) = compact.encodeToStream(BackupFile.serializer(), file, out)

    fun parse(text: String): BackupFile = check {
        json.decodeFromString(BackupFile.serializer(), text)
    }

    @OptIn(ExperimentalSerializationApi::class)
    fun parse(input: InputStream): BackupFile = check {
        json.decodeFromStream(BackupFile.serializer(), input)
    }

    private val compact = Json(json) { prettyPrint = false }

    private inline fun check(decode: () -> BackupFile): BackupFile {
        val file = try {
            decode()
        } catch (e: Exception) {
            throw BackupFormatException("Not an IronLog backup: ${e.message}")
        }
        val problem = when {
            file.format != BackupFile.FORMAT -> "Unknown format '${file.format}'"
            file.version > BackupFile.VERSION -> "Backup version ${file.version} is newer than this app"
            else -> null
        }
        if (problem != null) throw BackupFormatException(problem)
        return file
    }

    suspend fun export(): BackupFile = db.withTransaction {
        val exercises = dao.exercises().sortedBy { it.id }
        val exUuid = exercises.associate { it.id to it.uuid }
        val musclesByEx = dao.exerciseMuscles().groupBy { it.exerciseId }
        val routines = dao.routines().sortedBy { it.id }
        val routineUuid = routines.associate { it.id to it.uuid }
        val reByRoutine = dao.routineExercises().groupBy {
            it.routineId
        }.mapValues { (_, l) -> l.sortedWith(compareBy({ it.sortOrder }, { it.id })) }
        val slotRef = reByRoutine.flatMap { (rid, list) ->
            list.mapIndexed { i, re -> re.id to BSlotRef(routineUuid.getValue(rid), i) }
        }.toMap()
        val setsByRe = dao.routineSets().groupBy { it.routineExerciseId }
        val programs = dao.programs().sortedBy { it.id }
        val programUuid = programs.associate { it.id to it.uuid }
        val daysByProgram = dao.programDays().groupBy {
            it.programId
        }.mapValues { (_, l) -> l.sortedWith(compareBy({ it.dayIndex }, { it.id })) }
        val dayRef = daysByProgram.flatMap { (pid, list) ->
            list.mapIndexed { i, d -> d.id to BDayRef(programUuid.getValue(pid), i) }
        }.toMap()
        val s = settingsRepository.current()
        val sessionRows = dao.sessions().sortedBy { it.id }
        val sessionUuid = sessionRows.associate { it.id to it.uuid }

        BackupFile(
            exportedAt = time.now(),
            exercises = exercises.map { e ->
                BExercise(
                    uuid = e.uuid, name = e.name, aliases = e.aliases, trackingType = e.trackingType, category = e.category,
                    equipment = e.equipment, movementPattern = e.movementPattern, mechanic = e.mechanic, isUnilateral = e.isUnilateral,
                    defaultRestSec = e.defaultRestSec, weightIncrementKg = e.weightIncrementKg, barWeightKg = e.barWeightKg,
                    notes = e.notes, videoUrl = e.videoUrl, isCustom = e.isCustom, isFavorite = e.isFavorite, isHidden = e.isHidden,
                    isCommon = e.isCommon, weightUnit = e.weightUnit, sourceId = e.sourceId, deletedAt = e.deletedAt,
                    createdAt = e.createdAt, updatedAt = e.updatedAt,
                    muscles = musclesByEx[e.id].orEmpty().sortedWith(
                        compareBy({
                            it.role
                        }, { it.muscle })
                    ).map { BMuscle(it.muscle, it.role) },
                    photo = e.photoPath,
                )
            },
            alternatives = dao.alternatives().map {
                BAlternative(exUuid.getValue(it.exerciseId), exUuid.getValue(it.alternativeId), it.source, it.useCount, it.lastUsedAt)
            }.sortedWith(compareBy({ it.exerciseUuid }, { it.alternativeUuid }, { it.source })),
            routines = routines.map { r ->
                BRoutine(
                    uuid = r.uuid,
                    name = r.name,
                    notes = r.notes,
                    sortOrder = r.sortOrder,
                    lastPerformedAt = r.lastPerformedAt,
                    createdAt = r.createdAt,
                    updatedAt = r.updatedAt,
                    progression = r.progression,
                    exercises = reByRoutine[r.id].orEmpty().map { re ->
                        BRoutineExercise(
                            exerciseUuid = exUuid.getValue(re.exerciseId),
                            sortOrder = re.sortOrder,
                            supersetGroup = re.supersetGroup,
                            restSec = re.restSec,
                            notes = re.notes,
                            progression = re.progression,
                            progressionOwn = re.progressionOwn,
                            sets = setsByRe[re.id].orEmpty().sortedBy { it.setIndex }.map {
                                BRoutineSet(
                                    it.setIndex,
                                    it.setType,
                                    it.targetRepsMin,
                                    it.targetRepsMax,
                                    it.targetWeightKg,
                                    it.targetRpe,
                                    it.targetDurationSec,
                                    it.targetDistanceM
                                )
                            },
                        )
                    },
                )
            },
            programs = programs.map { p ->
                BProgram(
                    uuid = p.uuid, name = p.name, notes = p.notes, isActive = p.isActive, currentDayIndex = p.currentDayIndex,
                    scheduleMode = p.scheduleMode, createdAt = p.createdAt, updatedAt = p.updatedAt,
                    days = daysByProgram[p.id].orEmpty().map { d ->
                        BProgramDay(d.dayIndex, d.label, d.type, d.routineId?.let { routineUuid[it] }, d.cardioPlan, d.weekday)
                    },
                )
            },
            sessions = exportSessions(sessionRows, exUuid, routineUuid, dayRef, slotRef),
            plates = dao.plates().sortedBy { it.id }.map { BPlate(it.weight, it.nominalUnit, it.pairs, it.color) },
            bars = dao.bars().sortedBy { it.id }.map { BBar(it.name, it.weight, it.nominalUnit, it.isDefault) },
            settings = exportSettings(s),
            bodyMetrics = exportBodyMetrics(),
            activities = exportActivities(dayRef, sessionUuid),
            aiReviews = db.aiReviewDao().all().sortedBy { it.weekStart }.map {
                BAiReview(java.time.LocalDate.ofEpochDay(it.weekStart).toString(), it.createdAt, it.model, it.text)
            },
            nutrition = nutrition.export(),
            steps = db.stepDao().all().map { BStepDay(it.date, it.steps, it.updatedAt) },
        )
    }

    private suspend fun exportSessions(
        sessions: List<SessionEntity>,
        exUuid: Map<Long, String>,
        routineUuid: Map<Long, String>,
        dayRef: Map<Long, BDayRef>,
        slotRef: Map<Long, BSlotRef>,
    ): List<BSession> {
        val seBySession = dao.sessionExercises().groupBy {
            it.sessionId
        }.mapValues { (_, l) -> l.sortedWith(compareBy({ it.sortOrder }, { it.id })) }
        val setsBySe = dao.setLogs().groupBy { it.sessionExerciseId }
        return sessions.map { se ->
            BSession(
                uuid = se.uuid, routineUuid = se.routineId?.let { routineUuid[it] }, programDay = se.programDayId?.let { dayRef[it] },
                name = se.name, startedAt = se.startedAt, endedAt = se.endedAt, zoneId = se.zoneId, notes = se.notes,
                bodyweightKg = se.bodyweightKg, status = se.status, perceivedEffort = se.perceivedEffort,
                createdAt = se.createdAt, updatedAt = se.updatedAt, kind = se.kind, importSource = se.importSource,
                caloriesManual = se.caloriesManual,
                exercises = seBySession[se.id].orEmpty().map { x ->
                    BSessionExercise(
                        exerciseUuid = exUuid.getValue(
                            x.exerciseId
                        ),
                        sortOrder = x.sortOrder, supersetGroup = x.supersetGroup, notes = x.notes,
                        swappedFromExerciseUuid = x.swappedFromExerciseId?.let { exUuid[it] }, isSwappedOut = x.isSwappedOut,
                        routineSlot = x.routineExerciseId?.let { slotRef[it] }, skipped = x.skipped, restSec = x.restSec,
                        sets = setsBySe[x.id].orEmpty().sortedWith(compareBy({ it.setIndex }, { it.id })).map {
                            BSetLog(
                                it.uuid, it.setIndex, it.setType, it.weightKg, it.reps, it.durationSec, it.distanceM, it.rpe, it.rir,
                                it.isCompleted, it.completedAt, it.notes, it.isPr, it.targetRepsMin, it.targetRepsMax,
                                it.calories, it.avgHr, it.maxHr, it.inclinePct, it.level, it.repsLeft, it.repsRight, it.hint,
                                it.weightLeftKg, it.weightRightKg, it.durationLeftSec, it.durationRightSec,
                            )
                        },
                    )
                },
            )
        }
    }

    private suspend fun exportActivities(dayRef: Map<Long, BDayRef>, sessionUuid: Map<Long, String>): List<BActivity> =
        gps.finished().sortedBy { it.startedAt }.map { a ->
            BActivity(
                uuid = a.uuid, type = a.type, startedAt = a.startedAt, endedAt = a.endedAt, zoneId = a.zoneId,
                distanceM = a.distanceM, movingTimeSec = a.movingTimeSec, elapsedTimeSec = a.elapsedTimeSec,
                elevationGainM = a.elevationGainM, avgPaceSecPerKm = a.avgPaceSecPerKm, bestKmSec = a.bestKmSec,
                notes = a.notes, polylineEncoded = a.polylineEncoded,
                programDay = a.programDayId?.let { dayRef[it] }, sessionUuid = a.sessionId?.let { sessionUuid[it] },
                createdAt = a.createdAt, updatedAt = a.updatedAt, importSource = a.importSource, sourceId = a.sourceId,
                caloriesManual = a.caloriesManual,
                splits = gps.splitsOf(a.id).map { BSplit(it.index, it.distanceM, it.durationSec, it.elevationDeltaM) },
                points = gps.pointsOf(a.id).map {
                    BPoint(it.t, it.lat, it.lon, it.altitudeM, it.accuracyM, it.speedMps, it.bearing, it.segment, it.accepted)
                },
            )
        }

    private fun exportSettings(s: AppSettings) = BSettings(
        s.unitWeight, s.unitDistance, s.showRpeColumn, s.defaultRestCompoundSec, s.defaultRestIsolationSec,
        s.restTimerSound, s.restTimerVibrate, s.keepScreenOnDuringWorkout, s.firstDayOfWeek.name, s.e1rmFormula, s.themeMode,
        s.secondaryMuscleSetWeight, s.weeklySetTargetMin, s.weeklySetTargetMax, s.streakMinSessions, s.unitBodyWeight,
        s.gpsAutoPause, s.gpsAudioCues, s.mapTiles, s.holdToLogSec, s.userId, s.maxWorkoutMin,
        NutritionBackup.settingsToBackup(s.food),
        progressionDefault = s.progressionDefault,
    )

    private suspend fun exportBodyMetrics(): List<BBodyMetric> =
        dao.bodyMetrics().sortedWith(compareBy({ it.date }, { it.createdAt }, { it.id })).map {
            BBodyMetric(it.uuid, it.date, it.type, it.value, it.notes, it.createdAt, it.updatedAt, it.method, it.details)
        }

    /** Import (F13.1). REPLACE_ALL wipes everything first (caller confirms + makes a pre-import backup). */
    suspend fun import(file: BackupFile, mode: ImportMode): ImportReport {
        val report = db.withTransaction {
            if (mode == ImportMode.REPLACE_ALL) clearAll()
            Importer(file, mode).run()
        }
        if (mode == ImportMode.REPLACE_ALL) file.settings?.let { applySettings(it) }
        return report
    }

    private suspend fun clearAll() {
        gps.clearFinishedActivities()
        dao.clearSetLogs()
        dao.clearSessionExercises()
        dao.clearSessions()
        dao.clearProgramDays()
        dao.clearPrograms()
        dao.clearRoutineSets()
        dao.clearRoutineExercises()
        dao.clearRoutines()
        dao.clearAlternatives()
        dao.clearExerciseMuscles()
        dao.clearExercises()
        dao.clearPlates()
        dao.clearBars()
        dao.clearBodyMetrics()
        db.aiReviewDao().clear()
        db.stepDao().clear()
        nutrition.clear()
    }

    private suspend fun applySettings(s: BSettings) {
        settingsRepository.setUnitWeight(s.unitWeight)
        settingsRepository.setUnitBodyWeight(s.unitBodyWeight ?: s.unitWeight)
        settingsRepository.setUnitDistance(s.unitDistance)
        settingsRepository.setShowRpe(s.showRpeColumn)
        settingsRepository.setRestCompound(s.defaultRestCompoundSec)
        settingsRepository.setRestIsolation(s.defaultRestIsolationSec)
        settingsRepository.setRestSound(s.restTimerSound)
        settingsRepository.setRestVibrate(s.restTimerVibrate)
        settingsRepository.setKeepScreenOn(s.keepScreenOnDuringWorkout)
        runCatching { DayOfWeek.valueOf(s.firstDayOfWeek) }.getOrNull()?.let { settingsRepository.setFirstDayOfWeek(it) }
        settingsRepository.setE1rmFormula(s.e1rmFormula)
        s.progressionDefault?.let { settingsRepository.setProgressionDefault(it) }
        settingsRepository.setTheme(s.themeMode)
        settingsRepository.setSecondaryWeight(s.secondaryMuscleSetWeight)
        settingsRepository.setWeeklySetTargets(s.weeklySetTargetMin, s.weeklySetTargetMax)
        settingsRepository.setStreakMinSessions(s.streakMinSessions)
        s.gpsAutoPause?.let { settingsRepository.setGpsAutoPause(it) }
        s.gpsAudioCues?.let { settingsRepository.setGpsAudioCues(it) }
        s.mapTiles?.let { settingsRepository.setMapTiles(it) }
        s.holdToLogSec?.let { settingsRepository.setHoldToLogSec(it) }
        s.userId?.let { settingsRepository.setUserId(it) }
        s.maxWorkoutMin?.let { settingsRepository.setMaxWorkoutMin(it) }
        s.food?.let { settingsRepository.setFood(NutritionBackup.settingsFromBackup(it)) }
    }

    private inner class Importer(private val file: BackupFile, private val mode: ImportMode) {
        private val merge = mode == ImportMode.MERGE
        private val exId = HashMap<String, Long>()
        private val routineId = HashMap<String, Long>()
        private val slotId = HashMap<BSlotRef, Long>()
        private val dayId = HashMap<BDayRef, Long>()
        private val sessionId = HashMap<String, Long>()
        private var activities = 0
        private var exercises = 0
        private var routines = 0
        private var programs = 0
        private var sessions = 0
        private var sets = 0
        private var skipped = 0
        private var bodyMetrics = 0
        private var foodLogs = 0

        suspend fun run(): ImportReport {
            importExercises()
            importRoutines()
            importPrograms()
            importSessions()
            importBodyMetrics()
            importActivities()
            importAiReviews()
            importSteps()
            foodLogs = nutrition.import(file.nutrition, merge)
            if (!merge) {
                dao.insertPlates(
                    file.plates.map {
                        PlateEntity(weight = it.weight, nominalUnit = it.nominalUnit, pairs = it.pairs, color = it.color)
                    }
                )
                dao.insertBars(
                    file.bars.map {
                        BarEntity(name = it.name, weight = it.weight, nominalUnit = it.nominalUnit, isDefault = it.isDefault)
                    }
                )
            }
            return ImportReport(exercises, routines, programs, sessions, sets, skipped, bodyMetrics, activities, foodLogs)
        }

        private suspend fun importActivities() {
            val existing = gps.activityUuids().toSet()
            for (a in file.activities.distinctBy { it.uuid }) {
                val sameImport = if (a.importSource != null && a.sourceId != null) gps.bySource(a.importSource, a.sourceId) else null
                if (a.uuid in existing || sameImport != null) {
                    skipped++
                    continue
                }
                val id = gps.insertActivity(
                    GpsActivityEntity(
                        uuid = a.uuid, type = a.type, startedAt = a.startedAt, endedAt = a.endedAt, zoneId = a.zoneId,
                        status = ActivityStatus.FINISHED, distanceM = a.distanceM, movingTimeSec = a.movingTimeSec,
                        elapsedTimeSec = a.elapsedTimeSec, elevationGainM = a.elevationGainM, avgPaceSecPerKm = a.avgPaceSecPerKm,
                        bestKmSec = a.bestKmSec, notes = a.notes, polylineEncoded = a.polylineEncoded,
                        programDayId = a.programDay?.let { dayId[it] }, sessionId = a.sessionUuid?.let { sessionId[it] },
                        createdAt = a.createdAt, updatedAt = a.updatedAt, importSource = a.importSource, sourceId = a.sourceId,
                        caloriesManual = a.caloriesManual,
                    ),
                )
                gps.insertSplits(
                    a.splits.map {
                        GpsSplitEntity(
                            activityId = id,
                            index = it.index,
                            distanceM = it.distanceM,
                            durationSec = it.durationSec,
                            elevationDeltaM = it.elevationDeltaM
                        )
                    }
                )
                a.points.chunked(POINT_CHUNK).forEach { chunk ->
                    gps.insertPoints(
                        chunk.map {
                            GpsPointEntity(
                                activityId = id, t = it.t, lat = it.lat, lon = it.lon, altitudeM = it.altitudeM, accuracyM = it.accuracyM,
                                speedMps = it.speedMps, bearing = it.bearing, segment = it.segment, accepted = it.accepted,
                            )
                        },
                    )
                }
                activities++
            }
        }

        /** One review per week: merge keeps the local one for weeks that already have a review. */
        private suspend fun importAiReviews() {
            val reviews = db.aiReviewDao()
            for (r in file.aiReviews) {
                val week = runCatching { java.time.LocalDate.parse(r.weekStart).toEpochDay() }.getOrNull() ?: continue
                if (merge && reviews.forWeek(week) != null) continue
                reviews.insert(AiReviewEntity(weekStart = week, createdAt = r.createdAt, model = r.model, text = r.text))
            }
        }

        /** Merge keeps the higher count of a day. */
        private suspend fun importSteps() {
            val local = db.stepDao().all().associate { it.date to it.steps }
            db.stepDao().upsert(
                file.steps.filter { b -> runCatching { java.time.LocalDate.parse(b.date) }.isSuccess && b.steps > (local[b.date] ?: -1) }
                    .map { StepDayEntity(it.date, it.steps, it.updatedAt) },
            )
        }

        private suspend fun importBodyMetrics() {
            val existing = if (merge) dao.bodyMetrics().map { it.uuid }.toSet() else emptySet()
            val fresh = file.bodyMetrics.filter { it.uuid !in existing }.distinctBy { it.uuid }
            skipped += file.bodyMetrics.size - fresh.size
            dao.insertBodyMetrics(
                fresh.map {
                    BodyMetricEntity(
                        uuid = it.uuid,
                        date = it.date,
                        type = it.type,
                        value = it.value,
                        notes = it.notes,
                        createdAt = it.createdAt,
                        updatedAt = it.updatedAt,
                        method = it.method ?: BodyFatMethod.unstated(it.type),
                        details = it.details,
                    )
                },
            )
            bodyMetrics += fresh.size
        }

        private suspend fun importExercises() {
            val existing = if (merge) dao.exercises() else emptyList()
            val byUuid = existing.associateBy { it.uuid }
            val byName = existing.filter { it.deletedAt == null }.associateBy { it.name.lowercase() }
            for (e in file.exercises) {
                val local = byUuid[e.uuid] ?: if (e.deletedAt == null) byName[e.name.lowercase()] else null
                if (local != null) {
                    exId[e.uuid] = local.id
                    e.photo?.takeIf(BackupArchive::isSafeName)?.let { dao.setPhotoIfNone(local.id, it) }
                    skipped++
                    continue
                }
                val id = dao.insertExercise(
                    ExerciseEntity(
                        uuid = e.uuid, name = e.name, aliases = e.aliases, trackingType = e.trackingType, category = e.category,
                        equipment = e.equipment, movementPattern = e.movementPattern, mechanic = e.mechanic, isUnilateral = e.isUnilateral,
                        defaultRestSec = e.defaultRestSec, weightIncrementKg = e.weightIncrementKg, barWeightKg = e.barWeightKg,
                        notes = e.notes, videoUrl = e.videoUrl, isCustom = e.isCustom, isFavorite = e.isFavorite, isHidden = e.isHidden,
                        isCommon = e.isCommon, weightUnit = e.weightUnit, sourceId = e.sourceId, deletedAt = e.deletedAt,
                        createdAt = e.createdAt,
                        updatedAt = e.updatedAt,
                        photoPath = e.photo?.takeIf(BackupArchive::isSafeName),
                    ),
                )
                exId[e.uuid] = id
                dao.insertExerciseMuscles(e.muscles.map { ExerciseMuscleEntity(id, it.muscle, it.role) })
                exercises++
            }
            val existingAlts = if (merge) {
                dao.alternatives().map {
                    Triple(it.exerciseId, it.alternativeId, it.source)
                }.toSet()
            } else {
                emptySet()
            }
            dao.insertAlternatives(
                file.alternatives.mapNotNull { a ->
                    val from = exId[a.exerciseUuid] ?: return@mapNotNull null
                    val to = exId[a.alternativeUuid] ?: return@mapNotNull null
                    if (Triple(from, to, a.source) in
                        existingAlts
                    ) {
                        null
                    } else {
                        ExerciseAlternativeEntity(from, to, a.source, a.useCount, a.lastUsedAt)
                    }
                }.distinctBy { Triple(it.exerciseId, it.alternativeId, it.source) },
            )
        }

        private suspend fun importRoutines() {
            val existing = if (merge) dao.routines().associateBy { it.uuid } else emptyMap()
            val existingSlots = if (merge) dao.routineExercises().groupBy { it.routineId } else emptyMap()
            for (r in file.routines) {
                val local = existing[r.uuid]
                if (local != null) {
                    routineId[r.uuid] = local.id
                    existingSlots[local.id].orEmpty().sortedWith(compareBy({ it.sortOrder }, { it.id }))
                        .forEachIndexed { i, re -> slotId[BSlotRef(r.uuid, i)] = re.id }
                    skipped++
                    continue
                }
                val id = dao.insertRoutine(
                    RoutineEntity(
                        uuid = r.uuid,
                        name = r.name,
                        notes = r.notes,
                        sortOrder = r.sortOrder,
                        lastPerformedAt = r.lastPerformedAt,
                        createdAt = r.createdAt,
                        updatedAt = r.updatedAt,
                        progression = r.progression,
                    ),
                )
                routineId[r.uuid] = id
                r.exercises.forEachIndexed { i, re ->
                    val exerciseId = exId[re.exerciseUuid] ?: return@forEachIndexed
                    val reId = dao.insertRoutineExercise(
                        RoutineExerciseEntity(
                            routineId = id,
                            exerciseId = exerciseId,
                            sortOrder = re.sortOrder,
                            supersetGroup = re.supersetGroup,
                            restSec = re.restSec,
                            notes = re.notes,
                            progression = re.progression,
                            progressionOwn = re.progressionOwn ?: (re.progression != ProgressionRule.DOUBLE),
                        ),
                    )
                    slotId[BSlotRef(r.uuid, i)] = reId
                    dao.insertRoutineSets(
                        re.sets.map {
                            RoutineSetEntity(
                                routineExerciseId = reId, setIndex = it.setIndex, setType = it.setType, targetRepsMin = it.targetRepsMin,
                                targetRepsMax = it.targetRepsMax, targetWeightKg = it.targetWeightKg, targetRpe = it.targetRpe,
                                targetDurationSec = it.targetDurationSec, targetDistanceM = it.targetDistanceM,
                            )
                        },
                    )
                }
                routines++
            }
        }

        private suspend fun importPrograms() {
            val existing = if (merge) dao.programs() else emptyList()
            val existingUuids = existing.map { it.uuid }.toSet()
            val hasActive = existing.any { it.isActive }
            for (p in file.programs) {
                if (p.uuid in existingUuids) {
                    skipped++
                    continue
                }
                val id = dao.insertProgram(
                    ProgramEntity(
                        uuid = p.uuid,
                        name = p.name,
                        notes = p.notes,
                        isActive = p.isActive && !hasActive,
                        currentDayIndex = p.currentDayIndex,
                        scheduleMode = p.scheduleMode,
                        createdAt = p.createdAt,
                        updatedAt = p.updatedAt,
                    ),
                )
                p.days.forEachIndexed { i, d ->
                    dayId[BDayRef(p.uuid, i)] = dao.insertProgramDay(
                        ProgramDayEntity(
                            programId = id,
                            dayIndex = d.dayIndex,
                            label = d.label,
                            type = d.type,
                            routineId = d.routineUuid?.let { routineId[it] },
                            cardioPlan = d.cardioPlan,
                            weekday = d.weekday,
                        ),
                    )
                }
                programs++
            }
        }

        private suspend fun importSessions() {
            val existing = if (merge) dao.sessions() else emptyList()
            val existingUuids = existing.map { it.uuid }.toSet()
            var hasInProgress = existing.any { it.status == SessionStatus.IN_PROGRESS }
            existing.forEach { sessionId[it.uuid] = it.id }
            for (s in file.sessions) {
                if (s.uuid in existingUuids) {
                    skipped++
                    continue
                }
                // At most one IN_PROGRESS session: a second one is imported as finished.
                val status = if (s.status == SessionStatus.IN_PROGRESS && hasInProgress) SessionStatus.FINISHED else s.status
                if (status == SessionStatus.IN_PROGRESS) hasInProgress = true
                val id = dao.insertSession(
                    SessionEntity(
                        uuid = s.uuid, routineId = s.routineUuid?.let { routineId[it] }, programDayId = s.programDay?.let { dayId[it] },
                        name = s.name, startedAt = s.startedAt, endedAt = s.endedAt ?: if (status != s.status) s.startedAt else null,
                        zoneId = s.zoneId, notes = s.notes, bodyweightKg = s.bodyweightKg, status = status,
                        perceivedEffort = s.perceivedEffort, createdAt = s.createdAt, updatedAt = s.updatedAt, kind = s.kind,
                        importSource = s.importSource, caloriesManual = s.caloriesManual,
                    ),
                )
                sessionId[s.uuid] = id
                for (x in s.exercises) {
                    val exerciseId = exId[x.exerciseUuid] ?: continue
                    val seId = dao.insertSessionExercise(
                        SessionExerciseEntity(
                            sessionId = id, exerciseId = exerciseId, sortOrder = x.sortOrder, supersetGroup = x.supersetGroup,
                            notes = x.notes, swappedFromExerciseId = x.swappedFromExerciseUuid?.let { exId[it] },
                            isSwappedOut = x.isSwappedOut, routineExerciseId = x.routineSlot?.let { slotId[it] },
                            skipped = x.skipped, restSec = x.restSec,
                        ),
                    )
                    dao.insertSetLogs(
                        x.sets.map {
                            SetLogEntity(
                                uuid = it.uuid, sessionExerciseId = seId, setIndex = it.setIndex, setType = it.setType,
                                weightKg = it.weightKg, reps = it.reps, distanceM = it.distanceM,
                                // Backups from before the correction hold some Jefit minutes as hours.
                                durationSec = if (s.importSource ==
                                    JefitImporter.SOURCE
                                ) {
                                    CardioPart.plausibleSec(it.durationSec)
                                } else {
                                    it.durationSec
                                },
                                rpe = it.rpe, rir = it.rir, isCompleted = it.isCompleted, completedAt = it.completedAt,
                                notes = it.notes, isPr = it.isPr, targetRepsMin = it.targetRepsMin, targetRepsMax = it.targetRepsMax,
                                calories = it.calories, avgHr = it.avgHr, maxHr = it.maxHr, inclinePct = it.inclinePct, level = it.level,
                                repsLeft = it.repsLeft, repsRight = it.repsRight, hint = it.hint,
                                weightLeftKg = it.weightLeftKg, weightRightKg = it.weightRightKg,
                                durationLeftSec = it.durationLeftSec, durationRightSec = it.durationRightSec,
                            )
                        },
                    )
                    sets += x.sets.size
                }
                sessions++
            }
        }
    }
}

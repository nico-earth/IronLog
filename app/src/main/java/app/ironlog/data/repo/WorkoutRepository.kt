package app.ironlog.data.repo

import androidx.room.withTransaction
import app.ironlog.data.backup.AutoBackupScheduler
import app.ironlog.data.db.ExerciseDao
import app.ironlog.data.db.IronLogDatabase
import app.ironlog.data.db.ProgramDao
import app.ironlog.data.db.RoutineDao
import app.ironlog.data.db.RoutineEntity
import app.ironlog.data.db.RoutineExerciseEntity
import app.ironlog.data.db.RoutineSetEntity
import app.ironlog.data.db.SessionDao
import app.ironlog.data.db.SessionEntity
import app.ironlog.data.db.SessionExerciseEntity
import app.ironlog.data.db.SessionFull
import app.ironlog.data.db.SessionSummaryRow
import app.ironlog.data.db.SetLogEntity
import app.ironlog.domain.calc.AutoFinish
import app.ironlog.domain.calc.PrHit
import app.ironlog.domain.calc.Prefill
import app.ironlog.domain.calc.ProgramScheduler
import app.ironlog.domain.calc.Progression
import app.ironlog.domain.calc.RoutineWriteBack
import app.ironlog.domain.calc.SetTarget
import app.ironlog.domain.calc.Sides
import app.ironlog.domain.calc.StatSet
import app.ironlog.domain.calc.SupersetEdit
import app.ironlog.domain.calc.WorkoutLimit
import app.ironlog.domain.calc.WorkoutStats
import app.ironlog.domain.model.Muscle
import app.ironlog.domain.model.PastSet
import app.ironlog.domain.model.ProgressionRule
import app.ironlog.domain.model.ScheduleMode
import app.ironlog.domain.model.SessionKind
import app.ironlog.domain.model.SessionStatus
import app.ironlog.domain.model.SetType
import app.ironlog.domain.model.TrackingType
import app.ironlog.domain.model.WeightUnit
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

/** Snapshot of a removed card for Undo. */
data class RemovedExercise(val exercise: SessionExerciseEntity, val sets: List<SetLogEntity>)

data class SwapOutcome(
    val newSessionExerciseId: Long,
    val fromExerciseId: Long,
    val toExerciseId: Long,
    /** Routine slot that "Always use in routine" would update, if any. */
    val routineExerciseId: Long?,
    /** True when completed sets stayed on the original card (F5.4 split). */
    val split: Boolean,
)

data class SessionSummary(
    val sessionId: Long,
    val name: String,
    val durationSec: Long,
    val volumeKg: Double,
    val completedSets: Int,
    val prs: List<PrHit>,
    val muscles: Set<Muscle>,
    val exerciseNames: Map<Long, String>,
    /** Per-exercise weight unit overrides (null = global). */
    val weightUnits: Map<Long, WeightUnit?> = emptyMap(),
    val hasRoutine: Boolean,
    /** Start and zone: the seasonal compliment uses the workout's own month. */
    val startedAt: Long = 0,
    val zoneId: String = "UTC",
)

/** A workout closed by the max-duration rule: [what] is Finish (saved) or Discard (nothing logged). */
data class AutoFinished(val sessionId: Long, val name: String, val what: AutoFinish)

/**
 * Live workout + session history (SPEC F4, F5, F8). Every edit is written to Room immediately; the
 * live screen observes [observeSession], so nothing lives only in memory (F4.7).
 */
@Singleton
class WorkoutRepository @Inject constructor(
    private val db: IronLogDatabase,
    private val sessionDao: SessionDao,
    private val exerciseDao: ExerciseDao,
    private val routineDao: RoutineDao,
    private val programDao: ProgramDao,
    private val exerciseRepository: ExerciseRepository,
    private val progress: ProgressRepository,
    private val time: TimeSource,
    private val settings: SettingsRepository,
    private val autoBackup: AutoBackupScheduler = AutoBackupScheduler.None,
) {
    val inProgress: Flow<SessionEntity?> = sessionDao.observeInProgress()

    fun observeSession(id: Long): Flow<SessionFull?> = sessionDao.observeFull(id)

    fun observeHistory(): Flow<List<SessionSummaryRow>> = sessionDao.observeFinishedSummaries()

    suspend fun getInProgress(): SessionEntity? = sessionDao.getInProgress()

    /**
     * Start a workout from a routine or empty (F3.3). At most one IN_PROGRESS session: if one exists it is
     * returned instead of creating another.
     */
    suspend fun start(routineId: Long?, programDayId: Long? = null, name: String? = null): Long = db.withTransaction {
        sessionDao.getInProgress()?.let { return@withTransaction it.id }
        val now = time.now()
        val routine = routineId?.let { routineDao.getFull(it) }
        val sessionId = sessionDao.insert(
            SessionEntity(
                uuid = UUID.randomUUID().toString(),
                routineId = routine?.routine?.id,
                programDayId = programDayId,
                name = name ?: routine?.routine?.name ?: "Workout",
                startedAt = now,
                zoneId = time.zone().id,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val defaultRule = settings.current().progressionDefault
        routine?.exercises?.sortedBy { it.routineExercise.sortOrder }?.forEachIndexed { index, re ->
            val r = re.routineExercise
            val seId = sessionDao.insertExercise(
                SessionExerciseEntity(
                    sessionId = sessionId,
                    exerciseId = r.exerciseId,
                    sortOrder = index,
                    supersetGroup = r.supersetGroup,
                    notes = r.notes,
                    routineExerciseId = r.id,
                    restSec = r.restSec,
                ),
            )
            val targets = re.sets.sortedBy { it.setIndex }.map { it.toTarget() }.ifEmpty { List(3) { SetTarget() } }
            val rule = Progression.resolve(r.ownProgression, routine.routine.progression, defaultRule)
            insertPrefilledSets(seId, r.exerciseId, targets, sessionId, rule = rule)
        }
        sessionId
    }

    /** Add exercises via the picker (F4.6). Set count copies the last session, else 3. */
    suspend fun addExercises(sessionId: Long, exerciseIds: List<Long>): List<Long> = db.withTransaction {
        val existing = sessionDao.exercisesOf(sessionId)
        var order = (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1
        exerciseIds.map { exId ->
            val seId = sessionDao.insertExercise(SessionExerciseEntity(sessionId = sessionId, exerciseId = exId, sortOrder = order++))
            val last = exerciseRepository.lastSets(exId, sessionId)
            // Cardio (distance + time) is usually one entry, strength defaults to 3 sets.
            val fresh = if (exerciseDao.getById(exId)?.trackingType == TrackingType.DISTANCE_DURATION) 1 else DEFAULT_SETS
            val targets = if (last.isEmpty()) List(fresh) { SetTarget() } else last.map { SetTarget(setType = it.setType) }
            insertPrefilledSets(seId, exId, targets, sessionId, last)
            seId
        }
    }

    private suspend fun insertPrefilledSets(
        seId: Long,
        exerciseId: Long,
        targets: List<SetTarget>,
        sessionId: Long,
        lastSets: List<PastSet>? = null,
        rule: ProgressionRule = ProgressionRule.OFF,
    ) {
        val exercise = exerciseDao.getById(exerciseId)
        val last = (lastSets ?: exerciseRepository.lastSets(exerciseId, sessionId)).map { it.shownAs(exercise?.trackingType) }
        val progression = progressionFor(exerciseId, sessionId, rule)
        val perSide = exercise?.isUnilateral == true
        sessionDao.insertSets(
            targets.mapIndexed { i, t ->
                val p = Prefill.forSet(i, t, last)
                // A set last done with a weight per side keeps those sides; the progression rule (one weight) waits.
                val prog = progression?.takeIf { p.left == null }
                    ?.let { (history, step, unit) -> Progression.forSet(rule, i, t, targets, history, step, unit) }
                val sides = if (p.left != null && p.right != null) Sides.summary(p.left, p.right) else null
                SetLogEntity(
                    uuid = UUID.randomUUID().toString(),
                    sessionExerciseId = seId,
                    setIndex = i,
                    setType = t.setType,
                    weightKg = sides?.weightKg ?: prog?.weightKg ?: p.weightKg,
                    reps = sides?.reps ?: prog?.reps ?: p.reps,
                    durationSec = p.durationSec,
                    distanceM = p.distanceM,
                    rpe = t.rpe,
                    weightLeftKg = p.left?.weightKg,
                    weightRightKg = p.right?.weightKg,
                    repsLeft = p.left?.reps,
                    repsRight = p.right?.reps,
                    durationLeftSec = p.times?.left.takeIf { perSide },
                    durationRightSec = p.times?.right.takeIf { perSide },
                    targetRepsMin = t.repsMin,
                    targetRepsMax = t.repsMax,
                    hint = prog?.hint?.let { h -> progression?.let { Progression.label(h, it.third) } },
                )
            },
        )
    }

    /** History, weight step and unit for a progression rule; null when the rule is off or there is no history. */
    private suspend fun progressionFor(
        exerciseId: Long,
        sessionId: Long,
        rule: ProgressionRule
    ): Triple<List<List<PastSet>>, Double, WeightUnit>? {
        if (rule == ProgressionRule.OFF) return null
        val history = exerciseRepository.recentSessions(exerciseId, sessionId, PROGRESSION_HISTORY)
        if (history.isEmpty()) return null
        val e = exerciseDao.getById(exerciseId) ?: return null
        val unit = e.weightUnit ?: settings.current().unitWeight
        return Triple(history, Progression.step(e.weightIncrementKg, e.movementPattern, e.mechanic, unit), unit)
    }

    // --- Set edits (F4.1–F4.3) ---

    suspend fun updateSet(setId: Long, transform: (SetLogEntity) -> SetLogEntity) = db.withTransaction {
        val s = sessionDao.getSet(setId) ?: return@withTransaction
        sessionDao.updateSet(transform(s))
        touchSessionOf(s.sessionExerciseId)
    }

    /** Toggle ✓. Returns the new completion state. */
    suspend fun toggleComplete(setId: Long): Boolean = db.withTransaction {
        val s = sessionDao.getSet(setId) ?: return@withTransaction false
        val done = !s.isCompleted
        // Ticked later on a finished workout (history edit): stamp it at the workout's end, not today,
        // so the logged order (LogOrder) and time-based stats stay inside the workout.
        val endedAt = sessionDao.getExercise(s.sessionExerciseId)?.let { sessionDao.getById(it.sessionId) }?.endedAt
        val now = time.now().let { if (endedAt != null) minOf(it, endedAt) else it }
        sessionDao.updateSet(s.copy(isCompleted = done, completedAt = if (done) now else null))
        touchSessionOf(s.sessionExerciseId)
        done
    }

    /** New set copying the previous set's values (or prefilled from history for the first one). */
    suspend fun addSet(seId: Long): Long = db.withTransaction {
        val sets = sessionDao.setsOf(seId)
        val prev = sets.lastOrNull()
        sessionDao.insertSet(
            SetLogEntity(
                uuid = UUID.randomUUID().toString(),
                sessionExerciseId = seId,
                setIndex = sets.size,
                setType = prev?.setType?.takeIf { it != SetType.WARMUP } ?: SetType.WORKING,
                weightKg = prev?.weightKg,
                reps = prev?.reps,
                durationSec = prev?.durationSec,
                distanceM = prev?.distanceM,
                weightLeftKg = prev?.weightLeftKg,
                weightRightKg = prev?.weightRightKg,
                repsLeft = prev?.repsLeft,
                repsRight = prev?.repsRight,
                durationLeftSec = prev?.durationLeftSec,
                durationRightSec = prev?.durationRightSec,
                targetRepsMin = prev?.targetRepsMin,
                targetRepsMax = prev?.targetRepsMax,
            ),
        )
    }

    /** Delete with Undo (F4.3): returns the deleted row for [restoreSet]. */
    suspend fun deleteSet(setId: Long): SetLogEntity? = db.withTransaction {
        val s = sessionDao.getSet(setId) ?: return@withTransaction null
        sessionDao.deleteSet(setId)
        reindex(s.sessionExerciseId)
        s
    }

    suspend fun restoreSet(set: SetLogEntity) = db.withTransaction {
        val others = sessionDao.setsOf(set.sessionExerciseId)
        sessionDao.updateSets(others.map { if (it.setIndex >= set.setIndex) it.copy(setIndex = it.setIndex + 1) else it })
        sessionDao.insertSet(set)
        reindex(set.sessionExerciseId)
    }

    private suspend fun reindex(seId: Long) {
        val sets = sessionDao.setsOf(seId).sortedWith(compareBy({ it.setIndex }, { it.id }))
        sessionDao.updateSets(sets.mapIndexed { i, s -> s.copy(setIndex = i) }.filterIndexed { i, s -> sets[i].setIndex != s.setIndex })
    }

    // --- Exercise-card edits (F4.6) ---

    suspend fun updateExercise(seId: Long, transform: (SessionExerciseEntity) -> SessionExerciseEntity) = db.withTransaction {
        val se = sessionDao.getExercise(seId) ?: return@withTransaction
        sessionDao.updateExercise(transform(se))
    }

    /** Drag-to-reorder during a workout: [orderedIds] is the new card order. Ids not in the session are ignored. */
    suspend fun reorderExercises(sessionId: Long, orderedIds: List<Long>) = db.withTransaction {
        val list = sessionDao.exercisesOf(sessionId)
        val rank = orderedIds.withIndex().associate { (i, id) -> id to i }
        val sorted = list.sortedWith(compareBy({ rank[it.id] ?: Int.MAX_VALUE }, { it.sortOrder }))
        // An exercise dragged away from its superset partners leaves the superset (it only works side by side).
        val groups = SupersetEdit.normalize(sorted.map { it.supersetGroup })
        val changed = sorted.mapIndexedNotNull { i, e ->
            e.copy(sortOrder = i, supersetGroup = groups[i]).takeIf { e.sortOrder != i || e.supersetGroup != groups[i] }
        }
        if (changed.isNotEmpty()) sessionDao.updateExercises(changed)
    }

    /** Superset during a workout: joins card [seId] with the previous ([delta] -1) or next (+1) card. */
    suspend fun linkSuperset(seId: Long, delta: Int) = editSupersets(seId) { groups, i -> SupersetEdit.link(groups, i, delta) }

    /** Takes card [seId] out of its superset. */
    suspend fun unlinkSuperset(seId: Long) = editSupersets(seId) { groups, i -> SupersetEdit.unlink(groups, i) }

    private suspend fun editSupersets(seId: Long, edit: (List<Int?>, Int) -> List<Int?>) = db.withTransaction {
        val se = sessionDao.getExercise(seId) ?: return@withTransaction
        val list = sessionDao.exercisesOf(se.sessionId).sortedBy { it.sortOrder }
        val groups = edit(list.map { it.supersetGroup }, list.indexOfFirst { it.id == seId })
        val changed = list.mapIndexedNotNull { i, e -> e.copy(supersetGroup = groups[i]).takeIf { e.supersetGroup != groups[i] } }
        if (changed.isNotEmpty()) sessionDao.updateExercises(changed)
    }

    suspend fun removeExercise(seId: Long): RemovedExercise? = db.withTransaction {
        val se = sessionDao.getExercise(seId) ?: return@withTransaction null
        val sets = sessionDao.setsOf(seId)
        sessionDao.deleteExercise(seId)
        RemovedExercise(se, sets)
    }

    suspend fun restoreExercise(removed: RemovedExercise) = db.withTransaction {
        sessionDao.insertExercise(removed.exercise)
        sessionDao.insertSets(removed.sets)
    }

    /**
     * Swap (SPEC F5.3/F5.4). Done sets stay on the original card (marked swapped out); remaining sets move
     * to a new card right after it, same superset group and routine slot, same set types and rep targets;
     * weights come from the new exercise's own last session, else blank.
     */
    suspend fun swap(seId: Long, newExerciseId: Long): SwapOutcome? = db.withTransaction {
        val se = sessionDao.getExercise(seId) ?: return@withTransaction null
        val sets = sessionDao.setsOf(seId)
        val done = sets.filter { it.isCompleted }
        val remaining = sets.filterNot { it.isCompleted }
        val exercise = exerciseDao.getById(newExerciseId)
        val last = exerciseRepository.lastSets(newExerciseId, se.sessionId).map { it.shownAs(exercise?.trackingType) }
        val perSide = exercise?.isUnilateral == true
        fun reprefill(list: List<SetLogEntity>, newSeId: Long) = list.mapIndexed { i, s ->
            val p = Prefill.forSet(i, SetTarget(s.setType, s.targetRepsMin, s.targetRepsMax), last)
            s.copy(
                sessionExerciseId = newSeId,
                setIndex = i,
                weightKg = p.weightKg,
                reps = p.reps,
                durationSec = p.durationSec,
                distanceM = p.distanceM,
                rpe = null,
                repsLeft = null,
                repsRight = null,
                weightLeftKg = null,
                weightRightKg = null,
                durationLeftSec = p.times?.left.takeIf { perSide },
                durationRightSec = p.times?.right.takeIf { perSide },
                hint = null
            )
        }
        val outcome = if (done.isEmpty()) {
            sessionDao.updateExercise(se.copy(exerciseId = newExerciseId, swappedFromExerciseId = se.exerciseId))
            sessionDao.updateSets(reprefill(remaining, seId))
            SwapOutcome(seId, se.exerciseId, newExerciseId, se.routineExerciseId, split = false)
        } else {
            val siblings = sessionDao.exercisesOf(se.sessionId)
            sessionDao.updateExercises(siblings.filter { it.sortOrder > se.sortOrder }.map { it.copy(sortOrder = it.sortOrder + 1) })
            sessionDao.updateExercise(se.copy(isSwappedOut = true))
            val newSeId = sessionDao.insertExercise(
                SessionExerciseEntity(
                    sessionId = se.sessionId,
                    exerciseId = newExerciseId,
                    sortOrder = se.sortOrder + 1,
                    supersetGroup = se.supersetGroup,
                    swappedFromExerciseId = se.exerciseId,
                    routineExerciseId = se.routineExerciseId,
                    restSec = se.restSec,
                ),
            )
            val moved = remaining.ifEmpty {
                listOf(sets.last().copy(id = 0, uuid = UUID.randomUUID().toString(), isCompleted = false, completedAt = null))
            }
            val (toUpdate, toInsert) = reprefill(moved, newSeId).partition { it.id != 0L }
            sessionDao.updateSets(toUpdate)
            sessionDao.insertSets(toInsert)
            SwapOutcome(newSeId, se.exerciseId, newExerciseId, se.routineExerciseId, split = true)
        }
        exerciseRepository.recordSwap(se.exerciseId, newExerciseId)
        outcome
    }

    /** "Always use in routine" (F5.5). */
    suspend fun applySwapToRoutine(routineExerciseId: Long, newExerciseId: Long) = routineDao.setExercise(routineExerciseId, newExerciseId)

    // --- Session-level ---

    suspend fun updateSession(sessionId: Long, transform: (SessionEntity) -> SessionEntity) = db.withTransaction {
        val s = sessionDao.getById(sessionId) ?: return@withTransaction
        sessionDao.update(transform(s).copy(updatedAt = time.now()))
    }

    private suspend fun touchSessionOf(seId: Long) {
        val se = sessionDao.getExercise(seId) ?: return
        val s = sessionDao.getById(se.sessionId) ?: return
        sessionDao.update(s.copy(updatedAt = time.now()))
    }

    suspend fun summary(sessionId: Long): SessionSummary? {
        val full = sessionDao.getFull(sessionId) ?: return null
        val stats = full.toStatSets()
        val exerciseIds = full.exercises.map { it.sessionExercise.exerciseId }.distinct()
        val infos = exerciseIds.mapNotNull { exerciseRepository.getInfo(it) }.associateBy { it.id }
        val end = full.session.endedAt ?: time.now()
        return SessionSummary(
            sessionId = sessionId,
            name = full.session.name,
            durationSec = (end - full.session.startedAt) / 1000,
            volumeKg = WorkoutStats.volumeKg(stats),
            completedSets = WorkoutStats.completedSets(stats),
            prs = progress.sessionPrs(sessionId),
            muscles = WorkoutStats.musclesTrained(stats, infos.mapValues { it.value.primaryMuscles }),
            exerciseNames = infos.mapValues { it.value.name },
            weightUnits = infos.mapValues { it.value.weightUnit },
            hasRoutine = full.session.routineId != null,
            startedAt = full.session.startedAt,
            zoneId = full.session.zoneId,
        )
    }

    /**
     * Finish (F4.8): mark FINISHED, recompute PR flags (F9.2), optionally write today's changes into the routine, and
     * advance the active program's rotation when this session matches the current day (F3.4).
     */
    suspend fun finish(sessionId: Long, notes: String?, effort: Int?, updateRoutine: Boolean) {
        finishInTransaction(sessionId, notes, effort, updateRoutine)
        autoBackup.dataChanged()
    }

    /**
     * Max workout duration (Dec 2026): finishes or discards the open workout when it has passed [maxMin] minutes
     * ([WorkoutLimit]). Returns what happened with the workout's name, or null when nothing was due.
     */
    suspend fun autoFinishIfOverdue(maxMin: Int): AutoFinished? {
        val open = sessionDao.getInProgress() ?: return null
        val full = sessionDao.getFull(open.id) ?: return null
        val done = full.exercises.flatMap { it.sets }.filter { it.isCompleted }
        val last = done.maxOfOrNull { it.completedAt ?: open.startedAt }
        return when (val d = WorkoutLimit.decide(open.startedAt, last, time.now(), maxMin)) {
            AutoFinish.None -> null
            AutoFinish.Discard -> {
                discard(open.id)
                AutoFinished(open.id, open.name, d)
            }
            is AutoFinish.Finish -> {
                finishInTransaction(open.id, open.notes, open.perceivedEffort, updateRoutine = false, endedAt = d.endedAt)
                autoBackup.dataChanged()
                AutoFinished(open.id, open.name, d)
            }
        }
    }

    private suspend fun finishInTransaction(
        sessionId: Long,
        notes: String?,
        effort: Int?,
        updateRoutine: Boolean,
        endedAt: Long? = null,
    ) = db.withTransaction {
        val full = sessionDao.getFull(sessionId) ?: return@withTransaction
        val now = time.now()
        sessionDao.update(
            full.session.copy(
                status = SessionStatus.FINISHED,
                endedAt = endedAt ?: now,
                notes = notes?.ifBlank { null },
                perceivedEffort = effort,
                updatedAt = now,
            ),
        )
        full.session.routineId?.let { id ->
            val routine = routineDao.getById(id) // before markPerformed: its updatedAt tells whether it was edited meanwhile
            routineDao.markPerformed(id, now)
            if (updateRoutine && routine != null) writeBackToRoutine(full, routine)
        }
        dropUnloggedSets(full)
        advanceProgramIfMatches(full.session)
        progress.recomputePrs(full.exercises.map { it.sessionExercise.exerciseId }.distinct())
    }

    /** Unticked sets were only the plan: history keeps what was logged (exercises with nothing logged go too). */
    private suspend fun dropUnloggedSets(full: SessionFull) {
        for (ex in full.exercises) {
            if (ex.sets.none { it.isCompleted }) {
                sessionDao.deleteExercise(ex.sessionExercise.id) // cascades to its sets
            } else {
                ex.sets.filterNot { it.isCompleted }.forEach { sessionDao.deleteSet(it.id) }
            }
        }
    }

    /** Today's sets, added and deleted exercises, order and supersets go into the routine ([RoutineWriteBack]). */
    private suspend fun writeBackToRoutine(full: SessionFull, routine: RoutineEntity) {
        val cards = full.exercises.sortedBy { it.sessionExercise.sortOrder }
        val slots = routineDao.exercisesOf(routine.id)
        val plan = RoutineWriteBack.plan(
            cards = cards.map { c ->
                val se = c.sessionExercise
                RoutineWriteBack.Card(se.routineExerciseId, se.exerciseId, se.supersetGroup, c.sets.any { it.isCompleted }, se.isSwappedOut)
            },
            slots = slots.map { RoutineWriteBack.Slot(it.id, it.exerciseId, it.supersetGroup) },
            keepMissing = routine.updatedAt > full.session.startedAt,
        )
        val kept = plan.mapNotNull { it.slotId }.toSet()
        routineDao.deleteExercises(slots.map { it.id }.filter { it !in kept })
        plan.forEachIndexed { i, line ->
            val card = line.card?.let { cards[it] }
            val slot = slots.firstOrNull { it.id == line.slotId }
            if (slot != null) {
                routineDao.updateExercise(slot.copy(sortOrder = i, supersetGroup = line.supersetGroup))
                val same = card != null && !card.sessionExercise.isSwappedOut && card.sessionExercise.exerciseId == slot.exerciseId
                if (same) writeBackSets(slot.id, card.sets)
            } else if (card != null) {
                val added = RoutineExerciseEntity(
                    routineId = routine.id,
                    exerciseId = card.sessionExercise.exerciseId,
                    sortOrder = i,
                    supersetGroup = line.supersetGroup,
                    restSec = card.sessionExercise.restSec,
                )
                writeBackSets(routineDao.insertExercise(added), card.sets)
            }
        }
    }

    /** Today's logged sets become the slot's sets; with nothing logged they stay as they were. */
    private suspend fun writeBackSets(reId: Long, sets: List<SetLogEntity>) {
        val done = sets.filter { it.isCompleted }.sortedBy { it.setIndex }
        if (done.isEmpty()) return
        val old = routineDao.setsOf(reId)
        routineDao.deleteSetsOf(reId)
        routineDao.insertSets(
            done.mapIndexed { i, s ->
                val o = old.getOrNull(i)
                val fixedReps = o?.targetRepsMin != null && o.targetRepsMin == o.targetRepsMax
                RoutineSetEntity(
                    routineExerciseId = reId,
                    setIndex = i,
                    setType = s.setType,
                    targetRepsMin = if (fixedReps || o == null) s.reps else o.targetRepsMin,
                    targetRepsMax = if (fixedReps || o == null) s.reps else o.targetRepsMax,
                    targetWeightKg = s.weightKg,
                    targetRpe = o?.targetRpe,
                    // Not today's: the next workout takes times and distances from history (left/right included).
                    targetDurationSec = o?.targetDurationSec,
                    targetDistanceM = o?.targetDistanceM,
                )
            },
        )
    }

    private suspend fun advanceProgramIfMatches(session: SessionEntity) {
        val program = programDao.getActive() ?: return
        if (program.program.scheduleMode == ScheduleMode.WEEKDAYS) return // the date decides (F3.4b)
        val days = program.days.sortedBy { it.dayIndex }
        val current = days.getOrNull(program.program.currentDayIndex) ?: return
        val matches = session.programDayId == current.id ||
            (session.programDayId == null && session.routineId != null && session.routineId == current.routineId)
        if (matches) {
            programDao.setCurrentDay(program.program.id, ProgramScheduler.advance(program.program.currentDayIndex, days.size), time.now())
        }
    }

    /**
     * Standalone manual cardio (SPEC F6.3, S19): a finished CARDIO session with one exercise and one completed
     * entry. From a program cardio day it advances the rotation (F3.4a). Returns the session id.
     */
    suspend fun logCardio(entry: CardioEntry): Long = logCardioInTransaction(entry).also { autoBackup.dataChanged() }

    private suspend fun logCardioInTransaction(entry: CardioEntry): Long = db.withTransaction {
        val now = time.now()
        val ex = exerciseDao.getById(entry.exerciseId)
        val end = entry.startedAt + entry.set.durationSec.orZero() * 1000L
        val session = SessionEntity(
            uuid = UUID.randomUUID().toString(),
            programDayId = entry.programDayId,
            name = ex?.name ?: "Cardio",
            startedAt = entry.startedAt,
            endedAt = end,
            zoneId = time.zone().id,
            notes = entry.notes?.ifBlank { null },
            status = SessionStatus.FINISHED,
            kind = SessionKind.CARDIO,
            createdAt = now,
            updatedAt = now,
        )
        val sessionId = sessionDao.insert(session)
        val seId = sessionDao.insertExercise(SessionExerciseEntity(sessionId = sessionId, exerciseId = entry.exerciseId, sortOrder = 0))
        sessionDao.insertSet(
            entry.set.copy(
                uuid = UUID.randomUUID().toString(),
                sessionExerciseId = seId,
                setIndex = 0,
                isCompleted = true,
                completedAt = end,
            ),
        )
        advanceProgramIfMatches(session.copy(id = sessionId))
        sessionId
    }

    /** Discard (confirmation in UI: destructive). */
    suspend fun discard(sessionId: Long) = updateSession(sessionId) { it.copy(status = SessionStatus.DISCARDED, endedAt = time.now()) }

    /** Delete a past session (F8.3, confirmed in UI). Later sessions may become PRs again (F9.2). */
    suspend fun deleteSession(sessionId: Long) {
        val exerciseIds = sessionDao.exercisesOf(sessionId).map { it.exerciseId }.distinct()
        sessionDao.delete(sessionId)
        progress.recomputePrs(exerciseIds)
        autoBackup.dataChanged() // Health Connect deletes it too (M5)
    }

    /**
     * Warm-ups (F4.11): insert [sets] (kg, reps) as WARMUP sets before the existing ones. Returns how many
     * were added.
     */
    suspend fun addWarmups(seId: Long, sets: List<Pair<Double, Int>>): Int = db.withTransaction {
        if (sets.isEmpty()) return@withTransaction 0
        val existing = sessionDao.setsOf(seId)
        sessionDao.updateSets(existing.map { it.copy(setIndex = it.setIndex + sets.size) })
        sessionDao.insertSets(
            sets.mapIndexed { i, (kg, reps) ->
                SetLogEntity(
                    uuid = UUID.randomUUID().toString(),
                    sessionExerciseId = seId,
                    setIndex = i,
                    setType = SetType.WARMUP,
                    weightKg = kg,
                    reps = reps,
                )
            },
        )
        sets.size
    }

    suspend fun getFull(sessionId: Long): SessionFull? = sessionDao.getFull(sessionId)

    private fun SessionFull.toStatSets(): List<StatSet> = exercises.flatMap { ex ->
        ex.sets.map { StatSet(ex.sessionExercise.exerciseId, it.setType, it.weightKg, it.reps, it.isCompleted) }
    }

    private fun RoutineSetEntity.toTarget() = SetTarget(
        setType = setType,
        repsMin = targetRepsMin,
        repsMax = targetRepsMax,
        weightKg = targetWeightKg,
        rpe = targetRpe,
        durationSec = targetDurationSec,
        distanceM = targetDistanceM,
    )

    companion object {
        const val DEFAULT_SETS = 3
        const val PROGRESSION_HISTORY = 2
    }
}

/** What the cardio entry screen saves; [set] carries duration, distance and the optional extras. */
data class CardioEntry(
    val exerciseId: Long,
    val startedAt: Long,
    val set: SetLogEntity,
    val notes: String?,
    val programDayId: Long?,
)

private fun Int?.orZero() = this ?: 0

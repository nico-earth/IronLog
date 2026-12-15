package app.ironlog.data.importer

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import app.ironlog.data.db.IronLogDatabase
import app.ironlog.data.repo.ProgramRepository
import app.ironlog.data.repo.RoutineRepository
import app.ironlog.data.repo.TimeSource
import app.ironlog.data.repo.localDateOf
import app.ironlog.domain.calc.jefit.JefitPlanCsv
import app.ironlog.domain.calc.jefit.JefitPlanDay
import app.ironlog.domain.calc.jefit.JefitPlanSelection
import app.ironlog.domain.calc.jefit.JefitProposal
import app.ironlog.domain.model.ProgramDayDraft
import app.ironlog.domain.model.ProgramDayType
import app.ironlog.domain.model.ProgramDraft
import app.ironlog.domain.model.RoutineDraft
import app.ironlog.domain.model.RoutineExerciseDraft
import app.ironlog.domain.model.RoutineSetDraft
import java.time.Instant
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One line of the review list: a Jefit plan exercise, what it becomes, and when it was last done on that day. */
data class PlanItem(
    val key: String,
    val jefitName: String,
    /** null = no IronLog exercise matches; ticking it creates one. */
    val exerciseId: Long?,
    val exerciseName: String,
    val lastOnDay: LocalDate?,
    val sets: Int,
    val restSec: Int?,
    val preselected: Boolean,
)

data class PlanDayReview(val number: Int, val name: String, val items: List<PlanItem>)

data class PlanImportResult(val routines: List<String>, val exercises: Int, val created: Int, val programName: String?, val active: Boolean)

/**
 * Imports Jefit routines from the "workout plan" CSV: each Jefit day becomes a routine
 * with the ticked exercises, the set count and Jefit's rest; reps and weights stay empty so history prefills them.
 * The imported days also become a new rotation program, active only if the user asks.
 */
@Singleton
class JefitPlanImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: IronLogDatabase,
    private val history: JefitImporter,
    private val routines: RoutineRepository,
    private val programs: ProgramRepository,
    private val time: TimeSource,
) {
    suspend fun read(uri: Uri): List<JefitPlanDay>? = withContext(Dispatchers.IO) {
        val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } ?: return@withContext null
        JefitPlanCsv.parse(text)
    }

    suspend fun review(days: List<JefitPlanDay>): List<PlanDayReview> {
        val matcher = history.matcher()
        val names = db.exerciseDao().getAllWithMuscles().associate { it.exercise.id to it.exercise.name }
        val last = db.progressDao().lastDoneBySessionName().associate { r ->
            (r.sessionName.trim().lowercase() to r.exerciseId) to localDateOf(r.startedAt, r.zoneId)
        }
        val today = Instant.ofEpochMilli(time.now()).atZone(time.zone()).toLocalDate()
        val since = today.minusMonths(JefitPlanSelection.RECENT_MONTHS)
        return days.map { day ->
            PlanDayReview(
                day.number,
                day.name,
                day.exercises.mapIndexed { i, e ->
                    val id = (matcher.match(e.name) as? JefitProposal.Existing)?.exerciseId
                    PlanItem(
                        key = "${day.number}:$i",
                        jefitName = e.name,
                        exerciseId = id,
                        exerciseName = id?.let { names[it] } ?: e.name,
                        lastOnDay = id?.let { last[day.name.trim().lowercase() to it] },
                        sets = if (e.isCardio) 1 else e.sets ?: DEFAULT_SETS,
                        restSec = e.timerSec?.takeIf { !e.isCardio && it > 0 },
                        preselected = JefitPlanSelection.preselect(day.name, id, last, since),
                    )
                },
            )
        }
    }

    /** Creates one routine per day with at least one ticked exercise, then the program. All or nothing. */
    suspend fun import(review: List<PlanDayReview>, ticked: Set<String>, makeActive: Boolean): PlanImportResult {
        val now = time.now()
        return db.withTransaction {
            val existing = db.routineDao().allRoutines().map { it.name.lowercase() }.toMutableSet()
            var created = 0
            var exercises = 0
            val made = mutableListOf<Pair<String, Long>>()
            for (day in review) {
                val items = day.items.filter { it.key in ticked }
                if (items.isEmpty()) continue
                val drafts = items.map { item ->
                    val id = item.exerciseId ?: history.createExercise(JefitProposal.Create(item.jefitName), now).also { created++ }
                    RoutineExerciseDraft(
                        exerciseId = id,
                        restSec = item.restSec,
                        sets = List(item.sets) { RoutineSetDraft(repsMin = null, repsMax = null) },
                    )
                }
                exercises += drafts.size
                val name = unique(day.name, existing)
                made += name to routines.save(RoutineDraft(name = name, notes = "Imported from Jefit", exercises = drafts))
            }
            val programName = if (made.isNotEmpty()) {
                val p = unique(PROGRAM_NAME, db.programDao().allPrograms().map { it.name.lowercase() }.toMutableSet())
                programs.save(
                    ProgramDraft(
                        name = p,
                        notes = "Imported from Jefit",
                        days = made.map { (name, id) -> ProgramDayDraft(label = name, type = ProgramDayType.ROUTINE, routineId = id) },
                        makeActive = makeActive,
                    ),
                )
                p
            } else {
                null
            }
            PlanImportResult(made.map { it.first }, exercises, created, programName, makeActive && programName != null)
        }
    }

    private fun unique(name: String, taken: MutableSet<String>): String {
        var candidate = name.trim()
        var n = 2
        while (candidate.lowercase() in taken) candidate = "${name.trim()} ($n)".also { n++ }
        taken += candidate.lowercase()
        return candidate
    }

    private companion object {
        const val DEFAULT_SETS = 3
        const val PROGRAM_NAME = "Jefit plan"
    }
}

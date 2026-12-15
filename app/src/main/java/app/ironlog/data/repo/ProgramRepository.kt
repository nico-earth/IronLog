package app.ironlog.data.repo

import androidx.room.withTransaction
import app.ironlog.data.db.IronLogDatabase
import app.ironlog.data.db.ProgramDao
import app.ironlog.data.db.ProgramDayEntity
import app.ironlog.data.db.ProgramEntity
import app.ironlog.data.db.ProgramWithDays
import app.ironlog.domain.calc.ProgramScheduler
import app.ironlog.domain.calc.WeekdaySchedule
import app.ironlog.domain.model.ProgramDayDraft
import app.ironlog.domain.model.ProgramDraft
import app.ironlog.domain.model.ScheduleMode
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Active program's next day for Home: "Next: Legs · day 4/7" (F3.4). In WEEKDAYS mode (F3.4b) [day] is
 * today's day when [isToday], otherwise the next scheduled one, [daysUntil] days from now.
 */
data class NextDay(
    val programId: Long,
    val programName: String,
    val day: ProgramDayEntity,
    val index: Int,
    val count: Int,
    val days: List<ProgramDayEntity>,
    val mode: ScheduleMode = ScheduleMode.ROTATION,
    val isToday: Boolean = true,
    val daysUntil: Int = 0,
)

/** Custom programs: ordered rotation of routine / cardio / run / rest days (SPEC §5.2, F3.4). */
@Singleton
class ProgramRepository @Inject constructor(
    private val db: IronLogDatabase,
    private val dao: ProgramDao,
    private val time: TimeSource,
) {
    val programs: Flow<List<ProgramWithDays>> = dao.observePrograms()

    val nextDay: Flow<NextDay?> = dao.observeActive().map { p ->
        p ?: return@map null
        val days = p.days.sortedBy { it.dayIndex }
        if (days.isEmpty()) return@map null
        val pinned = days.mapIndexedNotNull { i, d -> d.weekday?.let { WeekdaySchedule.Pinned(i, it) } }
        if (p.program.scheduleMode == ScheduleMode.WEEKDAYS && pinned.isNotEmpty()) {
            val today = Instant.ofEpochMilli(time.now()).atZone(time.zone()).dayOfWeek
            WeekdaySchedule.todayIndex(pinned, today)?.let { i ->
                return@map NextDay(p.program.id, p.program.name, days[i], i, days.size, days, ScheduleMode.WEEKDAYS)
            }
            val (i, ahead) = WeekdaySchedule.nextAfter(pinned, today) ?: return@map null
            return@map NextDay(p.program.id, p.program.name, days[i], i, days.size, days, ScheduleMode.WEEKDAYS, false, ahead)
        }
        val idx = p.program.currentDayIndex.coerceIn(0, days.lastIndex)
        NextDay(p.program.id, p.program.name, days[idx], idx, days.size, days)
    }

    suspend fun draft(id: Long): ProgramDraft? {
        val p = dao.getFull(id) ?: return null
        return ProgramDraft(
            id = id,
            name = p.program.name,
            notes = p.program.notes.orEmpty(),
            makeActive = p.program.isActive,
            scheduleMode = p.program.scheduleMode,
            days = p.days.sortedBy { it.dayIndex }.map {
                ProgramDayDraft(it.id, it.label, it.type, it.routineId, it.cardioPlan.orEmpty(), it.weekday, key = it.id)
            },
        )
    }

    /** Save, keeping the rotation pointer on the same day even after reorders/inserts (acceptance 10b). */
    suspend fun save(draft: ProgramDraft): Long = db.withTransaction {
        val now = time.now()
        val name = draft.name.trim().ifEmpty { "Program" }
        val existing = if (draft.id != 0L) dao.getFull(draft.id) else null
        val programId = if (existing == null) {
            dao.insert(
                ProgramEntity(
                    uuid = UUID.randomUUID().toString(),
                    name = name,
                    notes = draft.notes.ifBlank {
                        null
                    },
                    scheduleMode = draft.scheduleMode,
                    createdAt = now,
                    updatedAt = now
                )
            )
        } else {
            dao.update(
                existing.program.copy(
                    name = name,
                    notes = draft.notes.ifBlank {
                        null
                    },
                    scheduleMode = draft.scheduleMode,
                    updatedAt = now
                ),
            )
            existing.program.id
        }
        val oldDays = existing?.days?.sortedBy { it.dayIndex }.orEmpty()
        val oldIndex = existing?.program?.currentDayIndex ?: 0
        val currentDayId = oldDays.getOrNull(oldIndex)?.id
        val keep = draft.days.map { it.id }.filter { it != 0L }.toSet()
        val removed = oldDays.map { it.id }.filter { it !in keep }
        if (removed.isNotEmpty()) dao.deleteDays(removed)
        val newIds = draft.days.mapIndexed { i, d ->
            val e = ProgramDayEntity(
                id = d.id,
                programId = programId,
                dayIndex = i,
                label = d.label.trim().ifEmpty { d.type.label },
                type = d.type,
                routineId = d.routineId,
                cardioPlan = d.cardioPlan.ifBlank { null },
                weekday = d.weekday,
            )
            if (d.id == 0L) dao.insertDay(e) else d.id.also { dao.updateDay(e) }
        }
        dao.setCurrentDay(programId, ProgramScheduler.indexAfterEdit(currentDayId, oldIndex, newIds), now)
        if (draft.makeActive) {
            dao.deactivateAll()
            dao.activate(programId)
        }
        programId
    }

    suspend fun setActive(id: Long) = db.withTransaction {
        dao.deactivateAll()
        dao.activate(id)
    }

    suspend fun deactivate() = dao.deactivateAll()

    /** "Skip day" and "Mark done" on cardio/rest days both advance the pointer (F3.4, F3.4a). */
    suspend fun advance(programId: Long) = db.withTransaction {
        val p = dao.getFull(programId) ?: return@withTransaction
        dao.setCurrentDay(programId, ProgramScheduler.advance(p.program.currentDayIndex, p.days.size), time.now())
    }

    /** A run or cardio entry started from program day [programDayId] advances the rotation if that day is current (F3.4a). */
    suspend fun advanceIfCurrent(programDayId: Long?) = db.withTransaction {
        if (programDayId == null) return@withTransaction
        val p = dao.getActive() ?: return@withTransaction
        if (p.program.scheduleMode == ScheduleMode.WEEKDAYS) return@withTransaction
        val days = p.days.sortedBy { it.dayIndex }
        if (days.getOrNull(p.program.currentDayIndex)?.id == programDayId) {
            dao.setCurrentDay(p.program.id, ProgramScheduler.advance(p.program.currentDayIndex, days.size), time.now())
        }
    }

    suspend fun day(id: Long): ProgramDayEntity? = dao.getDay(id)

    /** "Pick another day". */
    suspend fun pickDay(programId: Long, index: Int) = dao.setCurrentDay(programId, index, time.now())

    suspend fun duplicate(id: Long): Long? {
        val d = draft(id) ?: return null
        return save(d.copy(id = 0, name = "${d.name} (copy)", makeActive = false, days = d.days.map { it.copy(id = 0) }))
    }

    suspend fun delete(id: Long) = dao.delete(id)
}

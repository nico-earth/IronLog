package app.ironlog.data.repo

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import app.ironlog.data.db.StepDao
import app.ironlog.data.db.StepDayEntity
import app.ironlog.data.health.StepsGateway
import app.ironlog.data.health.StepsStatus
import app.ironlog.domain.calc.StepStats
import java.time.Instant
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** [status] is null until the first check. [hidden] = "Not now" on Home. */
data class StepsState(
    val status: StepsStatus? = null,
    val today: LocalDate,
    val days: Map<LocalDate, Int> = emptyMap(),
    val hidden: Boolean = false,
) {
    val todaySteps: Int get() = days[today] ?: 0
}

/** Daily steps: read from the phone while the app is open, kept in the database. Information only, no calories. */
@Singleton
class StepsRepository @Inject constructor(
    private val dao: StepDao,
    private val gateway: StepsGateway,
    private val dataStore: DataStore<Preferences>,
    private val time: TimeSource,
) {
    private val lock = Mutex()
    private val live = MutableStateFlow<Pair<StepsStatus?, LocalDate>>(null to today())

    val state: Flow<StepsState> =
        combine(live, dao.observeAll(), dataStore.data.map { it[HIDDEN] ?: false }) { (status, today), rows, hidden ->
            StepsState(status, today, rows.associate { LocalDate.parse(it.date) to it.steps }, hidden)
        }

    fun day(date: LocalDate): Flow<Int?> = dao.observeDay(date.toString())

    suspend fun setHidden(hidden: Boolean) {
        dataStore.edit { it[HIDDEN] = hidden }
    }

    /**
     * Reads from the last stored day (it may have been stored half-way) up to today, so days with the app closed are
     * caught up. A failed read keeps what is stored; the next call tries again.
     */
    suspend fun sync(): Unit = lock.withLock {
        val today = today()
        try {
            val status = gateway.status()
            live.value = status to today
            if (status == StepsStatus.READY) readUpTo(today)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Health Connect busy, updating or rate limited: the stored numbers stay on screen.
            live.value = live.value.first to today
        }
    }

    private suspend fun readUpTo(today: LocalDate) {
        val stored = dao.all().associate { it.date to it.steps }
        val oldest = today.minusDays(MAX_BACK_DAYS)
        val from = dao.lastDate()?.let(LocalDate::parse)?.coerceIn(oldest, today) ?: oldest
        val changed = gateway.read(from, today).mapNotNull { (date, read) ->
            val old = stored[date.toString()]
            val steps = StepStats.merged(date, today, old, read)
            if (steps == old) null else StepDayEntity(date.toString(), steps, time.now())
        }
        if (changed.isNotEmpty()) dao.upsert(changed)
    }

    private fun today(): LocalDate = Instant.ofEpochMilli(time.now()).atZone(time.zone()).toLocalDate()

    private companion object {
        val HIDDEN = booleanPreferencesKey("stepsHidden")

        /** Health Connect gives at most the 30 days before the permission. */
        const val MAX_BACK_DAYS = 29L
    }
}

package app.ironlog.data.health

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import app.ironlog.data.db.GpsDao
import app.ironlog.data.db.HealthDao
import app.ironlog.data.db.HealthSyncEntity
import app.ironlog.data.repo.TimeSource
import app.ironlog.data.repo.toTrackPoint
import app.ironlog.domain.calc.ActivitySummary
import app.ironlog.domain.calc.HealthMapping
import app.ironlog.domain.calc.HealthWrite
import app.ironlog.domain.calc.SessionSummary
import app.ironlog.domain.calc.SyncedItem
import app.ironlog.domain.calc.TrackPoint
import app.ironlog.domain.model.SessionKind
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Health Connect state (M5 block 4). Like auto-backup, it belongs to this phone (permissions are granted per
 * install), so it lives outside AppSettings and never travels in a backup.
 */
data class HealthState(
    val enabled: Boolean = false,
    /** Only sessions and runs starting at or after this are sent; 0 = all history. */
    val since: Long = 0,
    val lastAt: Long? = null,
    val lastWritten: Int = 0,
    val lastDeleted: Int = 0,
    val lastError: String? = null,
)

@Singleton
class HealthStore @Inject constructor(private val dataStore: DataStore<Preferences>) {
    private object Keys {
        val ENABLED = booleanPreferencesKey("healthEnabled")
        val SINCE = longPreferencesKey("healthSince")
        val LAST_AT = longPreferencesKey("healthLastAt")
        val LAST_WRITTEN = intPreferencesKey("healthLastWritten")
        val LAST_DELETED = intPreferencesKey("healthLastDeleted")
        val LAST_ERROR = stringPreferencesKey("healthLastError")
    }

    val state: Flow<HealthState> = dataStore.data.map { p ->
        HealthState(
            enabled = p[Keys.ENABLED] ?: false,
            since = p[Keys.SINCE] ?: 0,
            lastAt = p[Keys.LAST_AT],
            lastWritten = p[Keys.LAST_WRITTEN] ?: 0,
            lastDeleted = p[Keys.LAST_DELETED] ?: 0,
            lastError = p[Keys.LAST_ERROR],
        )
    }

    suspend fun current(): HealthState = state.first()

    suspend fun enable(since: Long) = dataStore.edit { p ->
        p[Keys.ENABLED] = true
        p[Keys.SINCE] = since
        p.remove(Keys.LAST_ERROR)
    }

    suspend fun setSince(since: Long) = dataStore.edit { it[Keys.SINCE] = since }

    suspend fun disable() = dataStore.edit { p ->
        p[Keys.ENABLED] = false
        p.remove(Keys.LAST_ERROR)
    }

    suspend fun recordSuccess(at: Long, written: Int, deleted: Int) = dataStore.edit { p ->
        p[Keys.LAST_AT] = at
        p[Keys.LAST_WRITTEN] = written
        p[Keys.LAST_DELETED] = deleted
        p.remove(Keys.LAST_ERROR)
    }

    suspend fun recordError(message: String) = dataStore.edit { it[Keys.LAST_ERROR] = message }
}

/** The Health Connect calls IronLog makes; [HealthConnectGateway] is the real one, tests use a fake. */
interface HealthGateway {
    /** Available and every permission IronLog asks for granted. */
    suspend fun ready(): Boolean

    suspend fun write(writes: List<HealthWrite>, route: suspend (Long) -> List<TrackPoint>)

    /** Deletes the session records and their distance and calorie records. */
    suspend fun delete(clientIds: List<String>)
}

sealed interface HealthSyncResult {
    data class Done(val written: Int, val deleted: Int) : HealthSyncResult

    data object Off : HealthSyncResult

    /** Health Connect missing or a permission revoked: no point retrying until the user acts. */
    data object NotReady : HealthSyncResult
}

/**
 * One sync pass: everything finished in range that is new or changed is written (upsert by client id), and what
 * was deleted in IronLog is deleted in Health Connect. Works in chunks and records progress after each, so a long
 * first sync (years of Jefit history) resumes where it stopped.
 */
@Singleton
class HealthSync @Inject constructor(
    private val dao: HealthDao,
    private val gps: GpsDao,
    private val store: HealthStore,
    private val gateway: HealthGateway,
    private val time: TimeSource,
) {
    suspend fun run(): HealthSyncResult {
        val state = store.current()
        if (!state.enabled) return HealthSyncResult.Off
        if (!gateway.ready()) {
            store.recordError("Health Connect isn't available or a permission was removed. Open Settings → Health Connect.")
            return HealthSyncResult.NotReady
        }
        val sessions = dao.sessions().map { it.toSummary() }
        val activities = gps.finished().map {
            ActivitySummary(
                it.id, it.uuid, it.type, it.startedAt, it.endedAt, it.zoneId, it.distanceM, it.notes, it.updatedAt,
                imported = it.importSource != null,
            )
        }
        val items = sessions.mapNotNull(HealthMapping::session) + activities.mapNotNull(HealthMapping::activity)
        val allIds = sessions.map { HealthMapping.sessionId(it.uuid) }.toSet() + activities.map { HealthMapping.activityId(it.uuid) }
        val synced = dao.synced().map { SyncedItem(it.clientId, it.version, it.fingerprint) }
        val plan = HealthMapping.plan(items.filter { it.start >= state.since }, allIds, synced)

        plan.delete.chunked(CHUNK).forEach { ids ->
            gateway.delete(ids)
            dao.delete(ids)
        }
        // Oldest first, so an interrupted first sync has sent a continuous stretch of history.
        plan.write.sortedBy { it.item.start }.chunked(CHUNK).forEach { chunk ->
            gateway.write(chunk) { activityId -> gps.pointsOf(activityId).filter { it.accepted }.map { it.toTrackPoint() } }
            dao.upsert(chunk.map { HealthSyncEntity(it.item.clientId, it.version, it.item.fingerprint) })
        }
        store.recordSuccess(time.now(), plan.write.size, plan.delete.size)
        return HealthSyncResult.Done(plan.write.size, plan.delete.size)
    }

    /** After disconnecting: the next connect starts from scratch (Health Connect may have been cleared). */
    suspend fun forget() = dao.clear()

    private fun app.ironlog.data.db.SessionHealthRow.toSummary() = SessionSummary(
        uuid = uuid,
        name = name,
        notes = notes,
        startedAt = startedAt,
        endedAt = endedAt,
        zoneId = zoneId,
        kind = runCatching { SessionKind.valueOf(kind) }.getOrDefault(SessionKind.GYM),
        updatedAt = updatedAt,
        imported = importSource != null,
        firstExercise = firstExercise,
        durationSec = durationSec,
        distanceM = distanceM,
        calories = calories,
    )

    private companion object {
        const val CHUNK = 50
    }
}

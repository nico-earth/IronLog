package app.ironlog.data.repo

import app.ironlog.data.db.BodyMetricDao
import app.ironlog.data.db.BodyMetricEntity
import app.ironlog.domain.model.BodyFatMethod
import app.ironlog.domain.model.BodyMetricType
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

/** Body metrics (SPEC F10.1, S15). Values are canonical: kg, meters, percent. */
@Singleton
class BodyRepository @Inject constructor(
    private val dao: BodyMetricDao,
    private val time: TimeSource,
) {
    val all: Flow<List<BodyMetricEntity>> = dao.observeAll()

    val latestWeight: Flow<BodyMetricEntity?> = dao.observeLatest(BodyMetricType.WEIGHT)

    fun today(): LocalDate = Instant.ofEpochMilli(time.now()).atZone(time.zone()).toLocalDate()

    suspend fun add(
        type: BodyMetricType,
        value: Double,
        date: LocalDate = today(),
        notes: String? = null,
        method: BodyFatMethod? = null,
        details: String? = null,
    ): Long {
        val now = time.now()
        return dao.insert(
            BodyMetricEntity(
                uuid = UUID.randomUUID().toString(),
                date = date.toString(),
                type = type,
                value = value,
                notes = notes?.ifBlank { null },
                createdAt = now,
                updatedAt = now,
                method = method,
                details = details,
            ),
        )
    }

    suspend fun update(e: BodyMetricEntity) = dao.update(e.copy(updatedAt = time.now()))

    suspend fun delete(e: BodyMetricEntity) = dao.delete(e.id)

    /** Undo of [delete]. */
    suspend fun restore(e: BodyMetricEntity) {
        dao.insert(e)
    }
}

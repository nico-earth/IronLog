package app.ironlog.data.health

import android.content.Context
import android.os.Build
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseRoute
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import dagger.hilt.android.qualifiers.ApplicationContext
import app.ironlog.domain.calc.HealthExercise
import app.ironlog.domain.calc.HealthOrigin
import app.ironlog.domain.calc.HealthWrite
import app.ironlog.domain.calc.TrackPoint
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton

/** Sends workouts to Health Connect (M5 block 4); write only. On-device: no network. Steps: [HealthConnectSteps]. */
@Singleton
class HealthConnectGateway @Inject constructor(@ApplicationContext private val context: Context) : HealthGateway {
    fun status(): Int = HealthConnectClient.getSdkStatus(context)

    private fun client(): HealthConnectClient? =
        if (status() == HealthConnectClient.SDK_AVAILABLE) HealthConnectClient.getOrCreate(context) else null

    suspend fun granted(): Set<String> = client()?.permissionController?.getGrantedPermissions().orEmpty()

    override suspend fun ready(): Boolean = granted().containsAll(PERMISSIONS)

    suspend fun revokeAll() {
        client()?.permissionController?.revokeAllPermissions()
    }

    override suspend fun write(writes: List<HealthWrite>, route: suspend (Long) -> List<TrackPoint>) {
        val c = client() ?: error("Health Connect is not available")
        val device = Device(type = Device.TYPE_PHONE, manufacturer = Build.MANUFACTURER, model = Build.MODEL)
        val records = writes.flatMap { w -> HealthRecords.of(w, w.item.activityId?.let { route(it) }.orEmpty(), device) }
        // Clear distance/calories that an edit removed; deleting ids that don't exist is a no-op.
        val stale = writes.flatMap { w ->
            listOfNotNull(w.item.distanceId.takeIf { w.item.distanceM == null }, w.item.caloriesId.takeIf { w.item.calories == null })
        }
        if (stale.isNotEmpty()) {
            c.deleteRecords(DistanceRecord::class, emptyList(), stale)
            c.deleteRecords(TotalCaloriesBurnedRecord::class, emptyList(), stale)
        }
        c.insertRecords(records)
    }

    override suspend fun delete(clientIds: List<String>) {
        val c = client() ?: error("Health Connect is not available")
        c.deleteRecords(ExerciseSessionRecord::class, emptyList(), clientIds)
        c.deleteRecords(DistanceRecord::class, emptyList(), clientIds.map { "$it-d" })
        c.deleteRecords(TotalCaloriesBurnedRecord::class, emptyList(), clientIds.map { "$it-c" })
    }

    companion object {
        val PERMISSIONS = setOf(
            HealthPermission.getWritePermission(ExerciseSessionRecord::class),
            HealthPermission.getWritePermission(DistanceRecord::class),
            HealthPermission.getWritePermission(TotalCaloriesBurnedRecord::class),
            HealthPermission.PERMISSION_WRITE_EXERCISE_ROUTE,
        )
    }
}

/** IronLog items → Health Connect records. Separate from the client so it can be unit-tested. */
object HealthRecords {
    fun of(w: HealthWrite, route: List<TrackPoint>, device: Device): List<Record> {
        val item = w.item
        val start = Instant.ofEpochMilli(item.start)
        val end = Instant.ofEpochMilli(item.end)
        val zone = runCatching { ZoneId.of(item.zoneId) }.getOrDefault(ZoneOffset.UTC).rules
        val startOffset = zone.getOffset(start)
        val endOffset = zone.getOffset(end)
        fun meta(id: String) = when (item.origin) {
            HealthOrigin.LIVE -> Metadata.activelyRecorded(device, id, w.version)
            HealthOrigin.MANUAL -> Metadata.manualEntry(id, w.version, device)
            HealthOrigin.IMPORTED -> Metadata.unknownRecordingMethod(id, w.version, device)
        }
        // Health Connect rejects route points outside [start, end): the last GPX point is often exactly the end.
        val locations = route.filter { it.t >= item.start && it.t < item.end }.map {
            ExerciseRoute.Location(
                time = Instant.ofEpochMilli(it.t),
                latitude = it.lat,
                longitude = it.lon,
                altitude = it.altitudeM?.let(Length::meters),
            )
        }
        val session = ExerciseSessionRecord(
            startTime = start,
            startZoneOffset = startOffset,
            endTime = end,
            endZoneOffset = endOffset,
            metadata = meta(item.clientId),
            exerciseType = exerciseType(item.exercise),
            title = item.title,
            notes = item.notes,
            exerciseRoute = locations.takeIf { it.isNotEmpty() }?.let(::ExerciseRoute),
        )
        return listOfNotNull(
            session,
            item.distanceM?.let { DistanceRecord(start, startOffset, end, endOffset, Length.meters(it), meta(item.distanceId)) },
            item.calories?.let {
                TotalCaloriesBurnedRecord(start, startOffset, end, endOffset, Energy.kilocalories(it.toDouble()), meta(item.caloriesId))
            },
        )
    }

    fun exerciseType(e: HealthExercise): Int = when (e) {
        HealthExercise.STRENGTH -> ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING
        HealthExercise.RUNNING -> ExerciseSessionRecord.EXERCISE_TYPE_RUNNING
        HealthExercise.RUNNING_TREADMILL -> ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL
        HealthExercise.WALKING -> ExerciseSessionRecord.EXERCISE_TYPE_WALKING
        HealthExercise.HIKING -> ExerciseSessionRecord.EXERCISE_TYPE_HIKING
        HealthExercise.BIKING -> ExerciseSessionRecord.EXERCISE_TYPE_BIKING
        HealthExercise.BIKING_STATIONARY -> ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY
        HealthExercise.ELLIPTICAL -> ExerciseSessionRecord.EXERCISE_TYPE_ELLIPTICAL
        HealthExercise.ROWING_MACHINE -> ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE
        HealthExercise.STAIR_CLIMBING_MACHINE -> ExerciseSessionRecord.EXERCISE_TYPE_STAIR_CLIMBING_MACHINE
        HealthExercise.SWIMMING_POOL -> ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL
        HealthExercise.OTHER -> ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT
    }
}

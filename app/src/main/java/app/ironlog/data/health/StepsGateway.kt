package app.ironlog.data.health

import android.annotation.SuppressLint
import android.content.Context
import android.health.connect.DeviceDataSource
import android.health.connect.HealthConnectException
import android.health.connect.HealthConnectManager
import android.os.Build
import android.os.OutcomeReceiver
import android.os.ext.SdkExtensions
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.time.TimeRangeFilter
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import java.time.Period
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

enum class StepsStatus {
    /** Android 13 or older: Health Connect doesn't count steps there. */
    UNSUPPORTED,

    /** Android 14+, but the system update with the step counter (or Health Connect itself) is missing. */
    UPDATE_NEEDED,
    NO_PERMISSION,
    READY,
}

/** The phone's own step count. [HealthConnectSteps] is the real one, tests use a fake. */
interface StepsGateway {
    suspend fun status(): StepsStatus

    /** Steps per local day, [from] to [to] inclusive. Days without any count are missing. */
    suspend fun read(from: LocalDate, to: LocalDate): Map<LocalDate, Int>
}

/**
 * Reads the steps Health Connect records from this phone's sensor (Android 14+ with SDK extension 20). It counts all day
 * while any app holds READ_STEPS, also when IronLog is closed, so no service is needed. Steps other apps wrote are
 * left out: the phone only, nothing twice.
 */
@Singleton
class HealthConnectSteps @Inject constructor(@ApplicationContext private val context: Context) : StepsGateway {
    private var ownName: String? = null

    override suspend fun status(): StepsStatus = when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> StepsStatus.UNSUPPORTED
        extension() < COUNTS_STEPS || HealthConnectClient.getSdkStatus(context) != HealthConnectClient.SDK_AVAILABLE ->
            StepsStatus.UPDATE_NEEDED
        PERMISSION in client().permissionController.getGrantedPermissions() -> StepsStatus.READY
        else -> StepsStatus.NO_PERMISSION
    }

    override suspend fun read(from: LocalDate, to: LocalDate): Map<LocalDate, Int> {
        val range = TimeRangeFilter.between(from.atStartOfDay(), to.plusDays(1).atStartOfDay())
        val c = client()
        val own = ownName ?: currentDevice()?.also { ownName = it }
        // Only needed when the phone can't tell its own name: who wrote steps in this period?
        val writers = if (own != null) {
            emptySet()
        } else {
            c.aggregate(AggregateRequest(setOf(StepsRecord.COUNT_TOTAL), range)).dataOrigins.map { it.packageName }.toSet()
        }
        return c.aggregateGroupByPeriod(
            AggregateGroupByPeriodRequest(
                metrics = setOf(StepsRecord.COUNT_TOTAL),
                timeRangeFilter = range,
                timeRangeSlicer = Period.ofDays(1),
                dataOriginFilter = StepSources.phone(own, writers).map(::DataOrigin).toSet(),
            ),
        ).mapNotNull { day -> day.result[StepsRecord.COUNT_TOTAL]?.let { day.startTime.toLocalDate() to it.toInt() } }.toMap()
    }

    private fun client() = HealthConnectClient.getOrCreate(context)

    private fun extension(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        SdkExtensions.getExtensionVersion(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    } else {
        0
    }

    /** The name this phone's steps are filed under since June 2026. Null on older system updates. */
    @SuppressLint("NewApi") // Guarded by the extension version, which lint can't follow.
    private suspend fun currentDevice(): String? {
        if (extension() < NAMES_DEVICE) return null
        val manager = context.getSystemService(HealthConnectManager::class.java) ?: return null
        return runCatching {
            suspendCancellableCoroutine { done ->
                manager.getCurrentDeviceDataSource(
                    context.mainExecutor,
                    object : OutcomeReceiver<DeviceDataSource, HealthConnectException> {
                        override fun onResult(result: DeviceDataSource) = done.resume(result.deviceDataOrigin.packageName)

                        override fun onError(error: HealthConnectException) = done.resume(null)
                    },
                )
            }
        }.getOrNull()
    }

    companion object {
        val PERMISSION = HealthPermission.getReadPermission(StepsRecord::class)
        private const val COUNTS_STEPS = 20
        private const val NAMES_DEVICE = 22
    }
}

/** Which Health Connect sources are the phone's own sensor. */
object StepSources {
    /** Until June 2026. Always in the filter: an empty filter would mean "every app". */
    private const val BEFORE_JUNE_2026 = "android"
    private const val PHONE_PREFIX = "com.android.healthconnect.phone."

    /** [own] = this phone's name if it is known; otherwise the phone among the [writers]. */
    fun phone(own: String?, writers: Set<String>): Set<String> =
        setOf(BEFORE_JUNE_2026) + (own?.let(::setOf) ?: writers.filter { it.startsWith(PHONE_PREFIX) }.toSet())
}

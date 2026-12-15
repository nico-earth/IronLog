package app.ironlog.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import dagger.hilt.android.qualifiers.ApplicationContext
import app.ironlog.BuildConfig
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.Fix
import app.ironlog.domain.calc.Gpx
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow

/** A stream of fixes; collecting subscribes, cancelling unsubscribes. */
interface LocationSource {
    val name: String
    fun fixes(): Flow<Fix>
}

/**
 * Picks the providers for a run (SPEC F7.5, F7.4a): the Fused provider at high accuracy, 1 s; the platform
 * GPS provider when Play Services is missing and as the stall fallback; in debug builds with "Simulated GPS"
 * on, a GPX playback with a "simulate stall" switch (acceptance M3 #8).
 */
@Singleton
class LocationSources @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
) {
    /** Debug: fixes are withheld until this elapsed-realtime-free wall clock time (ms). */
    private val _stallUntil = MutableStateFlow(0L)
    val stallUntil: StateFlow<Long> = _stallUntil

    fun simulateStall(seconds: Int) {
        _stallUntil.value = System.currentTimeMillis() + seconds * 1000L
    }

    fun hasPermission(): Boolean = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

    suspend fun primary(): LocationSource = when {
        BuildConfig.DEBUG && settings.current().debugGpsPlayback -> playback
        playServicesAvailable() -> FusedSource(context)
        else -> PlatformGpsSource(context)
    }

    suspend fun fallback(): LocationSource = if (BuildConfig.DEBUG &&
        settings.current().debugGpsPlayback
    ) {
        playback
    } else {
        PlatformGpsSource(context)
    }

    private val playback by lazy { PlaybackSource(context, _stallUntil) }

    private fun playServicesAvailable() =
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
}

internal fun Location.toFix() = Fix(
    t = time,
    lat = latitude,
    lon = longitude,
    accuracyM = if (hasAccuracy()) accuracy.toDouble() else NO_ACCURACY,
    altitudeM = if (hasAltitude()) altitude else null,
    speedMps = if (hasSpeed()) speed.toDouble() else null,
    bearing = if (hasBearing()) bearing.toDouble() else null,
)

private const val NO_ACCURACY = 999.0
private const val INTERVAL_MS = 1_000L

private class FusedSource(private val context: Context) : LocationSource {
    override val name = "fused"

    @SuppressLint("MissingPermission") // checked by the service before subscribing
    override fun fixes(): Flow<Fix> = callbackFlow {
        val client = LocationServices.getFusedLocationProviderClient(context)
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, INTERVAL_MS)
            .setMinUpdateIntervalMillis(INTERVAL_MS)
            .setMinUpdateDistanceMeters(0f)
            .setWaitForAccurateLocation(true)
            .build()
        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                result.locations.forEach { trySend(it.toFix()) }
            }
        }
        client.requestLocationUpdates(request, callback, Looper.getMainLooper())
        awaitClose { client.removeLocationUpdates(callback) }
    }
}

private class PlatformGpsSource(private val context: Context) : LocationSource {
    override val name = "platform-gps"

    @SuppressLint("MissingPermission")
    override fun fixes(): Flow<Fix> = callbackFlow {
        val lm = context.getSystemService(LocationManager::class.java)
        val listener = LocationListener { trySend(it.toFix()) }
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, INTERVAL_MS, 0f, listener, Looper.getMainLooper())
        awaitClose { lm.removeUpdates(listener) }
    }
}

/**
 * Debug playback of `assets/gps/playback_5k.gpx` at real time (1 fix/s, timestamps = now). The position keeps
 * advancing during a simulated stall, like a real run whose GPS goes quiet.
 */
private class PlaybackSource(private val context: Context, private val stallUntil: StateFlow<Long>) : LocationSource {
    override val name = "playback"
    private val track by lazy {
        runCatching { Gpx.read(context.assets.open("gps/playback_5k.gpx").bufferedReader().readText()) }.getOrDefault(emptyList())
    }
    private var index = 0

    override fun fixes(): Flow<Fix> = flow {
        while (track.isNotEmpty()) {
            val p = track[index % track.size]
            index++
            val now = System.currentTimeMillis()
            if (now >= stallUntil.value) {
                emit(
                    Fix(
                        t = now,
                        lat = p.lat,
                        lon = p.lon,
                        accuracyM = PLAYBACK_ACCURACY,
                        altitudeM = p.altitudeM,
                        speedMps = PLAYBACK_SPEED
                    )
                )
            }
            delay(INTERVAL_MS)
        }
    }

    companion object {
        private const val PLAYBACK_ACCURACY = 5.0
        private const val PLAYBACK_SPEED = 3.1
    }
}

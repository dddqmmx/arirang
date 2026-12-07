package asia.nana7mi.arirang.selfcheck.checker

import android.Manifest
import android.annotation.SuppressLint
import asia.nana7mi.arirang.diagnostics.Observation
import asia.nana7mi.arirang.diagnostics.ObservationProblems
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import asia.nana7mi.arirang.selfcheck.R
import asia.nana7mi.arirang.selfcheck.model.CheckDefinitions
import asia.nana7mi.arirang.selfcheck.model.CheckResult
import asia.nana7mi.arirang.selfcheck.model.CheckState
import asia.nana7mi.arirang.selfcheck.util.CheckUtils.readableMessage
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class LocationChecker : SnapshotCheck() {
    override val titleRes: Int = R.string.self_check_location_title
    override val navLabelRes: Int = R.string.self_check_nav_location

    @SuppressLint("MissingPermission")
    override suspend fun read(context: Context): CheckResult = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            val denied = CHANNELS.flatMap { channel ->
                FIELDS.map { field -> Observation.problem("location/$channel/$field", ObservationProblems.PERMISSION_DENIED) }
            }
            return@withContext CheckResult(
                CheckState.BLOCKED,
                context.getString(R.string.self_check_permission_needed),
                context.getString(R.string.self_check_location_permission_hint),
                observations = denied
            )
        }

        try {
            val locationManager = context.getSystemService(LocationManager::class.java)
            val fusedLocationClient = LocationServices.getFusedLocationProviderClient(context)
            val values = mutableListOf<String>()

            val locationEnabled = runCatching { locationManager.isLocationEnabled }.getOrDefault(true)
            val nativeMissingProblem = if (!locationEnabled) ObservationProblems.FEATURE_OFF else ObservationProblems.NO_SIGNAL
            val fusedMissingProblem = if (!locationEnabled) ObservationProblems.FEATURE_OFF else ObservationProblems.GMS_UNAVAILABLE

            val nativeCache = runCatching {
                listOf(
                    LocationManager.GPS_PROVIDER,
                    LocationManager.NETWORK_PROVIDER,
                    LocationManager.FUSED_PROVIDER
                ).firstNotNullOfOrNull { provider ->
                    runCatching { locationManager.getLastKnownLocation(provider) }.getOrNull()
                }
            }.getOrNull()
            values.add(formatLocationProbe(context, context.getString(R.string.self_check_location_native_cache), nativeCache))

            val (nativeRealtime, fusedCache, fusedRealtime, fusedUpdates, nativeUpdates) = coroutineScope {
                val nativeRealtimeDeferred = async(Dispatchers.IO) { awaitNativeCurrentLocation(context, locationManager) }
                val fusedCacheDeferred = async(Dispatchers.IO) {
                    runCatching {
                        Tasks.await(fusedLocationClient.lastLocation, 1500L, TimeUnit.MILLISECONDS)
                    }.getOrNull()
                }
                val fusedRealtimeDeferred = async(Dispatchers.IO) {
                    val tokenSource = CancellationTokenSource()
                    try {
                        runCatching {
                            Tasks.await(
                                fusedLocationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, tokenSource.token),
                                2500L,
                                TimeUnit.MILLISECONDS
                            )
                        }.getOrNull()
                    } finally {
                        tokenSource.cancel()
                    }
                }
                val fusedUpdatesDeferred = async(Dispatchers.IO) { awaitFusedLocationUpdates(fusedLocationClient) }
                val nativeUpdatesDeferred = async(Dispatchers.IO) { awaitNativeLocationUpdates(context, locationManager) }
                LocationProbes(
                    nativeRealtime = nativeRealtimeDeferred.await(),
                    fusedCache = fusedCacheDeferred.await(),
                    fusedRealtime = fusedRealtimeDeferred.await(),
                    fusedUpdates = fusedUpdatesDeferred.await(),
                    nativeUpdates = nativeUpdatesDeferred.await()
                )
            }
            values.add(formatLocationProbe(context, context.getString(R.string.self_check_location_native_realtime), nativeRealtime))
            values.add(formatLocationProbe(context, context.getString(R.string.self_check_location_fused_cache), fusedCache))
            values.add(formatLocationProbe(context, context.getString(R.string.self_check_location_fused_realtime), fusedRealtime))
            values.add(formatLocationProbe(context, context.getString(R.string.self_check_location_fused_updates), fusedUpdates))
            values.add(formatLocationProbe(context, context.getString(R.string.self_check_location_native_updates), nativeUpdates))

            val hasLocation = values.any { !it.contains(context.getString(R.string.self_check_location_no_data)) }
            Log.d(CheckDefinitions.PHONE_DIAG_TAG, "Location check: \n" + values.joinToString("\n---\n"))
            CheckResult(
                if (hasLocation) CheckState.VISIBLE else CheckState.BLOCKED,
                if (hasLocation) context.getString(R.string.self_check_status_visible) else context.getString(R.string.self_check_status_not_visible),
                values.joinToString("\n\n"),
                observations = listOf(
                    Triple("nativeCache", nativeCache, nativeMissingProblem),
                    Triple("nativeRealtime", nativeRealtime, nativeMissingProblem),
                    Triple("fusedCache", fusedCache, fusedMissingProblem),
                    Triple("fusedRealtime", fusedRealtime, fusedMissingProblem),
                    Triple("fusedUpdates", fusedUpdates, fusedMissingProblem),
                    Triple("nativeUpdates", nativeUpdates, nativeMissingProblem)
                ).flatMap { (channel, location, missingProblem) ->
                    val prefix = "location/$channel/"
                    listOf(
                        Observation.value(prefix + "latitude", location?.latitude, missingProblem),
                        Observation.value(prefix + "longitude", location?.longitude, missingProblem),
                        Observation.value(prefix + "altitude", location?.altitude, missingProblem),
                        Observation.value(prefix + "accuracy", location?.accuracy, missingProblem),
                        Observation.value(prefix + "speed", location?.speed, missingProblem),
                        Observation.value(prefix + "bearing", location?.bearing, missingProblem)
                    )
                }
            )
        } catch (e: Exception) {
            CheckResult(CheckState.BLOCKED, context.getString(R.string.self_check_status_not_visible), e.readableMessage())
        }
    }

    @SuppressLint("MissingPermission")
    private fun awaitNativeCurrentLocation(context: Context, locationManager: LocationManager): Location? {
        val candidates = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.FUSED_PROVIDER
        ).filter { provider ->
            runCatching { locationManager.isProviderEnabled(provider) }.getOrDefault(false)
        }.ifEmpty { listOf(LocationManager.GPS_PROVIDER) }

        val executor = ContextCompat.getMainExecutor(context)
        for (provider in candidates) {
            val latch = CountDownLatch(1)
            val result = AtomicReference<Location?>(null)
            runCatching {
                locationManager.getCurrentLocation(provider, null, executor) { location ->
                    result.set(location)
                    latch.countDown()
                }
                latch.await(1500L, TimeUnit.MILLISECONDS)
            }
            result.get()?.let { return it }
        }
        return null
    }

    @SuppressLint("MissingPermission")
    private fun awaitNativeLocationUpdates(context: Context, locationManager: LocationManager): Location? {
        val latch = CountDownLatch(1)
        val result = AtomicReference<Location?>(null)
        val executor = ContextCompat.getMainExecutor(context)
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (result.compareAndSet(null, location)) {
                    latch.countDown()
                }
            }
        }
        runCatching {
            val providers = listOf(
                LocationManager.NETWORK_PROVIDER,
                LocationManager.GPS_PROVIDER,
                LocationManager.FUSED_PROVIDER
            ).filter { provider ->
                runCatching { locationManager.isProviderEnabled(provider) }.getOrDefault(false)
            }
            if (providers.isEmpty()) return null

            providers.forEach { provider ->
                runCatching {
                    locationManager.requestLocationUpdates(
                        provider,
                        /* minTimeMs = */ 0L,
                        /* minDistanceM = */ 0f,
                        executor,
                        listener
                    )
                }
            }
            latch.await(LOCATION_UPDATES_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }
        runCatching { locationManager.removeUpdates(listener) }
        return result.get()
    }

    @SuppressLint("MissingPermission")
    private fun awaitFusedLocationUpdates(fusedLocationClient: FusedLocationProviderClient): Location? {
        val latch = CountDownLatch(1)
        val result = AtomicReference<Location?>(null)
        val callback = object : LocationCallback() {
            override fun onLocationResult(locationResult: LocationResult) {
                val location = locationResult.lastLocation ?: return
                if (result.compareAndSet(null, location)) {
                    latch.countDown()
                }
            }
        }
        runCatching {
            val request = LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 0L)
                .setMinUpdateIntervalMillis(0L)
                .setMaxUpdates(1)
                .setDurationMillis(LOCATION_UPDATES_TIMEOUT_MS)
                .build()
            Tasks.await(
                fusedLocationClient.requestLocationUpdates(request, callback, Looper.getMainLooper()),
                1500L,
                TimeUnit.MILLISECONDS
            )
            latch.await(LOCATION_UPDATES_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }
        runCatching { Tasks.await(fusedLocationClient.removeLocationUpdates(callback), 1500L, TimeUnit.MILLISECONDS) }
        return result.get()
    }

    private fun formatLocationProbe(context: Context, label: String, location: Location?): String {
        if (location == null) {
            return "$label\n${context.getString(R.string.self_check_location_no_data)}"
        }
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(location.time))
        return listOf(
            label,
            context.getString(R.string.self_check_location_coordinates, location.latitude, location.longitude),
            context.getString(R.string.self_check_location_accuracy_time, location.accuracy, time),
            "Provider: ${location.provider ?: context.getString(R.string.self_check_unknown_name)}"
        ).joinToString("\n")
    }

    private data class LocationProbes(
        val nativeRealtime: Location?,
        val fusedCache: Location?,
        val fusedRealtime: Location?,
        val fusedUpdates: Location?,
        val nativeUpdates: Location?,
    )

    private companion object {
        private const val LOCATION_UPDATES_TIMEOUT_MS = 5000L
        private val CHANNELS = listOf(
            "nativeCache", "nativeRealtime", "fusedCache",
            "fusedRealtime", "fusedUpdates", "nativeUpdates"
        )
        private val FIELDS = listOf("latitude", "longitude", "altitude", "accuracy", "speed", "bearing")
    }
}

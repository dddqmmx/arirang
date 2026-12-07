package asia.nana7mi.arirang.selfcheck.checker

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import asia.nana7mi.arirang.diagnostics.Observation
import asia.nana7mi.arirang.diagnostics.ObservationProblems
import asia.nana7mi.arirang.selfcheck.R
import asia.nana7mi.arirang.selfcheck.model.CheckResult
import asia.nana7mi.arirang.selfcheck.model.CheckState
import asia.nana7mi.arirang.selfcheck.util.CheckUtils.readableMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

class BluetoothChecker : SnapshotCheck() {
    override val titleRes: Int = R.string.self_check_bluetooth_title
    override val navLabelRes: Int = R.string.self_check_nav_bluetooth

    @SuppressLint("MissingPermission")
    override suspend fun read(context: Context): CheckResult = withContext(Dispatchers.IO) {
        val hasConnect = hasPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
        val hasScan = hasPermission(context, Manifest.permission.BLUETOOTH_SCAN)

        val observations = mutableListOf<Observation>()
        val globalDeviceName = readSetting { Settings.Global.getString(context.contentResolver, "device_name") }
        val globalBluetoothName = readSetting { Settings.Global.getString(context.contentResolver, "bluetooth_name") }
        val secureBluetoothName = readSetting { Settings.Secure.getString(context.contentResolver, "bluetooth_name") }
        observations += Observation.value("bluetooth/settings/deviceName", globalDeviceName)
        observations += Observation.value("bluetooth/settings/globalBluetoothName", globalBluetoothName)
        observations += Observation.value("bluetooth/settings/secureBluetoothName", secureBluetoothName)

        try {
            val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = bluetoothManager?.adapter
            if (adapter == null) {
                observations += Observation.problem("bluetooth/deviceName", ObservationProblems.UNSUPPORTED_HAL)
                observations += Observation.problem("bluetooth/connectedDevices", ObservationProblems.UNSUPPORTED_HAL)
                observations += Observation.problem("bluetooth/scanResults", ObservationProblems.UNSUPPORTED_HAL)
                return@withContext CheckResult(
                    CheckState.BLOCKED,
                    context.getString(R.string.self_check_status_not_supported),
                    context.getString(R.string.self_check_bluetooth_not_supported),
                    observations = observations
                )
            }

            val scanObservation = runBleScan(adapter, hasScan)
            observations += scanObservation

            if (!hasConnect) {
                observations += Observation.problem("bluetooth/deviceName", ObservationProblems.PERMISSION_DENIED)
                observations += Observation.problem("bluetooth/connectedDevices", ObservationProblems.PERMISSION_DENIED)
                return@withContext CheckResult(
                    CheckState.BLOCKED,
                    context.getString(R.string.self_check_permission_needed),
                    context.getString(R.string.self_check_bluetooth_permission_hint),
                    observations = observations
                )
            }

            val rawName = runCatching { adapter.name }.getOrNull()
            val deviceName = rawName ?: context.getString(R.string.self_check_unknown_name)
            val bondedDevices = runCatching { adapter.bondedDevices.orEmpty() }.getOrDefault(emptySet())
            val samples = bondedDevices.take(8).joinToString("\n") { device ->
                val name = device.name ?: context.getString(R.string.self_check_unknown_name)
                "$name\n${device.address}"
            }

            val scanSummary = if (scanObservation.problem.isEmpty()) {
                "BLE scan: ${scanObservation.values.size} device(s)"
            } else {
                "BLE scan: ${scanObservation.problem}"
            }
            val content = listOfNotNull(
                context.getString(R.string.self_check_bluetooth_name, deviceName),
                samples.takeIf { it.isNotBlank() },
                scanSummary
            ).joinToString("\n\n")

            observations += Observation.value("bluetooth/deviceName", rawName)
            observations += Observation(
                "bluetooth/connectedDevices",
                bondedDevices.map {
                    Observation.tuple(it.name.orEmpty(), it.address.lowercase(Locale.ROOT))
                }
            )

            CheckResult(
                CheckState.VISIBLE,
                context.resources.getQuantityString(R.plurals.self_check_bluetooth_status, bondedDevices.size, bondedDevices.size),
                content.ifBlank { context.getString(R.string.self_check_bluetooth_hidden) },
                observations = observations
            )
        } catch (e: Exception) {
            CheckResult(
                CheckState.BLOCKED,
                context.getString(R.string.self_check_status_not_visible),
                e.readableMessage(),
                observations = observations
            )
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun runBleScan(adapter: BluetoothAdapter, hasScan: Boolean): Observation {
        if (!hasScan) {
            return Observation.problem("bluetooth/scanResults", ObservationProblems.PERMISSION_DENIED)
        }
        val enabled = runCatching { adapter.isEnabled }.getOrDefault(false)
        if (!enabled) {
            return Observation.problem("bluetooth/scanResults", ObservationProblems.FEATURE_OFF)
        }
        val scanner = runCatching { adapter.bluetoothLeScanner }.getOrNull()
            ?: return Observation.problem("bluetooth/scanResults", ObservationProblems.FEATURE_OFF)

        val discovered = Collections.synchronizedSet(LinkedHashSet<String>())
        val scanFailure = AtomicInteger(0)
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                recordScanResult(discovered, result)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { recordScanResult(discovered, it) }
            }

            override fun onScanFailed(errorCode: Int) {
                scanFailure.compareAndSet(0, errorCode)
            }
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        return try {
            scanner.startScan(null, settings, callback)
            delay(BLE_SCAN_DURATION_MS)
            val failure = scanFailure.get()
            if (failure != 0) {
                Observation.problem("bluetooth/scanResults", ObservationProblems.UNAVAILABLE)
            } else {
                Observation("bluetooth/scanResults", synchronized(discovered) { discovered.toList() })
            }
        } catch (_: SecurityException) {
            Observation.problem("bluetooth/scanResults", ObservationProblems.PERMISSION_DENIED)
        } catch (_: Exception) {
            Observation.problem("bluetooth/scanResults", ObservationProblems.UNAVAILABLE)
        } finally {
            runCatching { scanner.stopScan(callback) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun recordScanResult(target: MutableSet<String>, result: ScanResult) {
        val address = runCatching { result.device?.address }.getOrNull()?.trim().orEmpty()
        if (address.isEmpty()) return
        val name = runCatching { result.scanRecord?.deviceName }.getOrNull()
            ?: runCatching { result.device?.name }.getOrNull()
            ?: ""
        target.add(Observation.tuple(name, address.lowercase(Locale.ROOT)))
    }

    private fun readSetting(reader: () -> String?): String? =
        runCatching(reader).getOrNull()?.takeUnless { it.isBlank() }

    private fun hasPermission(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        private const val BLE_SCAN_DURATION_MS = 2000L
    }
}

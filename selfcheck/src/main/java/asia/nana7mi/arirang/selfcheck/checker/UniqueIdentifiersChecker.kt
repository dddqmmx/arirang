package asia.nana7mi.arirang.selfcheck.checker

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaDrm
import android.media.UnsupportedSchemeException
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import asia.nana7mi.arirang.diagnostics.Observation
import asia.nana7mi.arirang.diagnostics.ObservationProblems
import asia.nana7mi.arirang.selfcheck.R
import asia.nana7mi.arirang.selfcheck.model.CheckDefinitions
import asia.nana7mi.arirang.selfcheck.model.CheckResult
import asia.nana7mi.arirang.selfcheck.model.CheckState
import asia.nana7mi.arirang.selfcheck.util.CheckUtils.maskMiddle
import com.google.android.gms.ads.identifier.AdvertisingIdClient
import com.google.android.gms.appset.AppSet
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.TimeUnit

class UniqueIdentifiersChecker : SnapshotCheck() {
    override val titleRes: Int = R.string.self_check_unique_title
    override val navLabelRes: Int = R.string.self_check_nav_unique

    @SuppressLint("HardwareIds", "MissingPermission")
    override suspend fun read(context: Context): CheckResult = withContext(Dispatchers.IO) {
        val values = mutableListOf<String>()
        val notes = mutableListOf<String>()
        val observations = mutableListOf<Observation>()

        val androidId = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull()?.takeUnless { it.isBlank() }
        observations += Observation.value("unique_identifier/androidId", androidId)
        androidId?.let { values.add("Android ID: ${it.maskMiddle()}") }

        val gaid = readAdvertisingId(context)
        observations += Observation.value("unique_identifier/gaid", gaid, ObservationProblems.GMS_UNAVAILABLE)
        gaid?.let { values.add("GAID: ${it.maskMiddle()}") }

        val appSetId = readAppSetId(context)
        observations += Observation.value("unique_identifier/appSetId", appSetId, ObservationProblems.GMS_UNAVAILABLE)
        appSetId?.let { values.add("App Set ID: ${it.maskMiddle()}") }

        val widevineObservation = readWidevineObservation()
        observations += widevineObservation
        widevineObservation.values.firstOrNull()?.let { values.add("Widevine DRM ID: ${it.maskMiddle()}") }

        val serialObservation = readSerialObservation()
        observations += serialObservation
        serialObservation.values.firstOrNull()?.let { values.add("Serial: ${it.maskMiddle()}") }

        Build.SERIAL
            .takeUnless { it.isBlank() || it == Build.UNKNOWN }
            ?.let { values.add("Build.SERIAL: ${it.maskMiddle()}") }

        Build.FINGERPRINT
            .takeUnless { it.isBlank() || it == Build.UNKNOWN }
            ?.let { values.add("Build fingerprint: $it") }

        readPhoneUniqueIdentifiers(context, values, notes, observations)
        readNetworkUniqueIdentifiers(context, values)

        val content = (values + notes).filter { it.isNotBlank() }
        CheckResult(
            if (values.isEmpty()) CheckState.BLOCKED else CheckState.VISIBLE,
            if (values.isEmpty()) context.getString(R.string.self_check_status_not_visible) else context.getString(R.string.self_check_status_visible),
            if (content.isEmpty()) context.getString(R.string.self_check_unique_hidden) else content.joinToString("\n"),
            observations = observations
        )
    }

    private fun readAdvertisingId(context: Context): String? {
        return runCatching {
            AdvertisingIdClient.getAdvertisingIdInfo(context).id
        }.onFailure {
            Log.e(CheckDefinitions.PHONE_DIAG_TAG, "readAdvertisingId failed", it)
        }.getOrNull()?.takeUnless { it.isBlank() }
    }

    private fun readAppSetId(context: Context): String? {
        return runCatching {
            val client = AppSet.getClient(context.applicationContext)
            Tasks.await(client.appSetIdInfo, 2500L, TimeUnit.MILLISECONDS).id
        }.onFailure {
            Log.e(CheckDefinitions.PHONE_DIAG_TAG, "readAppSetId failed", it)
        }.getOrNull()?.takeUnless { it.isBlank() }
    }

    private fun readWidevineObservation(): Observation {
        val widevineUuid = UUID(-0x121074568629b532L, -0x5c37d8232ae2de13L)
        val supported = runCatching { MediaDrm.isCryptoSchemeSupported(widevineUuid) }.getOrDefault(false)
        if (!supported) {
            return Observation.problem("unique_identifier/widevineDrmId", ObservationProblems.UNSUPPORTED_HAL)
        }
        return try {
            val id = MediaDrm(widevineUuid).use { mediaDrm ->
                mediaDrm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID)
                    .joinToString("") { "%02x".format(it) }
                    .takeUnless { it.isBlank() }
            }
            Observation.value("unique_identifier/widevineDrmId", id)
        } catch (_: UnsupportedSchemeException) {
            Observation.problem("unique_identifier/widevineDrmId", ObservationProblems.UNSUPPORTED_HAL)
        } catch (_: Throwable) {
            Observation.problem("unique_identifier/widevineDrmId", ObservationProblems.UNAVAILABLE)
        }
    }

    @SuppressLint("HardwareIds", "MissingPermission")
    private fun readSerialObservation(): Observation {
        return try {
            val raw = Build.getSerial()
            when {
                raw == Build.UNKNOWN ->
                    Observation.problem("unique_identifier/serial", ObservationProblems.PLATFORM_RESTRICTED)
                raw.isNullOrBlank() ->
                    Observation.problem("unique_identifier/serial", ObservationProblems.UNAVAILABLE)
                else -> Observation.value("unique_identifier/serial", raw)
            }
        } catch (_: SecurityException) {
            Observation.problem("unique_identifier/serial", ObservationProblems.PLATFORM_RESTRICTED)
        } catch (_: Throwable) {
            Observation.problem("unique_identifier/serial", ObservationProblems.UNAVAILABLE)
        }
    }

    private fun hasPermission(context: Context, permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("HardwareIds", "MissingPermission")
    private fun readPhoneUniqueIdentifiers(
        context: Context,
        values: MutableList<String>,
        notes: MutableList<String>,
        observations: MutableList<Observation>
    ) {
        val hasReadPhoneState = hasPermission(context, Manifest.permission.READ_PHONE_STATE)
        if (!hasReadPhoneState) {
            notes.add(context.getString(R.string.self_check_phone_permission_hint))
        }

        val telephonyManager = context.getSystemService(TelephonyManager::class.java)
        if (telephonyManager == null) {
            observations += Observation.value("unique_identifier/phoneCount", 0)
            repeat(2) { slot ->
                observations += Observation.problem("unique_identifier/imeiBySlot/$slot", ObservationProblems.SLOT_ABSENT)
                observations += Observation.problem("unique_identifier/tacBySlot/$slot", ObservationProblems.SLOT_ABSENT)
            }
            return
        }

        if (hasReadPhoneState) {
            runCatching { telephonyManager.imei }
                .getOrNull()
                ?.takeUnless { it.isBlank() }
                ?.let { values.add("IMEI default: ${it.maskMiddle()}") }

            runCatching { telephonyManager.meid }
                .getOrNull()
                ?.takeUnless { it.isBlank() }
                ?.let { values.add("MEID default: ${it.maskMiddle()}") }

            @Suppress("DEPRECATION")
            runCatching { telephonyManager.deviceId }
                .getOrNull()
                ?.takeUnless { it.isBlank() }
                ?.let { values.add("Device ID default: ${it.maskMiddle()}") }

            runCatching { telephonyManager.subscriberId }
                .getOrNull()
                ?.takeUnless { it.isBlank() }
                ?.let { values.add("IMSI / Subscriber ID: ${it.maskMiddle()}") }

            runCatching { telephonyManager.simSerialNumber }
                .getOrNull()
                ?.takeUnless { it.isBlank() }
                ?.let { values.add("SIM serial: ${it.maskMiddle()}") }
        }

        val phoneCount = runCatching { telephonyManager.activeModemCount }.getOrNull()?.coerceIn(0, 4)
        phoneCount?.let { observations += Observation.value("unique_identifier/phoneCount", it) }
        val probeSlots = maxOf(phoneCount ?: 2, 2).coerceAtMost(4)
        repeat(probeSlots) { slot ->
            if (phoneCount != null && slot >= phoneCount) {
                observations += Observation.problem("unique_identifier/imeiBySlot/$slot", ObservationProblems.SLOT_ABSENT)
                observations += Observation.problem("unique_identifier/tacBySlot/$slot", ObservationProblems.SLOT_ABSENT)
                return@repeat
            }

            val imeiObservation = try {
                val imei = telephonyManager.getImei(slot)?.takeUnless { it.isBlank() }
                Observation.value("unique_identifier/imeiBySlot/$slot", imei)
            } catch (_: SecurityException) {
                Observation.problem("unique_identifier/imeiBySlot/$slot", ObservationProblems.PLATFORM_RESTRICTED)
            } catch (_: Throwable) {
                Observation.problem("unique_identifier/imeiBySlot/$slot", ObservationProblems.UNAVAILABLE)
            }
            observations += imeiObservation
            imeiObservation.values.firstOrNull()?.let { values.add("IMEI slot $slot: ${it.maskMiddle()}") }

            if (hasReadPhoneState) {
                runCatching { telephonyManager.getMeid(slot) }
                    .getOrNull()
                    ?.takeUnless { it.isBlank() }
                    ?.let { values.add("MEID slot $slot: ${it.maskMiddle()}") }
            }

            val tacObservation = try {
                val tac = telephonyManager.getTypeAllocationCode(slot)?.takeUnless { it.isBlank() }
                Observation.value("unique_identifier/tacBySlot/$slot", tac)
            } catch (_: SecurityException) {
                val problem = if (hasReadPhoneState) {
                    ObservationProblems.PLATFORM_RESTRICTED
                } else {
                    ObservationProblems.PERMISSION_DENIED
                }
                Observation.problem("unique_identifier/tacBySlot/$slot", problem)
            } catch (_: Throwable) {
                Observation.problem("unique_identifier/tacBySlot/$slot", ObservationProblems.UNAVAILABLE)
            }
            observations += tacObservation
            tacObservation.values.firstOrNull()?.let { values.add("Type allocation code slot $slot: ${it.maskMiddle()}") }
        }

        if (hasReadPhoneState) {
            val subscriptionManager = context.getSystemService(SubscriptionManager::class.java)
            runCatching { subscriptionManager?.activeSubscriptionInfoList.orEmpty() }
                .getOrDefault(emptyList())
                .take(4)
                .forEach { subscription ->
                    subscription.iccId
                        ?.takeUnless { it.isBlank() }
                        ?.let { values.add("ICCID slot ${subscription.simSlotIndex}: ${it.maskMiddle()}") }
                }
        }
    }

    @SuppressLint("HardwareIds", "MissingPermission")
    private fun readNetworkUniqueIdentifiers(context: Context, values: MutableList<String>) {
        if (hasPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)) {
            runCatching {
                val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                wifiManager.connectionInfo
            }.getOrNull()?.let { addWifiIdentifiers(values, "WifiManager.connectionInfo", it) }

            runCatching {
                val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
                val network = connectivityManager?.activeNetwork ?: return@runCatching null
                val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return@runCatching null
                if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return@runCatching null
                capabilities.transportInfo as? WifiInfo
            }.getOrNull()?.let { addWifiIdentifiers(values, "ConnectivityManager.transportInfo", it) }
        }

        runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .mapNotNull { item ->
                    val mac = item.hardwareAddress?.joinToString(":") { "%02x".format(it) }
                    mac?.takeUnless { it.isBlank() || it == REDACTED_MAC }
                        ?.let { "${item.name} MAC: $it" }
                }
                .take(6)
        }.getOrDefault(emptyList()).forEach(values::add)

        if (hasPermission(context, Manifest.permission.BLUETOOTH_CONNECT)) {
            runCatching {
                val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
                bluetoothManager.adapter?.address
            }.getOrNull()
                ?.takeUnless { it.isBlank() || it == REDACTED_MAC }
                ?.let { values.add("Bluetooth MAC: $it") }
        }
    }

    @SuppressLint("HardwareIds")
    private fun addWifiIdentifiers(values: MutableList<String>, source: String, wifiInfo: WifiInfo) {
        @Suppress("DEPRECATION")
        wifiInfo.macAddress
            ?.takeUnless { it.isBlank() || it.equals(REDACTED_MAC, ignoreCase = true) }
            ?.let { values.add("Wi-Fi MAC ($source): $it") }
        wifiInfo.bssid
            ?.takeUnless { it.isBlank() || it.equals(REDACTED_MAC, ignoreCase = true) }
            ?.let { values.add("Wi-Fi BSSID ($source): $it") }
    }

    private companion object {
        private const val REDACTED_MAC = "02:00:00:00:00:00"
    }
}

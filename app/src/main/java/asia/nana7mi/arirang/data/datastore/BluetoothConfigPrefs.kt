package asia.nana7mi.arirang.data.datastore

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import asia.nana7mi.arirang.data.datastore.schema.BluetoothConfigSchema
import asia.nana7mi.arirang.data.datastore.schema.BluetoothDeviceSchema
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import java.util.Date

object BluetoothConfigPrefs {
    const val PREFS_NAME = "bluetooth_config_prefs"

    const val KEY_ENABLED = "enabled"
    const val KEY_LAST_MODIFIED = "last_modified"
    const val KEY_DEVICE_NAME = "device_name"
    const val KEY_UNCHANGED_CONNECTED_DEVICES = "unchanged_connected_devices"
    const val KEY_CONNECTED_DEVICES = "connected_devices"
    const val KEY_HIDE_CONNECTED_DEVICES = "hide_connected_devices"
    const val KEY_UNCHANGED_SCAN_RESULTS = "unchanged_scan_results"
    const val KEY_HIDE_SCAN_RESULTS = "hide_scan_results"
    const val KEY_SCAN_RESULTS = "scan_results"

    const val DEFAULT_DEVICE_NAME = "Arirang-BT"
    const val DEFAULT_DEVICE_ADDRESS = "02:00:00:AA:BB:CC"

    private val gson = Gson()

    data class Device(
        @SerializedName("name") val name: String = DEFAULT_DEVICE_NAME,
        @SerializedName("address") val address: String = DEFAULT_DEVICE_ADDRESS
    )

    data class Config(
        val enabled: Boolean = false,
        val deviceName: String = "Arirang",
        val unchangedConnectedDevices: Boolean = false,
        val connectedDevices: List<Device> = listOf(Device()),
        val hideConnectedDevices: Boolean = false,
        val unchangedScanResults: Boolean = false,
        val hideScanResults: Boolean = false,
        val scanResults: List<Device> = listOf(Device(name = "Nearby-BT", address = "02:00:00:DD:EE:FF"))
    )

    fun loadConfig(context: Context): Config {
        val prefs = prefs(context)
        val connectedDevices = parseDevices(prefs.getString(KEY_CONNECTED_DEVICES, null))
        val scanResults = parseDevices(prefs.getString(KEY_SCAN_RESULTS, null))
        return Config(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            deviceName = prefs.getString(KEY_DEVICE_NAME, "Arirang") ?: "Arirang",
            unchangedConnectedDevices = prefs.getBoolean(KEY_UNCHANGED_CONNECTED_DEVICES, false),
            connectedDevices = connectedDevices,
            hideConnectedDevices = prefs.getBoolean(KEY_HIDE_CONNECTED_DEVICES, false),
            unchangedScanResults = prefs.getBoolean(KEY_UNCHANGED_SCAN_RESULTS, false),
            hideScanResults = prefs.getBoolean(KEY_HIDE_SCAN_RESULTS, false),
            scanResults = scanResults
        )
    }

    fun saveConfig(context: Context, config: Config) {
        prefs(context).edit(commit = true) {
            putBoolean(KEY_ENABLED, config.enabled)
            putLong(KEY_LAST_MODIFIED, Date().time)
            putString(KEY_DEVICE_NAME, config.deviceName)
            putBoolean(KEY_UNCHANGED_CONNECTED_DEVICES, config.unchangedConnectedDevices)
            putString(KEY_CONNECTED_DEVICES, gson.toJson(config.connectedDevices))
            putBoolean(KEY_HIDE_CONNECTED_DEVICES, config.hideConnectedDevices)
            putBoolean(KEY_UNCHANGED_SCAN_RESULTS, config.unchangedScanResults)
            putBoolean(KEY_HIDE_SCAN_RESULTS, config.hideScanResults)
            putString(KEY_SCAN_RESULTS, gson.toJson(config.scanResults))
        }
        SubmoduleConfigFiles.write(context)
    }

    fun importSchema(context: Context, schema: BluetoothConfigSchema) {
        fun importDevices(devices: List<BluetoothDeviceSchema>): List<Device> =
            devices.take(MAX_DEVICES).mapNotNull { device ->
                val address = device.address.normalizedMacOrNull() ?: return@mapNotNull null
                Device(name = device.name.trim().take(MAX_DEVICE_NAME_LENGTH), address = address)
            }

        saveConfig(
            context,
            Config(
                enabled = schema.enabled,
                deviceName = schema.deviceName.trim().take(MAX_DEVICE_NAME_LENGTH),
                unchangedConnectedDevices = schema.unchangedConnectedDevices,
                connectedDevices = importDevices(schema.connectedDevices),
                hideConnectedDevices = schema.hideConnectedDevices,
                unchangedScanResults = schema.unchangedScanResults,
                hideScanResults = schema.hideScanResults,
                scanResults = importDevices(schema.scanResults)
            )
        )
    }

    fun lastModified(context: Context): Long {
        return prefs(context).getLong(KEY_LAST_MODIFIED, 0L)
    }

    fun buildHookSnapshot(context: Context): String {
        val config = loadConfig(context)
        return BluetoothConfigSchema(
            enabled = config.enabled,
            deviceName = config.deviceName,
            unchangedConnectedDevices = config.unchangedConnectedDevices,
            connectedDevices = config.connectedDevices.map { d ->
                BluetoothDeviceSchema(name = d.name, address = d.address)
            },
            hideConnectedDevices = config.hideConnectedDevices,
            unchangedScanResults = config.unchangedScanResults,
            hideScanResults = config.hideScanResults,
            scanResults = config.scanResults.map { d ->
                BluetoothDeviceSchema(name = d.name, address = d.address)
            },
            lastModified = lastModified(context)
        ).toJson()
    }

    fun defaultDevice(index: Int = 0, isNearby: Boolean = false): Device {
        val namePrefix = if (isNearby) "Nearby-BT" else "Arirang-BT"
        if (index == 0) return Device(name = namePrefix)
        val suffix = index.coerceIn(1, 99)
        return Device(
            name = "$namePrefix-$suffix",
            address = "02:00:00:%02x:%02x:%02x".format(if (isNearby) 0xDD else 0xAA, 0xBB, suffix)
        )
    }

    private fun parseDevices(json: String?): List<Device> {
        if (json.isNullOrBlank()) return emptyList()
        val type = object : TypeToken<List<Device>>() {}.type
        return runCatching { gson.fromJson<List<Device>>(json, type) }
            .getOrNull()
            ?.filterNotNull()
            ?.filter { (it.name as String?).isNullOrBlank().not() || (it.address as String?).isNullOrBlank().not() }
            .orEmpty()
    }

    private fun String.normalizedMacOrNull(): String? {
        val normalized = trim().uppercase()
        return normalized.takeIf { MAC_ADDRESS.matches(it) }
    }

    private const val MAX_DEVICE_NAME_LENGTH = 248
    private const val MAX_DEVICES = 256
    private val MAC_ADDRESS = Regex("^(?:[0-9A-F]{2}:){5}[0-9A-F]{2}$")

    private fun prefs(context: Context): SharedPreferences = try {
        @Suppress("DEPRECATION")
        context.getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE)
    } catch (_: SecurityException) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
}

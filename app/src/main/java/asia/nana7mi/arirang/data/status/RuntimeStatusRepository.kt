package asia.nana7mi.arirang.data.status

import android.content.Context
import android.util.Log
import asia.nana7mi.arirang.data.config.ConfigIds
import asia.nana7mi.arirang.data.datastore.BluetoothConfigPrefs
import asia.nana7mi.arirang.data.datastore.ClipboardPromptPrefs
import asia.nana7mi.arirang.data.datastore.DeviceInfoPrefs
import asia.nana7mi.arirang.data.datastore.LocationConfigPrefs
import asia.nana7mi.arirang.data.datastore.PackageVisibilityPrefs
import asia.nana7mi.arirang.data.datastore.SensorConfigPrefs
import asia.nana7mi.arirang.data.datastore.SimConfigPrefs
import asia.nana7mi.arirang.data.datastore.SubmoduleConfigFiles
import asia.nana7mi.arirang.data.datastore.SystemSettingPrefs
import asia.nana7mi.arirang.data.datastore.UniqueIdentifierPrefs
import asia.nana7mi.arirang.data.datastore.VpnStatusPrefs
import asia.nana7mi.arirang.data.datastore.WifiConfigPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Reads every producer's status document and rolls them up for the UI.
 *
 * The repository is a process-wide singleton because the documents describe the
 * device, not a screen: the home card and the status page must not each keep
 * their own copy that can disagree. Reads happen on [Dispatchers.IO]; the only
 * exposed state is an immutable snapshot.
 */
object RuntimeStatusRepository {

    private const val TAG = "RuntimeStatus"

    private val _snapshot = MutableStateFlow<RuntimeStatusSnapshot?>(null)
    val snapshot: StateFlow<RuntimeStatusSnapshot?> = _snapshot.asStateFlow()

    /** Documents that failed to decode, kept so the page can say "unreadable". */
    private val _unreadable = MutableStateFlow<List<String>>(emptyList())
    val unreadable: StateFlow<List<String>> = _unreadable.asStateFlow()

    @Volatile
    private var currentBootId: String? = null

    @Volatile
    private var lastWrittenDocumentVersion: Long = 0L

    /** Re-reads the status directory. Safe to call from any thread. */
    suspend fun refresh(context: Context) {
        val snapshot = withContext(Dispatchers.IO) { read(context.applicationContext) }
        _snapshot.value = snapshot
    }

    /** Drops cached state, e.g. after the user asks for a manual refresh. */
    fun invalidate() {
        _snapshot.value = null
    }

    private suspend fun read(context: Context): RuntimeStatusSnapshot {
        StatusPaths.pruneStale(context)
        val reports = mutableListOf<ProducerReport>()
        val unreadable = mutableListOf<String>()
        for (file in StatusPaths.allFiles(context)) {
            val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
            if (text == null) {
                unreadable += file.name
                continue
            }
            val report = RuntimeStatusDocument.decode(text)
            if (report == null) {
                unreadable += file.name
                continue
            }
            reports += report
        }
        _unreadable.value = unreadable

        val bootId = reports.firstOrNull { it.bootFromKernel }?.bootId
            ?: reports.firstOrNull()?.bootId
            ?: ""
        currentBootId = bootId

        // A document from a different boot describes a process that no longer
        // exists. Keeping it would let the page show "ok" for a hook that has
        // not been reinstalled since the reboot.
        // Rows are per feature, not per producer, so every accepted document
        // contributes: the shell's `core/config_load` lands under "core", which
        // has no row, while its `device_info` and `unique_identifier` components
        // roll up with the native ones. Filtering producers here would throw
        // away exactly the cross-layer evidence this page is for.
        val sameBoot = if (bootId.isEmpty()) {
            reports
        } else {
            reports.filter { report -> report.bootId == bootId }
        }

        lastWrittenDocumentVersion = runCatching { writtenDocumentVersion(context) }
            .onFailure { Log.w(TAG, "cannot read config.json version", it) }
            .getOrDefault(0L)

        val enabled = enabledFeatures(context)
        val rollup = RuntimeStatusRollup.rollup(
            reports = sameBoot,
            disabledFeatures = RuntimeStatusRollup.disabledFeatures(enabled)
        )
        return rollup.copy(
            configStaleProducers = RuntimeStatusRollup.staleProducers(
                sameBoot,
                lastWrittenDocumentVersion
            )
        )
    }

    /**
     * The `version` field the app stamped into config.json.
     *
     * This is what lets the page answer "is a producer still serving the
     * snapshot from before my last save": the document carries the same field
     * as the producer read it.
     */
    fun writtenDocumentVersion(context: Context): Long {
        val file = SubmoduleConfigFiles.configFile(context)
        if (!file.isFile) return 0L
        return JSONObject(file.readText(Charsets.UTF_8)).optLong("version", 0L)
    }

    /**
     * Whether each feature is switched on in the user's configuration.
     *
     * Read through the same `*Prefs` the UI edits, so a disabled feature is
     * reported as disabled rather than as a failed install.
     */
    suspend fun enabledFeatures(context: Context): Map<String, Boolean> = buildMap {
        put(ConfigIds.CLIPBOARD, ClipboardPromptPrefs.isFeatureEnabled(context))
        put(ConfigIds.PACKAGE_LIST, PackageVisibilityPrefs.loadConfig(context).enabled)
        put(ConfigIds.SENSOR, SensorConfigPrefs.loadConfig(context).enabled)
        put(ConfigIds.BLUETOOTH, BluetoothConfigPrefs.loadConfig(context).enabled)
        put(ConfigIds.WIFI, WifiConfigPrefs.loadConfig(context).enabled)
        put(ConfigIds.SIM, SimConfigPrefs.loadConfig(context).enabled)
        put(ConfigIds.LOCATION, LocationConfigPrefs.loadConfig(context).enabled)
        put(ConfigIds.DEVICE_INFO, DeviceInfoPrefs.loadConfig(context).enabled)
        put(ConfigIds.UNIQUE_IDENTIFIER, UniqueIdentifierPrefs.loadConfig(context).enabled)
        put(ConfigIds.VPN_STATUS, VpnStatusPrefs.loadConfig(context).enabled)
        put(ConfigIds.SYSTEM_SETTING, SystemSettingPrefs.loadConfig(context).enabled)
    }

    /** The boot id the last read settled on, empty when no producer reported. */
    fun lastBootId(): String = currentBootId.orEmpty()
}

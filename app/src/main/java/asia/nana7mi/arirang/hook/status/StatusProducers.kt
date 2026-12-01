package asia.nana7mi.arirang.hook.status

import android.os.Process
import asia.nana7mi.arirang.data.config.ConfigIds
import asia.nana7mi.arirang.data.status.FeatureIds
import asia.nana7mi.arirang.data.status.StatusProducers as Producers
import asia.nana7mi.arirang.hook.activation.XposedActivation
import asia.nana7mi.arirang.hook.api.HookModule
import asia.nana7mi.arirang.hook.bluetooth.FuckBluetooth
import asia.nana7mi.arirang.hook.clipboard.FuckClipboard
import asia.nana7mi.arirang.hook.gms.FuckGms
import asia.nana7mi.arirang.hook.location.FuckLocation
import asia.nana7mi.arirang.hook.network.FuckVpnStatus
import asia.nana7mi.arirang.hook.packagelist.FuckPackageList
import asia.nana7mi.arirang.hook.process.FuckProcess
import asia.nana7mi.arirang.hook.settings.FuckSettingsProvider
import asia.nana7mi.arirang.hook.sim.FuckSim
import asia.nana7mi.arirang.hook.systemserver.SystemServerHook
import asia.nana7mi.arirang.hook.systemsetting.FuckAppLocale
import asia.nana7mi.arirang.hook.wifi.FuckWifi

/**
 * Maps a hook module to the feature and component it reports under.
 *
 * Kept in one place so adding a module is one entry here plus one entry in the
 * registry, and a unit test can insist the two stay in step. A module with no
 * mapping is still installed; it just does not contribute a status row.
 */
object StatusProducers {

    private data class Mapping(val feature: String, val component: String)

    private val byModule: Map<Class<out HookModule>, Mapping> = mapOf(
        SystemServerHook::class.java to Mapping("core", "runtime_config"),
        FuckClipboard::class.java to Mapping(ConfigIds.CLIPBOARD, "access_hooks"),
        FuckSim::class.java to Mapping(ConfigIds.SIM, "telephony_hooks"),
        FuckWifi::class.java to Mapping(ConfigIds.WIFI, "service_hooks"),
        FuckBluetooth::class.java to Mapping(ConfigIds.BLUETOOTH, "manager_hooks"),
        FuckLocation::class.java to Mapping(ConfigIds.LOCATION, "provider_hooks"),
        FuckSettingsProvider::class.java to Mapping(ConfigIds.UNIQUE_IDENTIFIER, "settings_hooks"),
        FuckGms::class.java to Mapping(ConfigIds.UNIQUE_IDENTIFIER, "gms_hooks"),
        FuckProcess::class.java to Mapping(FeatureIds.CORE, "runtime_config"),
        FuckPackageList::class.java to Mapping(ConfigIds.PACKAGE_LIST, "visibility_hooks"),
        FuckVpnStatus::class.java to Mapping(ConfigIds.VPN_STATUS, "network_hooks"),
        FuckAppLocale::class.java to Mapping(ConfigIds.SYSTEM_SETTING, "locale"),
        // Not a user-visible feature: this one proves the framework injected the
        // module into the manager app's own process, which is the signal the
        // home card uses for "activated".
        XposedActivation::class.java to Mapping("core", "activation")
    )

    fun featureFor(module: HookModule): String? = byModule[module.javaClass]?.feature

    fun componentFor(module: HookModule): String? = byModule[module.javaClass]?.component

    fun hasMapping(module: HookModule): Boolean = byModule.containsKey(module.javaClass)

    /** Every module the mapping knows about, for the completeness test. */
    fun mappedModules(): Set<Class<out HookModule>> = byModule.keys

    /**
     * The producer a package's process reports as.
     *
     * Only processes that already hold a Binder connection to the manager app
     * report: system_server, phone, bluetooth, and the primary GMS process.
     * Everything else (including GMS helper sub-processes and standalone Wi-Fi)
     * is omitted so reporting never introduces a new bind or clobbers the
     * primary process's snapshot.
     */
    fun producerFor(
        packageName: String,
        processName: String,
        currentUid: Int = runCatching { Process.myUid() }.getOrDefault(-1)
    ): String? {
        // system_server loads third-party/APEX packages via createPackageContext(), which
        // fires onPackageReady with that package's manifest processName while still running
        // inside system_server (uid 1000). Never let system_server report under another
        // process's producer name and overwrite its status document.
        if (currentUid == Process.SYSTEM_UID) {
            return when (packageName) {
                "com.google.android.gms",
                "com.android.bluetooth",
                "com.google.android.bluetooth",
                "com.android.phone" -> null
                else -> Producers.SYSTEM_SERVER
            }
        }
        return when {
            packageName == asia.nana7mi.arirang.BuildConfig.APPLICATION_ID -> Producers.APP
            packageName == "android" || processName == "system_server" || processName == "system" ->
                Producers.SYSTEM_SERVER
            packageName == "com.android.phone" || processName == "com.android.phone" -> Producers.PHONE
            packageName == "com.android.bluetooth" ||
                packageName == "com.google.android.bluetooth" ||
                processName == "com.android.bluetooth" -> Producers.BLUETOOTH
            packageName == "com.google.android.gms" && processName == "com.google.android.gms" -> Producers.GMS
            else -> null
        }
    }

    /** Whether this process reports over Binder at all. */
    fun reportsOverBinder(packageName: String, processName: String): Boolean =
        producerFor(packageName, processName) != null
}

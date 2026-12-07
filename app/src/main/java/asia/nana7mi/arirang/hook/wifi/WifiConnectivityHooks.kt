package asia.nana7mi.arirang.hook.wifi

import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.net.wifi.WifiInfo
import android.os.Process
import asia.nana7mi.arirang.hook.caller.Callers
import asia.nana7mi.arirang.hook.target.Targets
import asia.nana7mi.arirang.hook.xposed.HookBridge
import asia.nana7mi.arirang.hook.xposed.HookLog
import asia.nana7mi.arirang.hook.xposed.afterHookedMethod
import asia.nana7mi.arirang.hook.xposed.beforeHookedMethod
import asia.nana7mi.arirang.hook.xposed.HookCallback
import asia.nana7mi.arirang.hook.xposed.MethodHookParam
import java.util.Collections
import java.util.WeakHashMap

/**
 * Closes SSID/BSSID leaks that bypass [WifiServiceImpl.getConnectionInfo].
 *
 * Apps commonly read:
 * - [android.net.NetworkCapabilities.getTransportInfo] as [WifiInfo] (both sync and via
 *   `ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO)` on Android 12+)
 * - deprecated [NetworkInfo.getExtraInfo] (SSID)
 *
 * Both values are produced in system/wifi processes and parceled to the app, so
 * hooks stay system-level and rewrite identity on the write/set and per-caller
 * capability dispatch paths rather than injecting into third-party processes.
 */
internal class WifiConnectivityHooks {
    private val hookedClasses =
        Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<Class<*>, Boolean>()))

    fun hookConnectivitySurfaces(classLoader: ClassLoader) {
        hookNetworkCapabilities(classLoader)
        hookNetworkInfo(classLoader)
        hookWifiInfoWriteToParcel(classLoader)
        hookWifiNetworkAgentSpecifier(classLoader)
        hookConnectivityCapabilityDispatch(classLoader)
    }

    /**
     * Covers Android 12+ `NetworkCallback(FLAG_INCLUDE_LOCATION_INFO)` deliveries.
     *
     * `ConnectivityService` dispatches `NetworkCapabilities` on its own thread, where
     * `Binder.getCallingUid()` reports `SYSTEM_UID`, so the `WifiInfo.writeToParcel` hook
     * skips it as a platform caller. Hooking the per-caller sanitization method gives us the
     * destined app's UID in `args[3]` and a fresh per-caller `NetworkCapabilities` copy whose
     * unredacted `mTransportInfo` (`WifiInfo`) can be rewritten safely without mutating the
     * platform's internal network state.
     */
    private fun hookConnectivityCapabilityDispatch(classLoader: ClassLoader) {
        if (Process.myUid() != Process.SYSTEM_UID) return
        Targets.onServiceClassPublished(CONNECTIVITY_SERVICE_NAME) { binder ->
            hookCapabilityDispatchClass(binder.javaClass)
        }
        CONNECTIVITY_SERVICE_CLASSES
            .firstNotNullOfOrNull { HookBridge.findClassQuietly(it, classLoader) }
            ?.let(::hookCapabilityDispatchClass)
    }

    private fun hookCapabilityDispatchClass(serviceClass: Class<*>) {
        if (!hookedClasses.add(serviceClass)) return
        val hook = afterHookedMethod {
            if (hasThrowable()) return@afterHookedMethod
            val callingUid = (args.getOrNull(3) as? Number)?.toInt() ?: return@afterHookedMethod
            if (!Callers.isSpoofableCaller(callingUid)) return@afterHookedMethod
            val config = WifiConfig.identity.currentOrNull() ?: return@afterHookedMethod
            val nc = result as? NetworkCapabilities ?: return@afterHookedMethod

            val wifiInfo = runCatching {
                HookBridge.getObjectField(nc, "mTransportInfo") as? WifiInfo
            }.getOrNull() ?: (nc.transportInfo as? WifiInfo)
            if (wifiInfo != null && !isAlreadySpoofed(wifiInfo, config) && !isRedactedWifiInfo(wifiInfo)) {
                spoofedWifiInfo(config, wifiInfo)?.let { spoofed ->
                    runCatching { HookBridge.setObjectField(nc, "mTransportInfo", spoofed) }
                    HookLog.d(
                        HookLog.Module.WIFI,
                        "spoof ConnectivityService capability dispatch WifiInfo for uid=$callingUid"
                    )
                }
            }

            val ssid = runCatching { HookBridge.getObjectField(nc, "mSSID") as? String }.getOrNull()
            if (isVisibleSsid(ssid) && ssid?.removeSurrounding("\"") != config.currentSsid) {
                runCatching { HookBridge.setObjectField(nc, "mSSID", quoteSsid(config.currentSsid)) }
            }
        }
        val handles =
            HookBridge.hookAllMethodsQuietly(
                serviceClass,
                "createWithSensitiveInfoSanitizedIfNecessaryWhenParceled",
                hook
            ) + HookBridge.hookAllMethodsQuietly(
                serviceClass,
                "createWithLocationInfoSanitizedIfNecessaryWhenParceled",
                hook
            )
        if (handles.isNotEmpty()) {
            HookLog.i(
                HookLog.Module.WIFI,
                "hooked ${serviceClass.name} capability dispatch (${handles.size} method(s))"
            )
        } else {
            hookedClasses.remove(serviceClass)
        }
    }

    private fun hookNetworkCapabilities(classLoader: ClassLoader) {
        val capabilitiesClass = HookBridge.findClassIfExists(
            "android.net.NetworkCapabilities",
            classLoader
        ) ?: runCatching { Class.forName("android.net.NetworkCapabilities") }.getOrNull()
        if (capabilitiesClass == null) {
            HookLog.w(HookLog.Module.WIFI, "NetworkCapabilities class not found")
            return
        }
        if (!hookedClasses.add(capabilitiesClass)) return

        // Rewrite before capabilities are stored / later parceled to apps.
        HookBridge.hookAllMethods(capabilitiesClass, "setTransportInfo", beforeHookedMethod {
            val config = WifiConfig.identity.currentOrNull()
                ?.takeIf { Callers.isSpoofableCaller() } ?: return@beforeHookedMethod
            val wifiInfo = args.firstOrNull() as? WifiInfo ?: return@beforeHookedMethod
            if (isAlreadySpoofed(wifiInfo, config) || isRedactedWifiInfo(wifiInfo)) {
                return@beforeHookedMethod
            }
            spoofedWifiInfo(config, wifiInfo)?.let {
                args[0] = it
                HookLog.d(HookLog.Module.WIFI, "spoof NetworkCapabilities.setTransportInfo")
            }
        })

        // Same-process callers (system components) that read capabilities in-host.
        HookBridge.hookAllMethods(capabilitiesClass, "getTransportInfo", afterHookedMethod {
            if (hasThrowable()) return@afterHookedMethod
            val config = WifiConfig.identity.currentOrNull()
                ?.takeIf { Callers.isSpoofableCaller() } ?: return@afterHookedMethod
            val wifiInfo = result as? WifiInfo ?: return@afterHookedMethod
            if (isAlreadySpoofed(wifiInfo, config) || isRedactedWifiInfo(wifiInfo)) {
                return@afterHookedMethod
            }
            spoofedWifiInfo(config, wifiInfo)?.let {
                result = it
                HookLog.d(HookLog.Module.WIFI, "spoof NetworkCapabilities.getTransportInfo")
            }
        })

        // NetworkCapabilities also exposes SSID via getSsid() / mSSID on modern Android.
        HookBridge.hookAllMethods(capabilitiesClass, "getSsid", afterHookedMethod {
            if (hasThrowable()) return@afterHookedMethod
            val config = WifiConfig.identity.currentOrNull()
                ?.takeIf { Callers.isSpoofableCaller() } ?: return@afterHookedMethod
            val current = result as? String
            if (!isVisibleSsid(current) ||
                current?.removeSurrounding("\"") == config.currentSsid
            ) {
                return@afterHookedMethod
            }
            result = quoteSsid(config.currentSsid)
            HookLog.d(HookLog.Module.WIFI, "spoof NetworkCapabilities.getSsid")
        })

        HookLog.i(HookLog.Module.WIFI, "hooked NetworkCapabilities transportInfo accessors")
    }

    private fun hookWifiNetworkAgentSpecifier(classLoader: ClassLoader) {
        val specifierClass = HookBridge.findClassQuietly(
            "android.net.wifi.WifiNetworkAgentSpecifier",
            classLoader
        ) ?: return
        if (!hookedClasses.add(specifierClass)) return

        // Specifier is built with real SSID/BSSID and embedded in NetworkCapabilities.
        // Rewrite getters when present on OEM/older builds (AOSP 14-17 uses mWifiConfiguration
        // plus toString/writeToParcel below).
        listOf("getSsid", "getBssid").forEach { methodName ->
            HookBridge.hookAllMethodsQuietly(specifierClass, methodName, afterHookedMethod {
                if (hasThrowable()) return@afterHookedMethod
                val config = WifiConfig.identity.currentOrNull()
                    ?.takeIf { Callers.isSpoofableCaller() } ?: return@afterHookedMethod
                when (methodName) {
                    "getSsid" -> {
                        val current = result as? String
                        if (!isVisibleSsid(current) ||
                            current?.removeSurrounding("\"") == config.currentSsid
                        ) {
                            return@afterHookedMethod
                        }
                        result = quoteSsid(config.currentSsid)
                    }
                    "getBssid" -> {
                        val current = result as? String
                        if (current.isNullOrBlank() ||
                            current.equals(DEFAULT_MAC_ADDRESS, ignoreCase = true) ||
                            current.equals(config.currentBssid, ignoreCase = true)
                        ) {
                            return@afterHookedMethod
                        }
                        result = config.currentBssid
                    }
                }
                HookLog.d(HookLog.Module.WIFI, "spoof WifiNetworkAgentSpecifier.$methodName")
            })
        }

        // Also rewrite string representation used by dumps/logs and some OEM paths.
        HookBridge.hookAllMethods(specifierClass, "toString", afterHookedMethod {
            if (hasThrowable()) return@afterHookedMethod
            val config = WifiConfig.identity.currentOrNull()
                ?.takeIf { Callers.isSpoofableCaller() } ?: return@afterHookedMethod
            val text = result as? String ?: return@afterHookedMethod
            if (!text.contains("SSID=")) return@afterHookedMethod
            result = text
                .replace(Regex("""SSID="[^"]*""""), """SSID="${config.currentSsid}"""")
                .replace(Regex("""BSSID=[0-9a-fA-F:]+"""), "BSSID=${config.currentBssid}")
        })

        HookBridge.hookAllMethods(
            specifierClass,
            "writeToParcel",
            object : HookCallback() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val config = WifiConfig.identity.currentOrNull()
                    ?.takeIf { Callers.isSpoofableCaller() } ?: return
                    val specifier = param.thisObject ?: return
                    val originalSsid = runCatching {
                        HookBridge.getObjectField(specifier, "mSsid") as? String
                    }.getOrNull()
                    val originalBssid = runCatching {
                        HookBridge.getObjectField(specifier, "mBssid") as? String
                    }.getOrNull()
                    if (!isVisibleSsid(originalSsid) && originalBssid.isNullOrBlank()) return
                    if (originalSsid?.removeSurrounding("\"") == config.currentSsid &&
                        originalBssid.equals(config.currentBssid, ignoreCase = true)
                    ) {
                        return
                    }
                    param.setObjectExtra(
                        SPECIFIER_RESTORE_KEY,
                        SpecifierIdentitySnapshot(originalSsid, originalBssid)
                    )
                    runCatching {
                        HookBridge.setObjectField(specifier, "mSsid", quoteSsid(config.currentSsid))
                    }
                    runCatching {
                        HookBridge.setObjectField(specifier, "mBssid", config.currentBssid)
                    }
                    HookLog.d(HookLog.Module.WIFI, "spoof WifiNetworkAgentSpecifier.writeToParcel")
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val snapshot = param.getObjectExtra(SPECIFIER_RESTORE_KEY) as? SpecifierIdentitySnapshot
                        ?: return
                    val specifier = param.thisObject ?: return
                    runCatching {
                        HookBridge.setObjectField(specifier, "mSsid", snapshot.ssid)
                    }
                    runCatching {
                        HookBridge.setObjectField(specifier, "mBssid", snapshot.bssid)
                    }
                }
            }
        )

        HookLog.i(HookLog.Module.WIFI, "hooked WifiNetworkAgentSpecifier identity accessors")
    }

    private data class SpecifierIdentitySnapshot(
        val ssid: String?,
        val bssid: String?
    )

    @Suppress("DEPRECATION")
    private fun hookNetworkInfo(classLoader: ClassLoader) {
        val networkInfoClass = HookBridge.findClassIfExists(
            "android.net.NetworkInfo",
            classLoader
        ) ?: NetworkInfo::class.java
        if (!hookedClasses.add(networkInfoClass)) return

        HookBridge.hookAllMethods(networkInfoClass, "setExtraInfo", beforeHookedMethod {
            val config = WifiConfig.identity.currentOrNull()
                ?.takeIf { Callers.isSpoofableCaller() } ?: return@beforeHookedMethod
            val networkInfo = thisObject as? NetworkInfo ?: return@beforeHookedMethod
            if (networkInfo.type != TYPE_WIFI) return@beforeHookedMethod
            val current = args.firstOrNull() as? String
            if (!isVisibleSsid(current) ||
                current?.removeSurrounding("\"") == config.currentSsid
            ) {
                return@beforeHookedMethod
            }
            args[0] = quoteSsid(config.currentSsid)
            HookLog.d(HookLog.Module.WIFI, "spoof NetworkInfo.setExtraInfo")
        })

        HookBridge.hookAllMethods(networkInfoClass, "getExtraInfo", afterHookedMethod {
            if (hasThrowable()) return@afterHookedMethod
            val config = WifiConfig.identity.currentOrNull()
                ?.takeIf { Callers.isSpoofableCaller() } ?: return@afterHookedMethod
            val networkInfo = thisObject as? NetworkInfo ?: return@afterHookedMethod
            if (networkInfo.type != TYPE_WIFI) return@afterHookedMethod
            val current = result as? String
            if (!isVisibleSsid(current) ||
                current?.removeSurrounding("\"") == config.currentSsid
            ) {
                return@afterHookedMethod
            }
            result = quoteSsid(config.currentSsid)
            HookLog.d(HookLog.Module.WIFI, "spoof NetworkInfo.getExtraInfo")
        })

        HookBridge.hookAllMethods(
            networkInfoClass,
            "writeToParcel",
            object : HookCallback() {
                // Read and write mExtraInfo directly rather than through
                // getExtraInfo/setExtraInfo. getExtraInfo is hooked a few lines
                // above to return the spoofed SSID, so calling it here returned
                // the value we ourselves injected; the guard below then matched,
                // this hook returned early, and writeToParcel went on to write
                // the *real* SSID straight out of the field — AOSP's
                // implementation does dest.writeString(mExtraInfo), bypassing the
                // getter, which is the whole reason this hook exists. Every app
                // that unmarshalled a Wi-Fi NetworkInfo saw the real network.
                // The sibling hooks (mSsid/mBssid) already read raw fields.
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val config = WifiConfig.identity.currentOrNull()
                    ?.takeIf { Callers.isSpoofableCaller() } ?: return
                    val networkInfo = param.thisObject as? NetworkInfo ?: return
                    if (networkInfo.type != TYPE_WIFI) return
                    val current = runCatching {
                        HookBridge.getObjectField(networkInfo, "mExtraInfo") as? String
                    }.getOrNull()
                    if (!isVisibleSsid(current) ||
                        current?.removeSurrounding("\"") == config.currentSsid
                    ) {
                        return
                    }
                    param.setObjectExtra(NETWORK_INFO_RESTORE_KEY, current)
                    runCatching {
                        HookBridge.setObjectField(
                            networkInfo,
                            "mExtraInfo",
                            quoteSsid(config.currentSsid)
                        )
                    }
                    HookLog.d(HookLog.Module.WIFI, "spoof NetworkInfo.writeToParcel extraInfo")
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val original = param.getObjectExtra(NETWORK_INFO_RESTORE_KEY) as? String
                        ?: return
                    val networkInfo = param.thisObject as? NetworkInfo ?: return
                    runCatching {
                        HookBridge.setObjectField(networkInfo, "mExtraInfo", original)
                    }
                }
            }
        )

        HookLog.i(HookLog.Module.WIFI, "hooked NetworkInfo extraInfo accessors")
    }

    private fun hookWifiInfoWriteToParcel(classLoader: ClassLoader) {
        val wifiInfoClass = HookBridge.findClassIfExists(
            "android.net.wifi.WifiInfo",
            classLoader
        ) ?: WifiInfo::class.java
        if (!hookedClasses.add(wifiInfoClass)) return

        // Critical path: NetworkCapabilities parcels nested WifiInfo to app processes.
        // Temporarily rewrite identity for the parcel write, then restore so the
        // Wi-Fi stack keeps its real in-process connection state.
        HookBridge.hookAllMethods(
            wifiInfoClass,
            "writeToParcel",
            object : HookCallback() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val config = WifiConfig.identity.currentOrNull()
                        ?.takeIf { Callers.isSpoofableCaller() } ?: return
                    val wifiInfo = param.thisObject ?: return
                    if (isFromPlatformBroker(wifiInfo)) return
                    if (isAlreadySpoofed(wifiInfo, config) || isRedactedWifiInfo(wifiInfo)) return
                    val snapshot = captureIdentity(wifiInfo) ?: return
                    applySpoofedIdentity(wifiInfo, config)
                    param.setObjectExtra(WIFI_INFO_RESTORE_KEY, snapshot)
                    HookLog.d(HookLog.Module.WIFI, "spoof WifiInfo.writeToParcel identity")
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val snapshot = param.getObjectExtra(WIFI_INFO_RESTORE_KEY) as? WifiIdentitySnapshot
                        ?: return
                    val wifiInfo = param.thisObject ?: return
                    restoreIdentity(wifiInfo, snapshot)
                }
            }
        )

        HookLog.i(HookLog.Module.WIFI, "hooked WifiInfo.writeToParcel for connectivity leaks")
    }

    private data class WifiIdentitySnapshot(
        val wifiSsid: Any?,
        val ssid: Any?,
        val bssid: Any?,
        val macAddress: Any?
    )

    /**
     * True when [wifiInfo] was produced by the connectivity service, not by the Wi-Fi stack
     * answering an app.
     *
     * `ConnectivityService` builds its own `WifiInfo` and writes it to both the current and the
     * default network — including the networks the platform tracks for the system UI and for
     * its own bookkeeping. Parceling those is not an app learning the network, so the identity
     * rewrite is skipped there.
     */
    private fun isFromPlatformBroker(wifiInfo: Any): Boolean =
        runCatching {
            HookBridge.getObjectField(wifiInfo, "mNetworkId") as? Int
        }.getOrNull() == PLATFORM_BROKER_NETWORK_ID

    private fun captureIdentity(wifiInfo: Any): WifiIdentitySnapshot? {
        return runCatching {
            WifiIdentitySnapshot(
                wifiSsid = runCatching { HookBridge.getObjectField(wifiInfo, "mWifiSsid") }.getOrNull(),
                ssid = runCatching { HookBridge.getObjectField(wifiInfo, "mSSID") }.getOrNull(),
                bssid = runCatching { HookBridge.getObjectField(wifiInfo, "mBSSID") }.getOrNull(),
                macAddress = runCatching { HookBridge.getObjectField(wifiInfo, "mMacAddress") }.getOrNull()
            )
        }.getOrNull()
    }

    private fun restoreIdentity(wifiInfo: Any, snapshot: WifiIdentitySnapshot) {
        runCatching { HookBridge.setObjectField(wifiInfo, "mWifiSsid", snapshot.wifiSsid) }
        runCatching { HookBridge.setObjectField(wifiInfo, "mSSID", snapshot.ssid) }
        runCatching { HookBridge.setObjectField(wifiInfo, "mBSSID", snapshot.bssid) }
        runCatching { HookBridge.setObjectField(wifiInfo, "mMacAddress", snapshot.macAddress) }
        // Prefer setters when fields are private/final on some OEM builds.
        runCatching { HookBridge.callMethod(wifiInfo, "setSSID", snapshot.wifiSsid ?: snapshot.ssid) }
        runCatching {
            (snapshot.bssid as? String)?.let { HookBridge.callMethod(wifiInfo, "setBSSID", it) }
        }
        runCatching {
            (snapshot.macAddress as? String)?.let {
                HookBridge.callMethod(wifiInfo, "setMacAddress", it)
            }
        }
    }

    private fun applySpoofedIdentity(wifiInfo: Any, config: WifiHookConfig) {
        val wifiSsid = wifiSsidValue(config.currentSsid)
        runCatching { HookBridge.callMethod(wifiInfo, "setSSID", wifiSsid) }
        runCatching { HookBridge.callMethod(wifiInfo, "setBSSID", config.currentBssid) }
        runCatching { HookBridge.callMethod(wifiInfo, "setMacAddress", DEFAULT_MAC_ADDRESS) }
        runCatching { HookBridge.setObjectField(wifiInfo, "mWifiSsid", wifiSsid) }
        runCatching { HookBridge.setObjectField(wifiInfo, "mBSSID", config.currentBssid) }
        runCatching { HookBridge.setObjectField(wifiInfo, "mMacAddress", DEFAULT_MAC_ADDRESS) }
        // Newer Android stores SSID via WifiSsid / mWifiSsid; also try string field.
        runCatching { HookBridge.setObjectField(wifiInfo, "mSSID", config.currentSsid) }
    }

    private fun isAlreadySpoofed(value: Any, config: WifiHookConfig): Boolean {
        val bssid = readBssidField(value)
        val ssid = readSsidField(value)
        return bssid.equals(config.currentBssid, ignoreCase = true) &&
            (ssid == null || ssid == config.currentSsid)
    }

    private fun isRedactedWifiInfo(value: Any?): Boolean {
        value ?: return true
        val bssid = readBssidField(value)
        val ssid = readSsidField(value)
        val bssidRedacted = bssid.isNullOrBlank() ||
            bssid.equals(DEFAULT_MAC_ADDRESS, ignoreCase = true)
        val ssidRedacted = ssid.isNullOrBlank() ||
            ssid.equals(UNKNOWN_SSID, ignoreCase = true)
        return bssidRedacted && ssidRedacted
    }

    private fun readBssidField(value: Any): String? {
        return runCatching { HookBridge.getObjectField(value, "mBSSID") as? String }.getOrNull()
            ?: runCatching { HookBridge.callMethod(value, "getBSSID") as? String }.getOrNull()
    }

    private fun readSsidField(value: Any): String? {
        val fromField = runCatching { HookBridge.getObjectField(value, "mWifiSsid") }.getOrNull()
            ?.let { wifiSsidToString(it) }
        if (!fromField.isNullOrBlank()) return fromField
        val mSsid = runCatching { HookBridge.getObjectField(value, "mSSID") as? String }.getOrNull()
        if (!mSsid.isNullOrBlank()) return mSsid.removeSurrounding("\"")
        return runCatching { HookBridge.callMethod(value, "getSSID") as? String }.getOrNull()
            ?.removeSurrounding("\"")
    }

    private fun wifiSsidToString(wifiSsid: Any): String? {
        return runCatching { HookBridge.callMethod(wifiSsid, "toString") as? String }.getOrNull()
            ?.removeSurrounding("\"")
            ?.takeUnless { it.isBlank() }
    }

    private fun isVisibleSsid(value: String?): Boolean {
        if (value.isNullOrBlank()) return false
        val plain = value.removeSurrounding("\"")
        return plain.isNotBlank() && !plain.equals(UNKNOWN_SSID, ignoreCase = true)
    }

    private fun quoteSsid(ssid: String): String {
        return if (ssid.startsWith("\"") && ssid.endsWith("\"")) ssid else "\"$ssid\""
    }

    private fun wifiSsidValue(ssid: String): Any? {
        val wifiSsidClass = HookBridge.findClassIfExists("android.net.wifi.WifiSsid", null)
            ?: return null
        return runCatching {
            HookBridge.callStaticMethod(wifiSsidClass, "fromBytes", ssid.toByteArray(Charsets.UTF_8))
        }.getOrNull() ?: runCatching {
            HookBridge.callStaticMethod(wifiSsidClass, "fromUtf8Text", ssid)
        }.getOrNull() ?: runCatching {
            HookBridge.callStaticMethod(wifiSsidClass, "createFromByteArray", ssid.toByteArray(Charsets.UTF_8))
        }.getOrNull()
    }



    private companion object {
        private const val TYPE_WIFI = 1
        private const val CONNECTIVITY_SERVICE_NAME = "connectivity"
        private val CONNECTIVITY_SERVICE_CLASSES = listOf(
            "android.net.connectivity.com.android.server.ConnectivityService",
            "com.android.server.ConnectivityService"
        )
        // ConnectivityManager.NETID_UNSET, the network id ConnectivityService stamps on the
        // WifiInfo it builds for NetworkCapabilities rather than receiving from the Wi-Fi stack.
        private const val PLATFORM_BROKER_NETWORK_ID = Int.MIN_VALUE
        private const val UNKNOWN_SSID = "<unknown ssid>"
        private const val WIFI_INFO_RESTORE_KEY = "arirang.wifiInfo.restore"
        private const val NETWORK_INFO_RESTORE_KEY = "arirang.networkInfo.extraInfo.restore"
        private const val SPECIFIER_RESTORE_KEY = "arirang.wifiSpecifier.restore"
    }
}

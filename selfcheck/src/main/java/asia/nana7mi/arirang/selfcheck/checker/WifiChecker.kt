package asia.nana7mi.arirang.selfcheck.checker

import android.Manifest
import android.annotation.SuppressLint
import asia.nana7mi.arirang.diagnostics.Observation
import asia.nana7mi.arirang.diagnostics.ObservationProblems
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.util.Log
import androidx.core.content.ContextCompat
import asia.nana7mi.arirang.selfcheck.R
import asia.nana7mi.arirang.selfcheck.model.CheckDefinitions
import asia.nana7mi.arirang.selfcheck.model.CheckResult
import asia.nana7mi.arirang.selfcheck.model.CheckState
import asia.nana7mi.arirang.selfcheck.util.CheckUtils.readableMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class WifiChecker : SnapshotCheck() {
    override val titleRes: Int = R.string.self_check_wifi_title
    override val navLabelRes: Int = R.string.self_check_nav_wifi

    @SuppressLint("MissingPermission")
    override suspend fun read(context: Context): CheckResult = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return@withContext CheckResult(
                CheckState.BLOCKED,
                context.getString(R.string.self_check_permission_needed),
                context.getString(R.string.self_check_wifi_permission_hint),
                observations = listOf(
                    Observation.problem("wifi/manager/currentSsid", ObservationProblems.PERMISSION_DENIED),
                    Observation.problem("wifi/manager/currentBssid", ObservationProblems.PERMISSION_DENIED),
                    Observation.problem("wifi/transport/currentSsid", ObservationProblems.PERMISSION_DENIED),
                    Observation.problem("wifi/transport/currentBssid", ObservationProblems.PERMISSION_DENIED),
                    Observation.problem("wifi/dhcp/ipAddress", ObservationProblems.PERMISSION_DENIED),
                    Observation.problem("wifi/dhcp/gateway", ObservationProblems.PERMISSION_DENIED),
                    Observation.problem("wifi/dhcp/dns1", ObservationProblems.PERMISSION_DENIED),
                    Observation.problem("wifi/dhcp/dns2", ObservationProblems.PERMISSION_DENIED),
                    Observation.problem("wifi/scanResults", ObservationProblems.PERMISSION_DENIED)
                )
            )
        }

        try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
            val values = mutableListOf<String>()

            val wifiEnabled = runCatching { wifiManager.isWifiEnabled }.getOrDefault(true)
            val connectionInfo = runCatching { wifiManager.connectionInfo }.getOrNull()
            values.add(
                formatWifiInfoProbe(
                    context,
                    context.getString(R.string.self_check_wifi_connection_info),
                    connectionInfo
                )
            )

            val transportInfo = readTransportWifiInfo(connectivityManager)
            values.add(
                formatWifiInfoProbe(
                    context,
                    context.getString(R.string.self_check_wifi_transport_info),
                    transportInfo
                )
            )

            val activeNetworkInfo = readActiveNetworkWifiSummary(connectivityManager)
            values.add(
                formatTextProbe(
                    context,
                    context.getString(R.string.self_check_wifi_active_network),
                    activeNetworkInfo
                )
            )

            @Suppress("DEPRECATION")
            val dhcpInfo = runCatching { wifiManager.dhcpInfo }.getOrNull()
            values.add(
                formatTextProbe(
                    context,
                    context.getString(R.string.self_check_wifi_dhcp_info),
                    formatDhcpInfo(context, dhcpInfo)
                )
            )

            val scanRead = runCatching { wifiManager.scanResults.orEmpty() }
            val scans = scanRead.getOrDefault(emptyList())
            val scanSamples = scans.take(8).joinToString("\n") { result ->
                val ssid = result.SSID.ifBlank { context.getString(R.string.self_check_unknown_name) }
                val bssid = result.BSSID?.takeUnless { it.isBlank() }
                    ?: context.getString(R.string.self_check_unknown_name)
                "$ssid\n$bssid"
            }
            values.add(
                formatTextProbe(
                    context,
                    context.getString(R.string.self_check_wifi_scan_results),
                    scanSamples.takeIf { it.isNotBlank() }
                        ?: context.resources.getQuantityString(R.plurals.self_check_wifi_status, 0, 0)
                )
            )

            val hasWifiData = listOfNotNull(
                connectionInfo?.takeIf { hasVisibleWifiIdentity(it) },
                transportInfo?.takeIf { hasVisibleWifiIdentity(it) },
                activeNetworkInfo,
                formatDhcpInfo(context, dhcpInfo),
                scanSamples.takeIf { it.isNotBlank() }
            ).isNotEmpty()
            val disconnectedProblem = if (!wifiEnabled || (connectionInfo?.networkId == -1 && transportInfo == null)) {
                ObservationProblems.FEATURE_OFF
            } else {
                ObservationProblems.UNAVAILABLE
            }

            Log.d(CheckDefinitions.PHONE_DIAG_TAG, "Wi-Fi check:\n" + values.joinToString("\n---\n"))
            CheckResult(
                if (hasWifiData) CheckState.VISIBLE else CheckState.BLOCKED,
                if (hasWifiData) {
                    context.resources.getQuantityString(R.plurals.self_check_wifi_status, scans.size, scans.size)
                } else {
                    context.getString(R.string.self_check_status_not_visible)
                },
                if (hasWifiData) values.joinToString("\n\n") else context.getString(R.string.self_check_wifi_hidden),
                observations = listOf("manager" to connectionInfo, "transport" to transportInfo).flatMap { (channel, info) ->
                    listOf(
                        Observation.value(
                            "wifi/$channel/currentSsid",
                            info?.ssid?.removeSurrounding("\"")?.takeUnless { it == WifiManager.UNKNOWN_SSID || it.isBlank() },
                            disconnectedProblem
                        ),
                        Observation.value(
                            "wifi/$channel/currentBssid",
                            info?.bssid?.takeUnless { it.equals(REDACTED_MAC, ignoreCase = true) || it.isBlank() },
                            disconnectedProblem
                        )
                    )
                } + listOf(
                    Observation.value("wifi/dhcp/ipAddress", dhcpInfo?.let { intToIp(it.ipAddress) }, disconnectedProblem),
                    Observation.value("wifi/dhcp/gateway", dhcpInfo?.let { intToIp(it.gateway) }, disconnectedProblem),
                    Observation.value("wifi/dhcp/dns1", dhcpInfo?.let { intToIp(it.dns1) }, disconnectedProblem),
                    Observation.value("wifi/dhcp/dns2", dhcpInfo?.let { intToIp(it.dns2) }, disconnectedProblem),
                    Observation("wifi/scanResults", scans.map { Observation.tuple(it.SSID, it.BSSID.orEmpty().lowercase(java.util.Locale.ROOT)) }, if (scanRead.isFailure) ObservationProblems.UNAVAILABLE else "")
                )
            )
        } catch (e: Exception) {
            CheckResult(CheckState.BLOCKED, context.getString(R.string.self_check_status_not_visible), e.readableMessage())
        }
    }

    /**
     * Reads [WifiInfo] from `ConnectivityManager`'s `NetworkCapabilities.transportInfo`.
     *
     * On Android 12+ synchronous `getNetworkCapabilities()` always redacts Wi-Fi identity,
     * and when a VPN is active `activeNetwork` carries `VpnTransportInfo` rather than `WifiInfo`.
     * Registering a short-lived `NetworkCallback(FLAG_INCLUDE_LOCATION_INFO)` for `TRANSPORT_WIFI`
     * obtains the unredacted Wi-Fi transport info through the official public API.
     */
    private fun readTransportWifiInfo(connectivityManager: ConnectivityManager?): WifiInfo? {
        connectivityManager ?: return null
        val callbackResult = readTransportWifiInfoViaCallback(connectivityManager)
        if (callbackResult != null && hasVisibleWifiIdentity(callbackResult)) {
            return callbackResult
        }
        val syncResult = runCatching {
            val network = connectivityManager.activeNetwork ?: return@runCatching null
            val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return@runCatching null
            if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return@runCatching null
            capabilities.transportInfo as? WifiInfo
        }.getOrNull()
        return syncResult?.takeIf { hasVisibleWifiIdentity(it) } ?: callbackResult ?: syncResult
    }

    private fun readTransportWifiInfoViaCallback(connectivityManager: ConnectivityManager): WifiInfo? {
        val latch = CountDownLatch(1)
        val result = AtomicReference<WifiInfo?>(null)
        val callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val info = networkCapabilities.transportInfo as? WifiInfo ?: return
                result.set(info)
                if (hasVisibleWifiIdentity(info)) {
                    latch.countDown()
                }
            }
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        return try {
            connectivityManager.registerNetworkCallback(request, callback)
            latch.await(TRANSPORT_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            result.get()
        } catch (_: Exception) {
            null
        } finally {
            runCatching { connectivityManager.unregisterNetworkCallback(callback) }
        }
    }

    @Suppress("DEPRECATION")
    private fun readActiveNetworkWifiSummary(connectivityManager: ConnectivityManager?): String? {
        connectivityManager ?: return null
        return runCatching {
            val networkInfo = connectivityManager.activeNetworkInfo ?: return null
            if (networkInfo.type != ConnectivityManager.TYPE_WIFI) return null
            listOfNotNull(
                networkInfo.extraInfo?.takeUnless { it.isBlank() || it == WifiManager.UNKNOWN_SSID },
                networkInfo.subtypeName?.takeUnless { it.isBlank() },
                networkInfo.detailedState?.name
            ).joinToString(" | ").takeUnless { it.isBlank() }
        }.getOrNull()
    }

    private fun formatWifiInfoProbe(context: Context, label: String, wifiInfo: WifiInfo?): String {
        if (wifiInfo == null || !hasVisibleWifiIdentity(wifiInfo)) {
            return "$label\n${context.getString(R.string.self_check_wifi_no_data)}"
        }
        val ssid = wifiInfo.ssid
            ?.removeSurrounding("\"")
            ?.takeUnless { it.isBlank() || it == WifiManager.UNKNOWN_SSID }
            ?: context.getString(R.string.self_check_unknown_name)
        val bssid = wifiInfo.bssid
            ?.takeUnless { it.isBlank() || it.equals(REDACTED_MAC, ignoreCase = true) }
            ?: context.getString(R.string.self_check_unknown_name)
        @Suppress("DEPRECATION")
        val mac = wifiInfo.macAddress
            ?.takeUnless { it.isBlank() || it.equals(REDACTED_MAC, ignoreCase = true) }
        return listOfNotNull(
            label,
            context.getString(R.string.self_check_wifi_current, ssid),
            context.getString(R.string.self_check_wifi_bssid, bssid),
            mac?.let { context.getString(R.string.self_check_wifi_mac, it) }
        ).joinToString("\n")
    }

    private fun formatTextProbe(context: Context, label: String, content: String?): String {
        val body = content?.takeUnless { it.isBlank() } ?: context.getString(R.string.self_check_wifi_no_data)
        return "$label\n$body"
    }

    @Suppress("DEPRECATION")
    private fun formatDhcpInfo(context: Context, dhcpInfo: android.net.DhcpInfo?): String? {
        dhcpInfo ?: return null
        if (dhcpInfo.ipAddress == 0 && dhcpInfo.gateway == 0 && dhcpInfo.serverAddress == 0) return null
        return listOf(
            context.getString(R.string.self_check_wifi_dhcp_ip, intToIp(dhcpInfo.ipAddress)),
            context.getString(R.string.self_check_wifi_dhcp_gateway, intToIp(dhcpInfo.gateway)),
            context.getString(R.string.self_check_wifi_dhcp_server, intToIp(dhcpInfo.serverAddress)),
            context.getString(R.string.self_check_wifi_dhcp_dns, intToIp(dhcpInfo.dns1), intToIp(dhcpInfo.dns2))
        ).joinToString("\n")
    }

    private fun hasVisibleWifiIdentity(wifiInfo: WifiInfo): Boolean {
        val ssid = wifiInfo.ssid
            ?.removeSurrounding("\"")
            ?.takeUnless { it.isBlank() || it == WifiManager.UNKNOWN_SSID }
        val bssid = wifiInfo.bssid
            ?.takeUnless { it.isBlank() || it.equals(REDACTED_MAC, ignoreCase = true) }
        return ssid != null || bssid != null
    }

    private fun intToIp(value: Int): String {
        return listOf(
            value and 0xff,
            value shr 8 and 0xff,
            value shr 16 and 0xff,
            value shr 24 and 0xff
        ).joinToString(".")
    }

    private companion object {
        private const val REDACTED_MAC = "02:00:00:00:00:00"
        private const val TRANSPORT_CALLBACK_TIMEOUT_MS = 1200L
    }
}

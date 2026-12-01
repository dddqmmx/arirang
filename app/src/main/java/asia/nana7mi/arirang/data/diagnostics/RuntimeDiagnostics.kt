package asia.nana7mi.arirang.data.diagnostics

import android.content.Context
import asia.nana7mi.arirang.R
import asia.nana7mi.arirang.data.config.ConfigIds
import asia.nana7mi.arirang.data.config.ConfigRegistry
import asia.nana7mi.arirang.data.status.*
import org.json.JSONObject
import java.io.File

data class DiagnosticFeature(val id: String, val title: Int)
object DiagnosticFeatures {
    val all = listOf(
        DiagnosticFeature(ConfigIds.CLIPBOARD, R.string.feature_clipboard),
        DiagnosticFeature(ConfigIds.PACKAGE_LIST, R.string.feature_app_list),
        DiagnosticFeature(ConfigIds.SENSOR, R.string.feature_sensor_info),
        DiagnosticFeature(ConfigIds.BLUETOOTH, R.string.feature_bluetooth_list),
        DiagnosticFeature(ConfigIds.WIFI, R.string.feature_wifi_list),
        DiagnosticFeature(ConfigIds.SIM, R.string.feature_sim_info),
        DiagnosticFeature(ConfigIds.LOCATION, R.string.feature_location),
        DiagnosticFeature(ConfigIds.DEVICE_INFO, R.string.feature_device_info),
        DiagnosticFeature(ConfigIds.UNIQUE_IDENTIFIER, R.string.feature_unique_identifier),
        DiagnosticFeature(ConfigIds.VPN_STATUS, R.string.feature_vpn_status),
        DiagnosticFeature(ConfigIds.SYSTEM_SETTING, R.string.feature_system_setting)
    )
}

enum class EvidenceProblem {
    NONE,
    MISSING,
    UNREADABLE,
    OLD_BOOT,
    BOOT_UNVERIFIABLE,
    STALE_PROCESS,
    OLD_CONFIG,
    CONFIG_ERROR,
    CONFIG_UNKNOWN
}
data class HookEvidence(
    val layer: StatusLayer,
    val producer: String,
    val component: String,
    val state: StatusState,
    val detail: String = "",
    val problem: EvidenceProblem = EvidenceProblem.NONE,
    val generatedAt: Long = 0L,
    val pid: Int = 0
)
data class RuntimeDiagnostics(val features: Map<String, List<HookEvidence>>, val problems: List<String> = emptyList())
data class DiagnosticsOverview(
    val verified: Int,
    val pendingVerification: Int,
    val issues: Int,
    val enabled: Int,
    val total: Int
)

/** Reads only the client-owned status directory. No hook classes or business controllers are called. */
class RuntimeDiagnosticsRepository(private val context: Context) {
    fun read(configs: Map<String, JSONObject?> = emptyMap()): RuntimeDiagnostics {
        val versions = ConfigRegistry.versions(context)
        val problems = mutableListOf<String>()
        val files = StatusPaths.allFiles(context).sortedByDescending(File::lastModified).take(32)
        val reports = files.mapNotNull { file ->
            val document = runCatching {
                file.inputStream().use { it.readNBytes(RuntimeStatusDocument.MAX_DOCUMENT_BYTES + 1).toString(Charsets.UTF_8) }
            }.getOrNull()
            val report = document?.let(RuntimeStatusDocument::decode)
            if (report == null || StatusPaths.fileFor(context, report.layer, report.producer)?.name != file.name) {
                problems += file.name
                null
            } else report
        }
        val bootId = BootIdentity.current
        val bootFromKernel = BootIdentity.source == "boot_id"
        val currentAppPid = android.os.Process.myPid()
        val latestPidByProducer = HookEvidencePolicy.latestPidByProducer(reports, bootId, bootFromKernel)
        val widevineConfigured = configs[ConfigIds.UNIQUE_IDENTIFIER]?.let {
            it.optBoolean("enabled") && it.optString("widevineDrmId").isNotBlank()
        } ?: false
        val perAppTimeZoneEnabled = configs[ConfigIds.GLOBAL]?.optBoolean("perAppTimeZoneEnabled") ?: false
        val features = DiagnosticFeatures.all.associate { feature ->
            val featureEnabled = configs[feature.id]?.optBoolean("enabled") ?: true
            val evidence = reports.flatMap { report ->
                val freshness = HookEvidencePolicy.freshness(
                    report = report,
                    bootId = bootId,
                    bootFromKernel = bootFromKernel,
                    latestPidByProducer = latestPidByProducer,
                    currentAppPid = currentAppPid
                )
                val isUnstagedDrm = report.layer == StatusLayer.DRM && report.config.error == "empty"
                report.components
                    .filter {
                        it.feature == feature.id &&
                            HookEvidencePolicy.isRelevantComponent(report, it, perAppTimeZoneEnabled)
                    }
                    .map { component ->
                    val problem = if (freshness != EvidenceProblem.NONE) {
                        freshness
                    } else {
                        HookEvidencePolicy.configProblem(
                            report = report,
                            featureId = feature.id,
                            componentState = component.state,
                            featureEnabled = featureEnabled,
                            currentVersion = versions[feature.id],
                            widevineConfigured = widevineConfigured
                        )
                    }
                    val effectiveState = when {
                        problem != EvidenceProblem.NONE -> StatusState.UNKNOWN
                        isUnstagedDrm && !widevineConfigured &&
                            component.state == StatusState.DEGRADED && component.detail == "vtable" -> StatusState.SKIPPED
                        else -> component.state
                    }
                    HookEvidence(
                        layer = report.layer,
                        producer = report.producer,
                        component = component.component,
                        state = effectiveState,
                        detail = component.detail,
                        problem = problem,
                        generatedAt = report.generatedAt,
                        pid = report.pid
                    )
                }
            }.toMutableList()
            expected(feature.id, perAppTimeZoneEnabled).forEach { (layer, producer, component) ->
                if (evidence.none { it.layer == layer && it.producer == producer && it.component == component }) {
                    evidence += HookEvidence(layer, producer, component, StatusState.UNKNOWN, problem = EvidenceProblem.MISSING)
                }
            }
            evidence.sortWith(compareBy({ layerOrder(it.layer) }, { it.producer }, { it.component }))
            feature.id to evidence
        }
        return RuntimeDiagnostics(features, problems)
    }

    private fun layerOrder(layer: StatusLayer) = when (layer) {
        StatusLayer.XPOSED -> 0
        StatusLayer.NATIVE -> 1
        StatusLayer.DRM -> 2
        StatusLayer.SHELL -> 3
    }

    // Required evidence is explicit. A healthy layer cannot hide an absent companion layer.
    private fun expected(feature: String, perAppTimeZoneEnabled: Boolean): List<Triple<StatusLayer, String, String>> = when (feature) {
        ConfigIds.CLIPBOARD -> xposed("access_hooks")
        ConfigIds.PACKAGE_LIST -> xposed("visibility_hooks")
        ConfigIds.WIFI -> xposed("service_hooks")
        ConfigIds.BLUETOOTH -> xposed("manager_hooks", StatusProducers.BLUETOOTH)
        ConfigIds.LOCATION -> xposed("provider_hooks")
        ConfigIds.VPN_STATUS -> xposed("network_hooks")
        ConfigIds.SIM -> xposed("telephony_hooks", StatusProducers.PHONE) + listOf(Triple(StatusLayer.NATIVE, StatusProducers.PHONE, "property_reads"), Triple(StatusLayer.SHELL, StatusProducers.BOOT, "property_writes"))
        ConfigIds.SENSOR -> native("sensor_list") + native("sensor_precision")
        ConfigIds.DEVICE_INFO -> native("build_fields") + native("property_reads") + listOf(Triple(StatusLayer.SHELL, StatusProducers.BOOT, "property_reads"))
        ConfigIds.SYSTEM_SETTING -> if (perAppTimeZoneEnabled) {
            xposed("locale") + listOf(Triple(StatusLayer.NATIVE, StatusProducers.APP, "time_zone"))
        } else {
            xposed("locale")
        }
        ConfigIds.UNIQUE_IDENTIFIER -> listOf(Triple(StatusLayer.DRM, StatusProducers.DRM, "drm_hook"), Triple(StatusLayer.SHELL, StatusProducers.BOOT, "drm_stage"), Triple(StatusLayer.SHELL, StatusProducers.BOOT, "property_reads")) + xposed("settings_hooks") + xposed("gms_hooks", StatusProducers.GMS)
        else -> emptyList()
    }
    private fun xposed(component: String, producer: String = "system_server") = listOf(Triple(StatusLayer.XPOSED, producer, component))
    private fun native(component: String) = listOf(Triple(StatusLayer.NATIVE, "system_server", component))
}

/** Pure aggregation/freshness policy, shared by the reader and the UI. */
object HookEvidencePolicy {
    fun summary(evidence: List<HookEvidence>): StatusState {
        val states = evidence.map { it.state }
        return listOf(StatusState.FAILED, StatusState.DEGRADED, StatusState.UNKNOWN, StatusState.SKIPPED, StatusState.OK)
            .firstOrNull { it in states } ?: StatusState.UNKNOWN
    }

    fun latestPidByProducer(
        reports: List<ProducerReport>,
        bootId: String,
        bootFromKernel: Boolean
    ): Map<String, Pair<Int, Long>> = buildMap {
        reports.forEach { report ->
            if (report.layer == StatusLayer.SHELL || report.pid <= 0) return@forEach
            if (freshness(report, bootId, bootFromKernel) != EvidenceProblem.NONE) return@forEach
            val current = this[report.producer]
            if (current == null || report.generatedAt > current.second) {
                put(report.producer, report.pid to report.generatedAt)
            }
        }
    }

    fun freshness(
        report: ProducerReport,
        bootId: String,
        bootFromKernel: Boolean,
        latestPidByProducer: Map<String, Pair<Int, Long>> = emptyMap(),
        currentAppPid: Int = 0
    ): EvidenceProblem {
        if (report.bootId.isEmpty() || report.bootFromKernel != bootFromKernel) {
            return EvidenceProblem.BOOT_UNVERIFIABLE
        }
        if (report.bootId != bootId) {
            return EvidenceProblem.OLD_BOOT
        }
        if (report.layer == StatusLayer.SHELL) {
            return EvidenceProblem.NONE
        }
        if (report.producer == StatusProducers.APP && currentAppPid > 0 && report.pid > 0 && report.pid != currentAppPid) {
            return EvidenceProblem.STALE_PROCESS
        }
        val latest = latestPidByProducer[report.producer]
        if (latest != null && report.pid > 0 && latest.first != report.pid && latest.second > report.generatedAt) {
            return EvidenceProblem.STALE_PROCESS
        }
        return EvidenceProblem.NONE
    }

    fun configProblem(
        report: ProducerReport,
        featureId: String,
        componentState: StatusState,
        featureEnabled: Boolean,
        currentVersion: Long?,
        widevineConfigured: Boolean = false
    ): EvidenceProblem {
        val isUnstagedDrm = report.layer == StatusLayer.DRM && report.config.error == "empty"
        if (isUnstagedDrm) {
            return if (widevineConfigured) EvidenceProblem.OLD_CONFIG else EvidenceProblem.NONE
        }
        if (report.config.error == "unknown") {
            return EvidenceProblem.CONFIG_UNKNOWN
        }
        if (report.config.error != "none") {
            return EvidenceProblem.CONFIG_ERROR
        }
        val version = report.config.sections[sectionName(featureId)]
        if (version == null && report.layer == StatusLayer.XPOSED && featureId != ConfigIds.CLIPBOARD && currentVersion != null) {
            return EvidenceProblem.CONFIG_UNKNOWN
        }
        if (version != null && currentVersion != null && version != currentVersion &&
            !(componentState == StatusState.SKIPPED && !featureEnabled)
        ) {
            return EvidenceProblem.OLD_CONFIG
        }
        return EvidenceProblem.NONE
    }

    fun isRelevantComponent(
        report: ProducerReport,
        component: ComponentStatus,
        perAppTimeZoneEnabled: Boolean
    ): Boolean {
        if (!perAppTimeZoneEnabled &&
            report.layer == StatusLayer.NATIVE &&
            report.producer == StatusProducers.APP &&
            component.feature == ConfigIds.SYSTEM_SETTING &&
            component.component == "time_zone"
        ) {
            return false
        }
        return true
    }

    fun sectionName(feature: String): String = when (feature) {
        ConfigIds.DEVICE_INFO -> "deviceInfo"
        ConfigIds.UNIQUE_IDENTIFIER -> "uniqueIdentifier"
        ConfigIds.PACKAGE_LIST -> "packageList"
        ConfigIds.VPN_STATUS -> "vpnStatus"
        ConfigIds.SYSTEM_SETTING -> "systemSetting"
        else -> feature
    }
}

object FeatureDiagnosticsPolicy {
    fun hasIssue(item: FeatureDiagnostics): Boolean {
        val hookState = HookEvidencePolicy.summary(item.hooks)
        if (hookState == StatusState.FAILED || hookState == StatusState.DEGRADED || hookState == StatusState.UNKNOWN) {
            return true
        }
        if (item.hooks.any { it.problem != EvidenceProblem.NONE }) return true
        return item.comparison.state == Verification.MISMATCH ||
            item.comparison.state == Verification.STALE ||
            item.comparison.state == Verification.UNKNOWN
    }

    fun isVerified(item: FeatureDiagnostics): Boolean =
        item.enabled &&
            !hasIssue(item) &&
            HookEvidencePolicy.summary(item.hooks) == StatusState.OK &&
            item.comparison.state == Verification.MATCH

    fun overview(features: List<FeatureDiagnostics>): DiagnosticsOverview {
        var verified = 0
        var pendingVerification = 0
        var issues = 0
        var enabled = 0
        features.forEach { item ->
            if (item.enabled) enabled++
            when {
                hasIssue(item) -> issues++
                isVerified(item) -> verified++
                item.enabled -> pendingVerification++
            }
        }
        return DiagnosticsOverview(
            verified = verified,
            pendingVerification = pendingVerification,
            issues = issues,
            enabled = enabled,
            total = features.size
        )
    }
}

object SubmoduleVersionResolver {
    fun resolve(
        envVersion: String?,
        reports: List<ProducerReport>,
        bootId: String,
        bootFromKernel: Boolean
    ): String? {
        envVersion?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val preferred = listOf(
            StatusLayer.NATIVE to StatusProducers.SYSTEM_SERVER,
            StatusLayer.SHELL to StatusProducers.BOOT
        )
        for ((layer, producer) in preferred) {
            val match = reports.firstOrNull { report ->
                report.layer == layer &&
                    report.producer == producer &&
                    HookEvidencePolicy.freshness(report, bootId, bootFromKernel) == EvidenceProblem.NONE &&
                    report.moduleVersion.isNotBlank()
            }
            if (match != null) return match.moduleVersion
        }
        return null
    }
}

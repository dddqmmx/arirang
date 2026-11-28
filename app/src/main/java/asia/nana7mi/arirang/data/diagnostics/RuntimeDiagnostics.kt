package asia.nana7mi.arirang.data.diagnostics

import android.content.Context
import asia.nana7mi.arirang.R
import asia.nana7mi.arirang.data.config.ConfigIds
import asia.nana7mi.arirang.data.config.ConfigRegistry
import asia.nana7mi.arirang.data.status.*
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

enum class EvidenceProblem { NONE, MISSING, UNREADABLE, OLD_BOOT, BOOT_UNVERIFIABLE, OLD_CONFIG, CONFIG_ERROR }
data class HookEvidence(
    val layer: StatusLayer, val producer: String, val component: String,
    val state: StatusState, val detail: String = "", val problem: EvidenceProblem = EvidenceProblem.NONE
)
data class RuntimeDiagnostics(val features: Map<String, List<HookEvidence>>, val problems: List<String> = emptyList())

/** Reads only the client-owned status directory. No hook classes or business controllers are called. */
class RuntimeDiagnosticsRepository(private val context: Context) {
    fun read(): RuntimeDiagnostics {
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
        val features = DiagnosticFeatures.all.associate { feature ->
            val evidence = reports.flatMap { report ->
                val freshness = freshness(report)
                val version = report.config.sections[sectionName(feature.id)]
                val problem = when {
                    freshness != EvidenceProblem.NONE -> freshness
                    report.config.error != "none" -> EvidenceProblem.CONFIG_ERROR
                    version != null && version != versions[feature.id] -> EvidenceProblem.OLD_CONFIG
                    else -> EvidenceProblem.NONE
                }
                report.components.filter { it.feature == feature.id }.map {
                    HookEvidence(report.layer, report.producer, it.component,
                        if (problem == EvidenceProblem.NONE) it.state else StatusState.UNKNOWN, it.detail, problem)
                }
            }.toMutableList()
            expected(feature.id).forEach { (layer, producer, component) ->
                if (evidence.none { it.layer == layer && it.producer == producer && it.component == component }) {
                    evidence += HookEvidence(layer, producer, component, StatusState.UNKNOWN, problem = EvidenceProblem.MISSING)
                }
            }
            feature.id to evidence
        }
        return RuntimeDiagnostics(features, problems)
    }

    private fun freshness(report: ProducerReport) = HookEvidencePolicy.freshness(report, BootIdentity.current, BootIdentity.source == "boot_id")

    // Required evidence is explicit. A healthy layer cannot hide an absent companion layer.
    private fun expected(feature: String): List<Triple<StatusLayer, String, String>> = when (feature) {
        ConfigIds.CLIPBOARD -> xposed("access_hooks")
        ConfigIds.PACKAGE_LIST -> xposed("visibility_hooks")
        ConfigIds.WIFI -> xposed("service_hooks")
        ConfigIds.BLUETOOTH -> xposed("manager_hooks")
        ConfigIds.LOCATION -> xposed("provider_hooks")
        ConfigIds.VPN_STATUS -> xposed("network_hooks")
        ConfigIds.SIM -> xposed("telephony_hooks", "phone") + listOf(Triple(StatusLayer.NATIVE, "phone", "property_reads"), Triple(StatusLayer.SHELL, "boot", "property_writes"))
        ConfigIds.SENSOR -> native("sensor_list") + native("sensor_precision")
        ConfigIds.DEVICE_INFO -> native("build_fields") + native("property_reads") + listOf(Triple(StatusLayer.SHELL, "boot", "property_reads"))
        ConfigIds.SYSTEM_SETTING -> xposed("locale") + listOf(Triple(StatusLayer.NATIVE, "app", "time_zone"))
        ConfigIds.UNIQUE_IDENTIFIER -> listOf(Triple(StatusLayer.DRM, "drm", "drm_hook"), Triple(StatusLayer.SHELL, "boot", "drm_stage"), Triple(StatusLayer.SHELL, "boot", "property_reads")) + xposed("settings_hooks") + xposed("gms_hooks", "gms")
        else -> emptyList()
    }
    private fun sectionName(feature: String) = when (feature) {
        ConfigIds.DEVICE_INFO -> "deviceInfo"
        ConfigIds.UNIQUE_IDENTIFIER -> "uniqueIdentifier"
        ConfigIds.PACKAGE_LIST -> "packageList"
        ConfigIds.VPN_STATUS -> "vpnStatus"
        ConfigIds.SYSTEM_SETTING -> "systemSetting"
        else -> feature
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
    fun freshness(report: ProducerReport, bootId: String, bootFromKernel: Boolean): EvidenceProblem = when {
        report.bootId.isEmpty() || report.bootFromKernel != bootFromKernel -> EvidenceProblem.BOOT_UNVERIFIABLE
        report.bootId != bootId -> EvidenceProblem.OLD_BOOT
        else -> EvidenceProblem.NONE
    }
}

package asia.nana7mi.arirang.data.diagnostics

import asia.nana7mi.arirang.data.config.ConfigIds
import asia.nana7mi.arirang.diagnostics.Observation
import asia.nana7mi.arirang.diagnostics.ObservationReport
import asia.nana7mi.arirang.diagnostics.SelfCheckContract
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round

enum class Verification { NOT_RUN, MATCH, PARTIAL, MISMATCH, UNKNOWN, DISABLED, STALE, NOT_APPLICABLE }
enum class ComparisonKind { EXACT, SET, SUBSET, CONTAINS, DISJOINT, NUMBER, PRECISION, UNSUPPORTED }
data class Expectation(val key: String, val values: List<String>, val kind: ComparisonKind = ComparisonKind.EXACT)
data class ComparisonRow(val key: String, val expected: List<String>, val actual: List<String>?, val state: Verification)
data class FeatureComparison(val state: Verification, val rows: List<ComparisonRow> = emptyList())

/** Pure client policy. Missing evidence cannot produce a successful verification. */
object ObservationComparison {
    fun compare(expectation: Expectation, observation: Observation?): ComparisonRow {
        val actual = observation?.values
        val state = when {
            expectation.kind == ComparisonKind.UNSUPPORTED || observation == null || observation.problem.isNotEmpty() -> Verification.UNKNOWN
            else -> if (matches(expectation, observation.values)) Verification.MATCH else Verification.MISMATCH
        }
        return ComparisonRow(expectation.key, expectation.values, actual, state)
    }

    fun feature(config: JSONObject, expectations: List<Expectation>, report: ObservationReport?): FeatureComparison {
        if (!config.optBoolean("enabled")) return FeatureComparison(Verification.DISABLED)
        if (expectations.isEmpty()) return FeatureComparison(Verification.NOT_APPLICABLE)
        if (report == null) return FeatureComparison(Verification.NOT_RUN)
        val observations = report.observations.map { observation ->
            when {
                observation.key.startsWith("system_setting/languageTag/") -> observation.copy(values = observation.values.map(DiagnosticExpectations::normalizeLocale))
                observation.key.endsWith("/currentBssid") -> observation.copy(values = observation.values.map { it.lowercase(Locale.ROOT) })
                else -> observation
            }
        }.associateBy { it.key }
        val rows = expectations.map { compare(it, observations[it.key]) }
        return FeatureComparison(when {
            rows.any { it.state == Verification.MISMATCH } -> Verification.MISMATCH
            rows.isEmpty() -> Verification.NOT_APPLICABLE
            rows.all { it.state == Verification.MATCH } -> Verification.MATCH
            rows.any { it.state == Verification.MATCH } -> Verification.PARTIAL
            else -> Verification.UNKNOWN
        }, rows)
    }

    private fun matches(expected: Expectation, actual: List<String>): Boolean = when (expected.kind) {
        ComparisonKind.EXACT -> actual == expected.values
        ComparisonKind.SET -> actual.toSet() == expected.values.toSet()
        ComparisonKind.SUBSET -> actual.all { it in expected.values }
        ComparisonKind.CONTAINS -> expected.values.all { it in actual }
        ComparisonKind.DISJOINT -> actual.none { it in expected.values }
        ComparisonKind.NUMBER -> actual.size == 1 && expected.values.size == 1 &&
            numericEqual(actual[0], expected.values[0])
        ComparisonKind.PRECISION -> actual.isNotEmpty() && actual.all { sample ->
            val value = sample.toDoubleOrNull()
            val level = expected.values.singleOrNull()?.toIntOrNull()
            val factor = when (level) { 1 -> 10.0; 2 -> 100.0; 3 -> 1.0; else -> 0.0 }
            value != null && value.isFinite() && factor > 0 &&
                abs(value - round(value * factor) / factor) <= maxOf(0.000001, abs(value) * 0.0000001)
        }
        ComparisonKind.UNSUPPORTED -> false
    }

    private fun numericEqual(a: String, b: String): Boolean {
        val x = a.toDoubleOrNull() ?: return false
        val y = b.toDoubleOrNull() ?: return false
        return x.isFinite() && y.isFinite() && abs(x - y) <= 0.000001
    }
}

/** Builds expectations from the config snapshot captured when the user requested a run. */
object DiagnosticExpectations {
    fun build(
        feature: String,
        config: JSONObject,
        perAppTimeZoneEnabled: Boolean = false
    ): List<Expectation> = buildList {
        fun scalar(field: String, key: String = "$feature/$field", source: JSONObject = config,
                   kind: ComparisonKind = ComparisonKind.EXACT, allowEmpty: Boolean = false) {
            val value = source.optString(field)
            if (allowEmpty || value.isNotEmpty()) add(Expectation(key, listOf(value), kind))
        }
        fun list(key: String, values: List<String>, kind: ComparisonKind = ComparisonKind.SET) {
            add(Expectation(key, values, kind))
        }
        fun unsupported(key: String) { add(Expectation(key, emptyList(), ComparisonKind.UNSUPPORTED)) }
        when (feature) {
            ConfigIds.DEVICE_INFO -> {
                // Ordinary apps (including selfcheck) are not injected; they observe the
                // global resetprop surface (ro.product.*, ro.hardware, ro.build.fingerprint).
                listOf("brand", "manufacturer", "model", "device", "product", "board", "hardware",
                    "fingerprint").forEach { scalar(it) }
                mapOf("brand" to "ro.product.brand", "manufacturer" to "ro.product.manufacturer",
                    "model" to "ro.product.model", "device" to "ro.product.device", "product" to "ro.product.name",
                    "board" to "ro.product.board", "hardware" to "ro.hardware", "fingerprint" to "ro.build.fingerprint")
                    .forEach { (field, property) -> scalar(field, "$feature/property/$property") }
            }
            ConfigIds.UNIQUE_IDENTIFIER -> {
                listOf("androidId", "gaid", "appSetId", "serial").forEach { scalar(it) }
                listOf("ro.serialno", "ro.boot.serialno").forEach { scalar("serial", "$feature/property/$it") }
                config.optString("widevineDrmId").takeIf { it.isNotEmpty() }?.let {
                    add(Expectation("$feature/widevineDrmId", listOf(it.lowercase(Locale.ROOT))))
                }
                listOf("imeiBySlot", "tacBySlot").forEach { field ->
                    config.optJSONObject(field)?.let { slots -> slots.keys().forEach { scalar(it, "$feature/$field/$it", slots) } }
                }
            }
            ConfigIds.WIFI -> {
                if (!config.optBoolean("unchangedCurrentWifi")) {
                    val bssid = config.optString("currentBssid").lowercase(Locale.ROOT)
                    listOf("manager", "transport").forEach { channel ->
                        scalar("currentSsid", "$feature/$channel/currentSsid")
                        if (bssid.isNotEmpty()) {
                            add(Expectation("$feature/$channel/currentBssid", listOf(bssid)))
                        }
                    }
                    listOf("ipAddress", "gateway", "dns1", "dns2").forEach { scalar(it, "$feature/dhcp/$it") }
                }
                if (!config.optBoolean("unchangedScanResults")) list("$feature/scanResults",
                    if (config.optBoolean("hideScanResults")) emptyList() else tuples(config.optJSONArray("scanResults"), "ssid", "bssid"))
            }
            ConfigIds.BLUETOOTH -> {
                scalar("deviceName")
                if (!config.optBoolean("unchangedConnectedDevices")) list("$feature/connectedDevices",
                    if (config.optBoolean("hideConnectedDevices")) emptyList() else tuples(config.optJSONArray("connectedDevices"), "name", "address"))
                if (!config.optBoolean("unchangedScanResults")) unsupported("$feature/scanResults")
            }
            ConfigIds.LOCATION -> {
                val override = config.optJSONObject("perPackage")?.optJSONObject(SelfCheckContract.PACKAGE)
                val profile = override ?: config
                val applies = if (override != null) override.optBoolean("enabled") else !config.optBoolean("unchangedDefault")
                if (applies) listOf("nativeCache", "nativeRealtime", "fusedCache", "fusedRealtime", "fusedUpdates", "nativeUpdates").forEach { channel ->
                    listOf("latitude", "longitude", "altitude", "accuracy", "speed", "bearing").forEach {
                        scalar(it, "$feature/$channel/$it", profile, ComparisonKind.NUMBER)
                    }
                }
            }
            ConfigIds.SYSTEM_SETTING -> {
                val override = config.optJSONObject("perPackage")?.optJSONObject(SelfCheckContract.PACKAGE)
                if (override == null || override.optBoolean("enabled", true)) {
                    val fields = if (perAppTimeZoneEnabled) listOf("timeZoneId", "languageTag") else listOf("languageTag")
                    fields.forEach { field ->
                        val value = override?.optString(field).orEmpty().ifEmpty { config.optString(field) }
                        if (value.isNotEmpty()) {
                            val channels = if (field == "timeZoneId") listOf("java", "zoneId", "icu", "prop", "formatter")
                                else listOf("config", "java", "localeList", "appConfig", "appLocales")
                            channels.forEach { add(Expectation("$feature/$field/$it", listOf(if (field == "languageTag") normalizeLocale(value) else value))) }
                        }
                    }
                }
            }
            ConfigIds.SIM -> {
                val profiles = objects(config.optJSONArray("simProfiles"))
                list("$feature/count", listOf(if (config.optBoolean("hideSim")) "0" else profiles.size.toString()), ComparisonKind.NUMBER)
                if (!config.optBoolean("hideSim")) profiles.forEach { profile ->
                    listOf("displayName", "carrierName", "countryIso", "mcc", "mnc", "iccId", "number", "cardId", "carrierId").forEach {
                        scalar(it, "$feature/slot/${profile.optInt("simSlotIndex")}/$it", profile)
                    }
                }
            }
            ConfigIds.SENSOR -> {
                if (config.optBoolean("hideAll")) list("$feature/list", emptyList()) else {
                    val entries = objects(config.optJSONArray("sensorEntries"))
                    val hidden = entries.filter { it.optBoolean("hidden") }.map { sensorTuple(it) }
                    val custom = entries.filter { it.optBoolean("isCustom") && !it.optBoolean("hidden") }.map { sensorTuple(it) }
                    if (hidden.isNotEmpty()) list("$feature/list", hidden, ComparisonKind.DISJOINT)
                    // Required entries are checked independently of the original sensors.
                    if (custom.isNotEmpty()) list("$feature/list", custom, ComparisonKind.CONTAINS)
                    config.optJSONObject("precisionBySensorType")?.let { rules -> rules.keys().forEach { type ->
                        if (rules.optInt(type) > 0) scalar(type, "$feature/samples/$type", rules, ComparisonKind.PRECISION)
                    } }
                }
            }
            ConfigIds.VPN_STATUS -> {
                if (SelfCheckContract.PACKAGE !in strings(config.optJSONArray("exemptPackages"))) {
                    if (config.optBoolean("hideVpnTransport")) list("$feature/transport", listOf("false"))
                    if (config.optBoolean("hideVpnInterfaces")) list("$feature/interfaces", emptyList())
                    if (config.optBoolean("hideAlwaysOnVpn")) list("$feature/alwaysOn", emptyList())
                    if (config.optBoolean("hideProxy")) list("$feature/proxy", emptyList())
                }
            }
            ConfigIds.PACKAGE_LIST -> {
                val rules = objects(config.optJSONArray("appRules"))
                val rule = rules.firstOrNull { it.optString("packageName") == SelfCheckContract.PACKAGE }
                var mode = rule?.optString("mode") ?: config.optString("defaultMode")
                val followsDefault = rule == null || mode == "DEFAULT"
                if (followsDefault) mode = config.optString("defaultMode")
                var kind = ComparisonKind.SUBSET
                val packages = when (mode) {
                    "ALL_HIDDEN" -> emptyList()
                    "CUSTOM" -> strings(rule?.optJSONArray("visiblePackages"))
                    "TEMPLATE" -> {
                        val templates = objects(config.optJSONArray("templates")).associateBy { it.optString("id") }
                        val id = if (followsDefault) config.optString("defaultTemplateId") else rule?.optString("templateId").orEmpty()
                        val selected = templates[id]
                        if (selected?.optString("listMode") == "BLACKLIST") kind = ComparisonKind.DISJOINT
                        val visited = HashSet<String>()
                        fun inherited(id: String): List<String> {
                            if (!visited.add(id)) return emptyList()
                            val template = templates[id] ?: return emptyList()
                            return strings(template.optJSONArray("visiblePackages")) + inherited(template.optString("parentId"))
                        }
                        inherited(id)
                    }
                    else -> null
                }
                val exempt = listOf("android", asia.nana7mi.arirang.BuildConfig.APPLICATION_ID, SelfCheckContract.PACKAGE)
                if (packages != null) repeat(11) {
                    list("$feature/channel/$it", if (kind == ComparisonKind.DISJOINT) packages - exempt.toSet() else packages + exempt, kind)
                }
            }
            // Passive selfcheck reads cannot verify interactive ALLOW/DENY/PROMPT decisions.
            ConfigIds.CLIPBOARD -> Unit
        }
    }

    fun normalizeLocale(tag: String): String = Locale.forLanguageTag(tag).let {
        listOf(it.language, it.script, it.country).filter { part -> part.isNotEmpty() }.joinToString("-").lowercase(Locale.ROOT)
    }
    private fun sensorTuple(entry: JSONObject) = Observation.tuple(entry.optInt("type").toString(), entry.optString("name"), entry.optString("vendor"))
    private fun tuples(array: JSONArray?, a: String, b: String) = objects(array).map { Observation.tuple(it.optString(a), it.optString(b).lowercase(Locale.ROOT)) }
    private fun objects(array: JSONArray?) = (0 until (array?.length() ?: 0)).mapNotNull { array?.optJSONObject(it) }
    private fun strings(array: JSONArray?) = (0 until (array?.length() ?: 0)).map { array!!.getString(it) }
}

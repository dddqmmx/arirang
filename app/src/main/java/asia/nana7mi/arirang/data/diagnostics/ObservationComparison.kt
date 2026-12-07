package asia.nana7mi.arirang.data.diagnostics

import asia.nana7mi.arirang.data.config.ConfigIds
import asia.nana7mi.arirang.diagnostics.Observation
import asia.nana7mi.arirang.diagnostics.ObservationProblems
import asia.nana7mi.arirang.diagnostics.ObservationReport
import asia.nana7mi.arirang.diagnostics.SelfCheckContract
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round

enum class Verification {
    NOT_RUN,
    MATCH,
    PARTIAL,
    MISMATCH,
    RESTRICTED,
    UNKNOWN,
    DISABLED,
    STALE,
    NOT_APPLICABLE
}

enum class ComparisonKind {
    EXACT,
    SET,
    SUBSET,
    NON_EMPTY_SUBSET,
    CONTAINS,
    DISJOINT,
    NUMBER,
    PRECISION,
    NO_SUBSTRING_CI,
    TYPED_OVERRIDES,
    INTERACTIVE,
    UNSUPPORTED
}

data class Expectation(
    val key: String,
    val values: List<String>,
    val kind: ComparisonKind = ComparisonKind.EXACT,
    val observationKey: String = key
)

data class ComparisonRow(
    val key: String,
    val expected: List<String>,
    val actual: List<String>?,
    val state: Verification,
    val problem: String = ""
)

data class FeatureComparison(val state: Verification, val rows: List<ComparisonRow> = emptyList())

/** Pure client policy. Missing evidence cannot produce a successful verification. */
object ObservationComparison {
    private val RESTRICTED_PROBLEMS = setOf(
        ObservationProblems.PLATFORM_RESTRICTED,
        ObservationProblems.SLOT_ABSENT,
        ObservationProblems.UNSUPPORTED_HAL,
        ObservationProblems.SENSOR_ABSENT,
        ObservationProblems.INTERACTIVE_POLICY
    )

    fun compare(expectation: Expectation, observation: Observation?): ComparisonRow {
        if (expectation.kind == ComparisonKind.INTERACTIVE) {
            return ComparisonRow(
                expectation.key,
                expectation.values,
                null,
                Verification.RESTRICTED,
                ObservationProblems.INTERACTIVE_POLICY
            )
        }
        if (expectation.kind == ComparisonKind.UNSUPPORTED) {
            return ComparisonRow(
                expectation.key,
                expectation.values,
                observation?.values,
                Verification.UNKNOWN,
                observation?.problem?.ifEmpty { ObservationProblems.UNAVAILABLE }
                    ?: ObservationProblems.UNAVAILABLE
            )
        }
        if (observation == null) {
            return ComparisonRow(
                expectation.key,
                expectation.values,
                null,
                Verification.UNKNOWN,
                ObservationProblems.UNAVAILABLE
            )
        }
        if (observation.problem.isNotEmpty()) {
            val state = if (observation.problem in RESTRICTED_PROBLEMS) {
                Verification.RESTRICTED
            } else {
                Verification.UNKNOWN
            }
            return ComparisonRow(
                expectation.key,
                expectation.values,
                null,
                state,
                observation.problem
            )
        }

        val actual = observation.values
        return when (expectation.kind) {
            ComparisonKind.NON_EMPTY_SUBSET -> when {
                actual.isEmpty() -> ComparisonRow(
                    expectation.key,
                    expectation.values,
                    actual,
                    Verification.UNKNOWN,
                    ObservationProblems.NO_SIGNAL
                )
                actual.all { it in expectation.values } -> ComparisonRow(
                    expectation.key,
                    expectation.values,
                    actual,
                    Verification.MATCH
                )
                else -> ComparisonRow(
                    expectation.key,
                    expectation.values,
                    actual,
                    Verification.MISMATCH
                )
            }
            ComparisonKind.NO_SUBSTRING_CI -> {
                if (actual.isEmpty()) {
                    ComparisonRow(
                        expectation.key,
                        expectation.values,
                        actual,
                        Verification.RESTRICTED,
                        ObservationProblems.SENSOR_ABSENT
                    )
                } else {
                    val matched = matchesNoSubstringCi(expectation.values, actual)
                    ComparisonRow(
                        expectation.key,
                        expectation.values,
                        actual,
                        if (matched) Verification.MATCH else Verification.MISMATCH
                    )
                }
            }
            ComparisonKind.TYPED_OVERRIDES -> compareTypedOverrides(expectation, actual)
            else -> {
                val state = if (matches(expectation, actual)) Verification.MATCH else Verification.MISMATCH
                ComparisonRow(expectation.key, expectation.values, actual, state)
            }
        }
    }

    fun feature(config: JSONObject, expectations: List<Expectation>, report: ObservationReport?): FeatureComparison {
        if (!config.optBoolean("enabled")) return FeatureComparison(Verification.DISABLED)
        if (expectations.isEmpty()) return FeatureComparison(Verification.NOT_APPLICABLE)
        if (report == null) return FeatureComparison(Verification.NOT_RUN)
        val observations = report.observations.map { observation ->
            when {
                observation.key.startsWith("system_setting/languageTag/") ->
                    observation.copy(values = observation.values.map(DiagnosticExpectations::normalizeLocale))
                observation.key.endsWith("/currentBssid") ->
                    observation.copy(values = observation.values.map { it.lowercase(Locale.ROOT) })
                else -> observation
            }
        }.associateBy { it.key }

        val visibleSensorTypes: Set<String>? = observations["sensor/list"]
            ?.takeIf { it.problem.isEmpty() }
            ?.values
            ?.mapNotNull { tupleFirst(it) }
            ?.toSet()
        val observedPhoneCount: Int? = observations["unique_identifier/phoneCount"]
            ?.takeIf { it.problem.isEmpty() }
            ?.values
            ?.singleOrNull()
            ?.toIntOrNull()

        val rows = expectations.map { expectation ->
            val observation = observations[expectation.observationKey]
            if (observation == null &&
                expectation.key.startsWith("sensor/samples/") &&
                visibleSensorTypes != null
            ) {
                val type = expectation.key.removePrefix("sensor/samples/")
                if (type !in visibleSensorTypes) {
                    return@map ComparisonRow(
                        expectation.key,
                        expectation.values,
                        null,
                        Verification.RESTRICTED,
                        ObservationProblems.SENSOR_ABSENT
                    )
                }
            }
            if (observation == null &&
                observedPhoneCount != null &&
                (expectation.key.startsWith("unique_identifier/imeiBySlot/") ||
                    expectation.key.startsWith("unique_identifier/tacBySlot/"))
            ) {
                val slot = expectation.key.substringAfterLast('/').toIntOrNull()
                if (slot != null && slot >= observedPhoneCount) {
                    return@map ComparisonRow(
                        expectation.key,
                        expectation.values,
                        null,
                        Verification.RESTRICTED,
                        ObservationProblems.SLOT_ABSENT
                    )
                }
            }
            compare(expectation, observation)
        }
        return FeatureComparison(
            when {
                rows.any { it.state == Verification.MISMATCH } -> Verification.MISMATCH
                rows.isEmpty() -> Verification.NOT_APPLICABLE
                rows.any { it.state == Verification.UNKNOWN } ->
                    if (rows.any { it.state == Verification.MATCH }) Verification.PARTIAL else Verification.UNKNOWN
                rows.any { it.state == Verification.MATCH } -> Verification.MATCH
                rows.all { it.state == Verification.RESTRICTED } -> Verification.RESTRICTED
                else -> Verification.UNKNOWN
            },
            rows
        )
    }

    private fun compareTypedOverrides(expectation: Expectation, actual: List<String>): ComparisonRow {
        val targetType = expectation.values.firstOrNull()?.let(::tupleFirst)
            ?: return ComparisonRow(expectation.key, expectation.values, actual, Verification.UNKNOWN, ObservationProblems.UNAVAILABLE)
        val matchingTypeActual = actual.filter { tupleFirst(it) == targetType }
        if (matchingTypeActual.isEmpty()) {
            return ComparisonRow(
                expectation.key,
                expectation.values,
                null,
                Verification.RESTRICTED,
                ObservationProblems.SENSOR_ABSENT
            )
        }
        val state = if (matchingTypeActual.all { it in expectation.values }) {
            Verification.MATCH
        } else {
            Verification.MISMATCH
        }
        return ComparisonRow(expectation.key, expectation.values, matchingTypeActual, state)
    }

    private fun matchesNoSubstringCi(keywords: List<String>, sensorTuples: List<String>): Boolean {
        val needles = keywords.map { it.lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        if (needles.isEmpty()) return true
        return sensorTuples.none { tuple ->
            val fields = parseTuple(tuple)
            val name = fields.getOrNull(1).orEmpty().lowercase(Locale.ROOT)
            val vendor = fields.getOrNull(2).orEmpty().lowercase(Locale.ROOT)
            needles.any { needle -> needle in name || needle in vendor }
        }
    }

    private fun matches(expected: Expectation, actual: List<String>): Boolean = when (expected.kind) {
        ComparisonKind.EXACT -> actual == expected.values
        ComparisonKind.SET -> actual.toSet() == expected.values.toSet()
        ComparisonKind.SUBSET -> actual.all { it in expected.values }
        ComparisonKind.NON_EMPTY_SUBSET -> actual.isNotEmpty() && actual.all { it in expected.values }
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
        ComparisonKind.NO_SUBSTRING_CI -> matchesNoSubstringCi(expected.values, actual)
        ComparisonKind.TYPED_OVERRIDES,
        ComparisonKind.INTERACTIVE,
        ComparisonKind.UNSUPPORTED -> false
    }

    private fun numericEqual(a: String, b: String): Boolean {
        val x = a.toDoubleOrNull() ?: return false
        val y = b.toDoubleOrNull() ?: return false
        val tolerance = maxOf(0.000001, abs(y) * 0.000001)
        return x.isFinite() && y.isFinite() && abs(x - y) <= tolerance
    }

    private fun tupleFirst(encoded: String): String? = parseTuple(encoded).firstOrNull()

    private fun parseTuple(encoded: String): List<String> = runCatching {
        val array = JSONArray(encoded)
        (0 until array.length()).map { array.optString(it) }
    }.getOrDefault(emptyList())
}

/** Builds expectations from the config snapshot captured when the user requested a run. */
object DiagnosticExpectations {
    private val PROPERTY_TOKEN_SAFE = Regex("^[A-Za-z0-9._:-]{1,256}$")
    private const val BLE_MAX_LOCAL_NAME_BYTES = 26

    fun resolveClipboardPolicy(config: JSONObject, userId: Int): String {
        val policies = objects(config.optJSONArray("appPolicies"))
        val scoped = policies.firstOrNull {
            it.optInt("userId", -1) == userId && it.optString("packageName") == SelfCheckContract.PACKAGE
        }?.optString("policy")?.takeIf { it.isNotEmpty() }
        return scoped ?: config.optString("defaultPolicy", "ALLOW").ifEmpty { "ALLOW" }
    }

    fun build(
        feature: String,
        config: JSONObject,
        perAppTimeZoneEnabled: Boolean = false,
        clipboardProbeDigest: String? = null,
        clipboardUserId: Int = 0
    ): List<Expectation> = buildList {
        fun scalar(
            field: String,
            key: String = "$feature/$field",
            source: JSONObject = config,
            kind: ComparisonKind = ComparisonKind.EXACT,
            allowEmpty: Boolean = false
        ) {
            val value = source.optString(field)
            if (allowEmpty || value.isNotEmpty()) add(Expectation(key, listOf(value), kind))
        }
        fun list(
            key: String,
            values: List<String>,
            kind: ComparisonKind = ComparisonKind.SET,
            observationKey: String = key
        ) {
            add(Expectation(key, values, kind, observationKey))
        }
        when (feature) {
            ConfigIds.DEVICE_INFO -> {
                // Ordinary apps (including selfcheck) are not injected; they observe the
                // global resetprop surface (ro.product.*, ro.hardware, ro.board.platform,
                // ro.*.build.fingerprint).
                listOf("brand", "manufacturer", "model", "device", "product", "board", "hardware",
                    "fingerprint").forEach { scalar(it) }
                mapOf(
                    "brand" to listOf("ro.product.brand", "ro.product.vendor.brand"),
                    "manufacturer" to listOf("ro.product.manufacturer", "ro.product.vendor.manufacturer"),
                    "model" to listOf(
                        "ro.product.model",
                        "ro.product.vendor.model",
                        "ro.product.system.model",
                        "ro.product.odm.model"
                    ),
                    "device" to listOf("ro.product.device", "ro.product.vendor.device"),
                    "product" to listOf("ro.product.name", "ro.product.vendor.name"),
                    "fingerprint" to listOf(
                        "ro.build.fingerprint",
                        "ro.vendor.build.fingerprint",
                        "ro.system.build.fingerprint",
                        "ro.odm.build.fingerprint",
                        "ro.bootimage.build.fingerprint"
                    )
                ).forEach { (field, props) ->
                    props.forEach { prop -> scalar(field, "$feature/property/$prop") }
                }
                val board = config.optString("board")
                if (PROPERTY_TOKEN_SAFE.matches(board)) {
                    listOf("ro.product.board", "ro.board.platform").forEach { prop ->
                        add(Expectation("$feature/property/$prop", listOf(board)))
                    }
                }
                val hardware = config.optString("hardware")
                if (PROPERTY_TOKEN_SAFE.matches(hardware)) {
                    add(Expectation("$feature/property/ro.hardware", listOf(hardware)))
                }
            }
            ConfigIds.UNIQUE_IDENTIFIER -> {
                listOf("androidId", "gaid", "appSetId").forEach { scalar(it) }
                val serial = config.optString("serial")
                if (serial.isNotEmpty()) {
                    add(Expectation("$feature/serial", listOf(serial)))
                    if (PROPERTY_TOKEN_SAFE.matches(serial)) {
                        listOf("ro.serialno", "ro.boot.serialno").forEach {
                            add(Expectation("$feature/property/$it", listOf(serial)))
                        }
                    }
                }
                config.optString("widevineDrmId").takeIf { it.isNotEmpty() }?.let {
                    add(Expectation("$feature/widevineDrmId", listOf(it.lowercase(Locale.ROOT))))
                }
                val imeiSlots = config.optJSONObject("imeiBySlot")
                val tacSlots = config.optJSONObject("tacBySlot")
                imeiSlots?.keys()?.forEach { slot ->
                    val imei = imeiSlots.optString(slot).trim()
                    if (imei.isNotEmpty()) add(Expectation("$feature/imeiBySlot/$slot", listOf(imei)))
                }
                val effectiveTacSlots = linkedMapOf<String, String>()
                imeiSlots?.keys()?.forEach { slot ->
                    val derived = imeiSlots.optString(slot).trim().take(8)
                    if (derived.isNotEmpty()) effectiveTacSlots[slot] = derived
                }
                tacSlots?.keys()?.forEach { slot ->
                    val explicit = tacSlots.optString(slot).trim()
                    if (explicit.isNotEmpty()) effectiveTacSlots[slot] = explicit
                }
                effectiveTacSlots.forEach { (slot, tac) ->
                    add(Expectation("$feature/tacBySlot/$slot", listOf(tac)))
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
                if (!config.optBoolean("unchangedScanResults")) list(
                    "$feature/scanResults",
                    if (config.optBoolean("hideScanResults")) emptyList()
                    else tuples(config.optJSONArray("scanResults"), "ssid", "bssid")
                )
            }
            ConfigIds.BLUETOOTH -> {
                val deviceName = config.optString("deviceName")
                if (deviceName.isNotEmpty()) {
                    add(Expectation("$feature/deviceName", listOf(deviceName)))
                    add(Expectation("$feature/settings/deviceName", listOf(deviceName)))
                    add(Expectation("$feature/settings/globalBluetoothName", listOf(deviceName)))
                    add(Expectation("$feature/settings/secureBluetoothName", listOf(deviceName)))
                }
                if (!config.optBoolean("unchangedConnectedDevices")) list(
                    "$feature/connectedDevices",
                    if (config.optBoolean("hideConnectedDevices")) emptyList()
                    else tuples(config.optJSONArray("connectedDevices"), "name", "address")
                )
                if (!config.optBoolean("unchangedScanResults")) {
                    if (config.optBoolean("hideScanResults")) {
                        list("$feature/scanResults", emptyList(), ComparisonKind.SET)
                    } else {
                        val configuredScan = bleScanTuples(config.optJSONArray("scanResults"))
                        if (configuredScan.isNotEmpty()) {
                            list("$feature/scanResults", configuredScan, ComparisonKind.NON_EMPTY_SUBSET)
                        }
                    }
                }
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
                            channels.forEach {
                                add(
                                    Expectation(
                                        "$feature/$field/$it",
                                        listOf(if (field == "languageTag") normalizeLocale(value) else value)
                                    )
                                )
                            }
                        }
                    }
                }
            }
            ConfigIds.SIM -> {
                val profiles = objects(config.optJSONArray("simProfiles"))
                val hideSim = config.optBoolean("hideSim")
                list("$feature/count", listOf(if (hideSim) "0" else profiles.size.toString()), ComparisonKind.NUMBER)
                if (!hideSim) {
                    profiles.forEach { profile ->
                        listOf("displayName", "carrierName", "countryIso", "mcc", "mnc", "iccId", "number", "cardId", "carrierId").forEach {
                            scalar(it, "$feature/slot/${profile.optInt("simSlotIndex")}/$it", profile)
                        }
                    }
                    val profilesBySlot = profiles.associateBy { it.optInt("simSlotIndex") }
                    profilesBySlot[0]?.let { primary ->
                        val countryIso = primary.optString("countryIso")
                        val numeric = primary.optString("mcc") + primary.optString("mnc")
                        val alpha = primary.optString("carrierName").ifEmpty { primary.optString("displayName") }
                        val carrierId = primary.optInt("carrierId", -1)
                        if (countryIso.isNotEmpty()) {
                            add(Expectation("$feature/telephony/simCountryIso", listOf(countryIso)))
                            add(Expectation("$feature/telephony/networkCountryIso", listOf(countryIso)))
                        }
                        if (numeric.isNotEmpty()) {
                            add(Expectation("$feature/telephony/simOperator", listOf(numeric)))
                            add(Expectation("$feature/telephony/networkOperator", listOf(numeric)))
                        }
                        if (alpha.isNotEmpty()) {
                            add(Expectation("$feature/telephony/simOperatorName", listOf(alpha)))
                            add(Expectation("$feature/telephony/networkOperatorName", listOf(alpha)))
                        }
                        if (carrierId >= 0) {
                            add(Expectation("$feature/telephony/simCarrierId", listOf(carrierId.toString())))
                        }
                    }
                    val lastSlot = profilesBySlot.keys.maxOrNull()
                    if (lastSlot != null) {
                        fun joined(extract: (JSONObject) -> String): String =
                            (0..lastSlot).joinToString(",") { slot -> profilesBySlot[slot]?.let(extract).orEmpty() }
                        val countryProp = joined { it.optString("countryIso") }
                        val numericProp = joined { it.optString("mcc") + it.optString("mnc") }
                        val alphaProp = joined { it.optString("carrierName").ifEmpty { it.optString("displayName") } }
                        if (countryProp.isNotEmpty()) {
                            add(Expectation("$feature/property/gsm.sim.operator.iso-country", listOf(countryProp)))
                            add(Expectation("$feature/property/gsm.operator.iso-country", listOf(countryProp)))
                        }
                        if (numericProp.isNotEmpty()) {
                            add(Expectation("$feature/property/gsm.sim.operator.numeric", listOf(numericProp)))
                            add(Expectation("$feature/property/gsm.operator.numeric", listOf(numericProp)))
                        }
                        if (alphaProp.isNotEmpty()) {
                            add(Expectation("$feature/property/gsm.sim.operator.alpha", listOf(alphaProp)))
                            add(Expectation("$feature/property/gsm.operator.alpha", listOf(alphaProp)))
                        }
                    }
                }
            }
            ConfigIds.SENSOR -> {
                if (config.optBoolean("hideAll")) list("$feature/list", emptyList()) else {
                    val entries = objects(config.optJSONArray("sensorEntries"))
                    val hidden = entries.filter { it.optBoolean("hidden") }.map { sensorTuple(it) }
                    val customEntries = entries.filter { it.optBoolean("isCustom") && !it.optBoolean("hidden") }
                    val custom = customEntries.map { sensorTuple(it) }
                    val overrideEntries = entries.filter { !it.optBoolean("hidden") && !it.optBoolean("isCustom") }
                    if (hidden.isNotEmpty()) {
                        list("$feature/list/hidden", hidden, ComparisonKind.DISJOINT, observationKey = "$feature/list")
                    }
                    if (custom.isNotEmpty()) {
                        list("$feature/list/custom", custom, ComparisonKind.CONTAINS, observationKey = "$feature/list")
                    }

                    // Non-custom, non-hidden entries compile into sensorOverrides (last entry per type wins).
                    val overridesByType = linkedMapOf<Int, JSONObject>()
                    overrideEntries.forEach { entry ->
                        val type = entry.optInt("type")
                        if (type > 0) overridesByType[type] = entry
                    }
                    overridesByType.forEach { (type, entry) ->
                        val allowed = buildList {
                            add(sensorTuple(entry))
                            customEntries.filter { it.optInt("type") == type }.forEach { add(sensorTuple(it)) }
                        }
                        list(
                            "$feature/override/$type",
                            allowed,
                            ComparisonKind.TYPED_OVERRIDES,
                            observationKey = "$feature/list"
                        )
                    }

                    val vendorReplacement = config.optString("vendorReplacement").trim()
                    val rawKeywords = config.optString("vendorKeywords")
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                    if (vendorReplacement.isNotEmpty() && rawKeywords.isNotEmpty()) {
                        val preservedTexts = buildList {
                            add(vendorReplacement)
                            overrideEntries.forEach {
                                add(it.optString("name"))
                                add(it.optString("vendor"))
                            }
                            customEntries.forEach {
                                add(it.optString("name"))
                                add(it.optString("vendor"))
                            }
                        }.map { it.lowercase(Locale.ROOT) }
                        val effectiveKeywords = rawKeywords.filter { keyword ->
                            val lower = keyword.lowercase(Locale.ROOT)
                            preservedTexts.none { lower in it }
                        }
                        if (effectiveKeywords.isNotEmpty()) {
                            list(
                                "$feature/vendorKeywords",
                                effectiveKeywords,
                                ComparisonKind.NO_SUBSTRING_CI,
                                observationKey = "$feature/list"
                            )
                        }
                    }

                    config.optJSONObject("precisionBySensorType")?.let { rules ->
                        rules.keys().forEach { type ->
                            if (rules.optInt(type) > 0) scalar(type, "$feature/samples/$type", rules, ComparisonKind.PRECISION)
                        }
                    }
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
                if (packages != null) repeat(14) {
                    list("$feature/channel/$it", if (kind == ComparisonKind.DISJOINT) packages - exempt.toSet() else packages + exempt, kind)
                }
            }
            ConfigIds.CLIPBOARD -> {
                when (resolveClipboardPolicy(config, clipboardUserId)) {
                    "ALLOW" -> if (clipboardProbeDigest != null) {
                        add(Expectation("$feature/readDigest", listOf(clipboardProbeDigest)))
                    } else {
                        add(Expectation("$feature/readDigest", emptyList(), ComparisonKind.UNSUPPORTED))
                    }
                    "DENY" -> if (clipboardProbeDigest != null) {
                        add(Expectation("$feature/readDigest", listOf("")))
                    } else {
                        add(Expectation("$feature/readDigest", emptyList(), ComparisonKind.UNSUPPORTED))
                    }
                    "ASK" -> add(Expectation("$feature/readDigest", emptyList(), ComparisonKind.INTERACTIVE))
                }
            }
        }
    }

    fun normalizeLocale(tag: String): String = Locale.forLanguageTag(tag).let {
        listOf(it.language, it.script, it.country).filter { part -> part.isNotEmpty() }.joinToString("-").lowercase(Locale.ROOT)
    }

    private fun bleScanTuples(array: JSONArray?): List<String> = buildList {
        objects(array).forEach { entry ->
            val name = entry.optString("name")
            val address = entry.optString("address").lowercase(Locale.ROOT)
            add(Observation.tuple(name, address))
            val bytes = name.toByteArray(Charsets.UTF_8)
            if (bytes.size > BLE_MAX_LOCAL_NAME_BYTES) {
                val truncated = String(bytes, 0, BLE_MAX_LOCAL_NAME_BYTES, Charsets.UTF_8)
                add(Observation.tuple(truncated, address))
            }
        }
    }.distinct()

    private fun sensorTuple(entry: JSONObject) = Observation.tuple(entry.optInt("type").toString(), entry.optString("name"), entry.optString("vendor"))
    private fun tuples(array: JSONArray?, a: String, b: String) = objects(array).map { Observation.tuple(it.optString(a), it.optString(b).lowercase(Locale.ROOT)) }
    private fun objects(array: JSONArray?) = (0 until (array?.length() ?: 0)).mapNotNull { array?.optJSONObject(it) }
    private fun strings(array: JSONArray?) = (0 until (array?.length() ?: 0)).map { array!!.getString(it) }
}

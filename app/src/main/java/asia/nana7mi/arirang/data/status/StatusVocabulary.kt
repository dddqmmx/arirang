package asia.nana7mi.arirang.data.status

import asia.nana7mi.arirang.data.config.ConfigIds

/**
 * The runtime-status vocabulary, mirrored from `submodule/src/main/cpp/status/status_policy.cpp`.
 *
 * Both sides must agree on these names: a producer writes them into a status
 * document and this layer decides what each one means. The C++ side is the
 * authority (its allowlist is what a producer can emit); anything here that the
 * native policy does not know is dropped rather than rendered.
 */
enum class StatusLayer(val wireName: String) {
    NATIVE("native"),
    XPOSED("xposed"),
    SHELL("shell"),
    DRM("drm");

    companion object {
        fun fromWire(name: String?): StatusLayer? = entries.firstOrNull { it.wireName == name }
    }
}

/**
 * Outcomes, ordered worst-first.
 *
 * The order is the aggregation rule, not a tie-break: rolling a feature up is
 * `min` over this enum. `SKIPPED` outranks `DEGRADED` because a skip is a
 * decision the layer made ("this feature is off", "this process does not
 * apply"), while `DEGRADED` means the user's configuration was supposed to take
 * effect here and only partly did.
 */
enum class StatusState(val wireName: String) {
    FAILED("failed"),
    DEGRADED("degraded"),
    SKIPPED("skipped"),
    UNKNOWN("unknown"),
    OK("ok");

    companion object {
        fun fromWire(name: String?): StatusState =
            entries.firstOrNull { it.wireName == name } ?: UNKNOWN

        fun worst(a: StatusState, b: StatusState): StatusState =
            if (a.ordinal <= b.ordinal) a else b

        /**
         * Folds per-component counts into one state.
         *
         * Nothing attempted is `SKIPPED`, never `OK`: a component that was never
         * installed must not read as healthy.
         */
        fun fromCounts(attempted: Int, failed: Int, degraded: Int): StatusState = when {
            attempted <= 0 -> SKIPPED
            failed > 0 -> FAILED
            degraded > 0 -> DEGRADED
            else -> OK
        }
    }
}

/**
 * The known (feature, component) pairs, mirroring the C++ allowlist.
 *
 * A pair outside this map is dropped by the decoder instead of surfacing as a
 * blank row, so a typo in a producer can never invent a component in the UI.
 */
object StatusComponents {
    val byFeature: Map<String, Set<String>> = mapOf(
        FeatureIds.CORE to setOf("activation", "config_load", "runtime_config", "status_write"),
        ConfigIds.DEVICE_INFO to setOf("build_fields", "property_reads"),
        ConfigIds.UNIQUE_IDENTIFIER to setOf("drm_hook", "drm_stage"),
        ConfigIds.SIM to setOf("telephony_hooks", "property_writes", "property_reads"),
        ConfigIds.WIFI to setOf("service_hooks"),
        ConfigIds.BLUETOOTH to setOf("manager_hooks"),
        ConfigIds.LOCATION to setOf("provider_hooks"),
        ConfigIds.PACKAGE_LIST to setOf("visibility_hooks"),
        ConfigIds.SENSOR to setOf("sensor_list", "sensor_precision"),
        ConfigIds.VPN_STATUS to setOf("network_hooks"),
        ConfigIds.SYSTEM_SETTING to setOf("time_zone", "locale"),
        ConfigIds.CLIPBOARD to setOf("access_hooks"),
        ConfigIds.HOOK_LOG to setOf("log_switches")
    )

    /** Process-level components, not tied to a user-visible feature. */
    const val FEATURE_CORE = FeatureIds.CORE

    fun isKnown(feature: String, component: String): Boolean =
        byFeature[feature]?.contains(component) == true
}

/** Feature identifiers that are not managed configs but still roll up into a row. */
object FeatureIds {
    const val CORE = "core"
}

/**
 * The producers this app accepts a document from.
 *
 * A producer name becomes a file-name stem, so it is checked again at the sink;
 * this is the first of the two gates.
 */
object StatusProducers {
    const val APP = "app"
    const val SYSTEM_SERVER = "system_server"
    const val PHONE = "phone"
    const val BOOT = "boot"
    const val SERVICE = "service"
    const val DRM = "drm"

    /** Every producer name a document may carry. */
    val known: Set<String> = setOf(APP, SYSTEM_SERVER, PHONE, BOOT, SERVICE, DRM)


    private val NAME = Regex("^[a-z][a-z0-9_.-]{0,31}$")

    fun isValid(name: String): Boolean = NAME.matches(name)
}

/** Every feature the status page can show a row for, in display order. */
object StatusFeatures {
    /**
     * The rows the page shows, in display order.
     *
     * `core` is first because it carries the one answer nothing else gives:
     * whether the native layer read the config the app wrote.
     */
    val ordered: List<String> = listOf(
        FeatureIds.CORE,
        ConfigIds.CLIPBOARD,
        ConfigIds.PACKAGE_LIST,
        ConfigIds.SENSOR,
        ConfigIds.BLUETOOTH,
        ConfigIds.WIFI,
        ConfigIds.SIM,
        ConfigIds.LOCATION,
        ConfigIds.DEVICE_INFO,
        ConfigIds.UNIQUE_IDENTIFIER,
        ConfigIds.VPN_STATUS,
        ConfigIds.SYSTEM_SETTING
    )
}

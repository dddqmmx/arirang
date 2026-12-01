#pragma once

// The native view of the manager app's config.json.
//
// This header is deliberately dependency-free (no JNI, no Zygisk, no logging):
// it is the data model every spoofer reads, and it is compiled for the host in
// the test build. Process-specific concerns live in the adapters
// (config_loader.hpp, companion.hpp), not here.

#include <cstddef>
#include <cstdint>
#include <map>
#include <string>
#include <vector>

namespace arirang {

// ---------------------------------------------------------------------------
// Hard limits enforced while parsing. They bound how much memory an
// app-controlled config.json can make a hooked process allocate, so the
// manager app must stay inside them. kMaxConfigBytes is also the size limit
// post-fs-data.sh enforces before staging the file.
// ---------------------------------------------------------------------------
struct ConfigLimits {
    static constexpr size_t kMaxConfigBytes = 65536;
    static constexpr int kMaxJsonDepth = 64;
    static constexpr size_t kMaxScalarStringBytes = 4096;
    static constexpr size_t kMaxRuleStringBytes = 512;
    static constexpr size_t kMaxRuleEntries = 256;
    // Mirrors SystemSettingPrefs.MAX_PACKAGE_OVERRIDES in the manager app. The
    // 64 KiB budget is the real practical ceiling, but the parser bound must at
    // least accept everything the app is allowed to write.
    static constexpr size_t kMaxPackageEntries = 2048;
};

// ---------------------------------------------------------------------------
// Sensor spoofing rules. Empty strings and -1 mean "unset / match anything"
// (blacklist) or "leave unchanged" (override), matching the app's semantics.
// ---------------------------------------------------------------------------
struct SensorBlock {
    int32_t type = -1;
    std::string name_contains;
    std::string vendor_contains;
};

struct SensorOverride {
    int32_t match_type = -1;
    std::string match_name_contains;
    std::string match_vendor_contains;
    std::string new_name;
    std::string new_vendor;
    int32_t new_type = -1;
    int32_t new_handle = -1;
};

struct SensorInjection {
    std::string name;
    std::string vendor;
    int32_t type = 0;
    int32_t handle = 0;
};

// Per-sensor-type precision reduction: 1 = 1 decimal place, 2 = 2 decimal
// places, 3 = integer only. Level 0 (PRECISION_ORIGINAL) is never emitted into
// the config and is therefore never parsed.
struct SensorPrecision {
    int32_t type = -1;
    int32_t level = 0;
};

struct Config {
    bool enabled = false;

    // config.json's own "version" field: the wall-clock instant the manager app
    // wrote the file. Echoed into the runtime-status document so the app can
    // tell whether the native layer read the snapshot it just produced, which
    // previously had no answer at all.
    int64_t document_version = 0;

    // --- Build identity ---------------------------------------------------
    // These are the fallback used when config.json is missing or rejected, so
    // they must describe the SAME device as DevicePresetCatalog.defaultPreset
    // in the manager app: Pixel 8 Pro (husky) on Android 16, build
    // CP1A.260505.005. A mismatch here means the native and Java layers
    // describe two different phones exactly when something is already wrong
    // (e.g. config.json over the size ceiling).
    //
    // The values are the ones in Google's own OTA for that build:
    // ro.build.host and ro.build.date.utc come from its system/build.prop,
    // ro.build.display.id is the build id (Build.DISPLAY, not the description
    // string), and ro.build.date.utc is seconds where Build.TIME is millis.
    bool device_info_enabled = false;
    std::string build_brand = "google";
    std::string build_manufacturer = "Google";
    std::string build_model = "Pixel 8 Pro";
    std::string build_device = "husky";
    std::string build_product = "husky";
    std::string build_board = "husky";
    std::string build_hardware = "husky";
    std::string build_display = "CP1A.260505.005";
    std::string build_host = "184aed4401b2";
    std::string build_id = "CP1A.260505.005";
    std::string build_tags = "release-keys";
    std::string build_type = "user";
    std::string build_user = "android-build";
    std::string build_fingerprint =
        "google/husky/husky:16/CP1A.260505.005/15081906:user/release-keys";
    int64_t build_time = 1774392233000LL;

    // --- SIM identity -----------------------------------------------------
    // Mirrored from the app-side SIM config because native code can intercept
    // libc property reads before any framework hook runs. Trailing commas are
    // part of the wire format, not an accident.
    std::string gsm_sim_operator_iso_country = "kp,";
    std::string gsm_operator_iso_country = "kp,";
    std::string gsm_sim_operator_numeric = "46705,";
    std::string gsm_operator_numeric = "46705,";
    std::string gsm_sim_operator_alpha = "Koryolink,";
    std::string gsm_operator_alpha = "Koryolink,";

    // --- Unique identifiers ------------------------------------------------
    // Read by the manager-companion consumers; the native spoofers only use
    // `serial` (and log the DRM id length).
    bool unique_identifier_enabled = false;
    std::string android_id;
    std::string gaid;
    std::string gsf_id;
    std::string widevine_id;
    std::string app_set_id;
    std::string serial;

    // --- Per-config versions ---------------------------------------------
    // Echoed back by the app so a log line identifies which snapshot a process
    // is serving. The native layer never branches on them.
    int64_t sim_config_version = 0;
    int64_t unique_identifier_config_version = 0;
    int64_t hook_log_config_version = 0;
    int64_t wifi_config_version = 0;
    int64_t location_config_version = 0;
    int64_t global_config_version = 0;
    int64_t device_info_config_version = 0;
    int64_t bluetooth_config_version = 0;
    int64_t package_list_config_version = 0;

    // --- Per-app time zone (system setting half) --------------------------
    // Unlike every other signal in this module, the default time zone is
    // resolved in-process from a global property with no IPC or per-app key,
    // so it cannot be served from system_server. Opt-in via Advanced Settings;
    // when off (default), no Zygisk library is staged at boot and ordinary app
    // processes are never touched. See submodule/doc/timezone_per_app_research.md.
    bool per_app_time_zone_enabled = false;
    bool system_setting_enabled = false;
    // Empty means "leave the real time zone alone" at the global level.
    std::string time_zone_global;
    // package name -> effective time zone id. An empty-string entry explicitly
    // marks the package as exempt from the global value (the app-side
    // "override disabled" case); an absent entry means "follow
    // time_zone_global".
    std::map<std::string, std::string> time_zone_by_package;
    int64_t system_setting_config_version = 0;

    // --- Sensors ----------------------------------------------------------
    bool sensor_config_enabled = false;
    bool sensor_hide_all = false;
    std::string sensor_global_vendor_replacement;
    std::vector<std::string> sensor_vendor_keywords;
    std::vector<SensorBlock> sensor_blacklist;
    std::vector<SensorOverride> sensor_overrides;
    std::vector<SensorInjection> sensor_injections;
    std::vector<SensorPrecision> sensor_precision_rules;
    int64_t sensor_config_version = 0;
};

} // namespace arirang

#include "config_parser.hpp"

#include "json.hpp"

#include <algorithm>
#include <limits>
#include <new>
#include <stdexcept>

namespace arirang {
namespace {

using Json = nlohmann::json;

// Rejections inside the field readers travel as exceptions so that a single
// bad value aborts the whole payload; parse_config_json maps each exception
// type back to a ConfigError and drops the partial result.
class InvalidValue : public std::exception {};
class DepthExceeded : public std::exception {};

[[noreturn]] void reject() { throw InvalidValue(); }

void check_string(const std::string &value, size_t max_bytes) {
    if (value.size() > max_bytes || value.find('\0') != std::string::npos) reject();
}

// --- field readers ---------------------------------------------------------
// Absent keys and wrong-typed values are ignored (the default survives); only
// a present, well-typed but out-of-bounds value is fatal.

void read_string(const Json &object, const char *key, std::string &field,
                 size_t max_bytes = ConfigLimits::kMaxScalarStringBytes) {
    const auto it = object.find(key);
    if (it == object.end() || !it->is_string()) return;
    std::string value = it->get<std::string>();
    check_string(value, max_bytes);
    field = std::move(value);
}

void read_bool(const Json &object, const char *key, bool &field) {
    const auto it = object.find(key);
    if (it != object.end() && it->is_boolean()) field = it->get<bool>();
}

void read_int32(const Json &object, const char *key, int32_t &field) {
    const auto it = object.find(key);
    if (it == object.end()) return;

    if (it->is_number_unsigned()) {
        const uint64_t raw = it->get<uint64_t>();
        if (raw > static_cast<uint64_t>(std::numeric_limits<int32_t>::max())) return;
        field = static_cast<int32_t>(raw);
        return;
    }
    if (!it->is_number_integer()) return;

    const int64_t parsed = it->get<int64_t>();
    if (parsed < std::numeric_limits<int32_t>::min() ||
        parsed > std::numeric_limits<int32_t>::max()) {
        return;
    }
    field = static_cast<int32_t>(parsed);
}

void read_int64(const Json &object, const char *key, int64_t &field) {
    const auto it = object.find(key);
    if (it == object.end()) return;
    if (it->is_number_unsigned()) {
        const uint64_t raw = it->get<uint64_t>();
        if (raw <= static_cast<uint64_t>(std::numeric_limits<int64_t>::max())) {
            field = static_cast<int64_t>(raw);
        }
        return;
    }
    if (it->is_number_integer()) field = it->get<int64_t>();
}

// Returns the array at `key`, or nullptr when absent/wrong-typed. More entries
// than ConfigLimits::kMaxRuleEntries is fatal: the bound is what keeps a
// hostile config from making the rule engine allocate without limit.
const Json *read_array(const Json &object, const char *key) {
    const auto it = object.find(key);
    if (it == object.end() || !it->is_array()) return nullptr;
    if (it->size() > ConfigLimits::kMaxRuleEntries) throw std::length_error(key);
    return &*it;
}

// Applies `visitor` to every object element of the array at `key`, replacing
// `target` wholesale. Non-object elements are skipped, matching the app's
// "one broken rule does not invalidate the rest" behavior.
template <typename Entry, typename Visitor>
void read_object_array(const Json &object, const char *key,
                       std::vector<Entry> &target, Visitor visitor) {
    const Json *items = read_array(object, key);
    if (items == nullptr) return;
    std::vector<Entry> parsed;
    for (const auto &item : *items) {
        if (!item.is_object()) continue;
        Entry entry;
        visitor(item, entry);
        parsed.push_back(std::move(entry));
    }
    target = std::move(parsed);
}

void read_string_array(const Json &object, const char *key,
                       std::vector<std::string> &target) {
    const Json *items = read_array(object, key);
    if (items == nullptr) return;
    std::vector<std::string> parsed;
    for (const auto &item : *items) {
        if (!item.is_string()) continue;
        std::string value = item.get<std::string>();
        check_string(value, ConfigLimits::kMaxRuleStringBytes);
        parsed.push_back(std::move(value));
    }
    target = std::move(parsed);
}

void read_time_zone_map(const Json &object, Config &config) {
    const auto it = object.find("timeZoneByPackage");
    if (it == object.end() || !it->is_object()) return;
    if (it->size() > ConfigLimits::kMaxPackageEntries) throw std::length_error("timeZoneByPackage");

    std::map<std::string, std::string> parsed;
    for (auto entry = it->begin(); entry != it->end(); ++entry) {
        if (!entry.value().is_string()) continue;
        const std::string package_name = entry.key();
        if (package_name.empty() ||
            package_name.size() > ConfigLimits::kMaxRuleStringBytes) {
            continue;
        }
        std::string value = entry.value().get<std::string>();
        check_string(value, ConfigLimits::kMaxRuleStringBytes);
        // An empty value is a deliberate "exempt from the global" marker.
        parsed.emplace(package_name, std::move(value));
    }
    config.time_zone_by_package = std::move(parsed);
}

// --- sections -------------------------------------------------------------

void read_build_identity(const Json &j, Config &config) {
    read_bool(j, "deviceInfoEnabled", config.device_info_enabled);
    read_string(j, "buildBrand", config.build_brand);
    read_string(j, "buildManufacturer", config.build_manufacturer);
    read_string(j, "buildModel", config.build_model);
    read_string(j, "buildDevice", config.build_device);
    read_string(j, "buildProduct", config.build_product);
    read_string(j, "buildBoard", config.build_board);
    read_string(j, "buildHardware", config.build_hardware);
    read_string(j, "buildDisplay", config.build_display);
    read_string(j, "buildHost", config.build_host);
    read_string(j, "buildId", config.build_id);
    read_string(j, "buildTags", config.build_tags);
    read_string(j, "buildType", config.build_type);
    read_string(j, "buildUser", config.build_user);
    read_string(j, "buildFingerprint", config.build_fingerprint);
    read_int64(j, "buildTime", config.build_time);
}

void read_sim_identity(const Json &j, Config &config) {
    read_string(j, "gsmSimOperatorIsoCountry", config.gsm_sim_operator_iso_country);
    read_string(j, "gsmOperatorIsoCountry", config.gsm_operator_iso_country);
    read_string(j, "gsmSimOperatorNumeric", config.gsm_sim_operator_numeric);
    read_string(j, "gsmOperatorNumeric", config.gsm_operator_numeric);
    read_string(j, "gsmSimOperatorAlpha", config.gsm_sim_operator_alpha);
    read_string(j, "gsmOperatorAlpha", config.gsm_operator_alpha);
    read_int64(j, "simConfigVersion", config.sim_config_version);
}

void read_unique_identifiers(const Json &j, Config &config) {
    read_bool(j, "uniqueIdentifierEnabled", config.unique_identifier_enabled);
    read_string(j, "androidId", config.android_id);
    read_string(j, "gaid", config.gaid);
    read_string(j, "gsfId", config.gsf_id);
    read_string(j, "widevineDrmId", config.widevine_id);
    read_string(j, "appSetId", config.app_set_id);
    read_string(j, "serial", config.serial);
    read_int64(j, "uniqueIdentifierConfigVersion", config.unique_identifier_config_version);
}

void read_reporting_versions(const Json &j, Config &config) {
    read_int64(j, "hookLogConfigVersion", config.hook_log_config_version);
    read_int64(j, "wifiConfigVersion", config.wifi_config_version);
    read_int64(j, "locationConfigVersion", config.location_config_version);
    read_int64(j, "globalConfigVersion", config.global_config_version);
    read_int64(j, "deviceInfoConfigVersion", config.device_info_config_version);
    read_int64(j, "bluetoothConfigVersion", config.bluetooth_config_version);
    read_int64(j, "packageListConfigVersion", config.package_list_config_version);
}

void read_time_zones(const Json &j, Config &config) {
    read_bool(j, "perAppTimeZoneEnabled", config.per_app_time_zone_enabled);
    read_bool(j, "systemSettingEnabled", config.system_setting_enabled);
    read_string(j, "timeZoneGlobal", config.time_zone_global,
                ConfigLimits::kMaxRuleStringBytes);
    read_int64(j, "systemSettingConfigVersion", config.system_setting_config_version);
    read_time_zone_map(j, config);
}

void read_sensors(const Json &j, Config &config) {
    read_bool(j, "sensorConfigEnabled", config.sensor_config_enabled);
    read_bool(j, "sensorHideAll", config.sensor_hide_all);
    read_string(j, "sensorGlobalVendorReplacement", config.sensor_global_vendor_replacement,
                ConfigLimits::kMaxRuleStringBytes);
    read_string_array(j, "sensorVendorKeywords", config.sensor_vendor_keywords);

    read_object_array<SensorBlock>(j, "sensorBlacklist", config.sensor_blacklist,
                                   [](const Json &item, SensorBlock &rule) {
        read_int32(item, "type", rule.type);
        read_string(item, "nameContains", rule.name_contains, ConfigLimits::kMaxRuleStringBytes);
        read_string(item, "vendorContains", rule.vendor_contains,
                    ConfigLimits::kMaxRuleStringBytes);
    });

    read_object_array<SensorOverride>(j, "sensorOverrides", config.sensor_overrides,
                                      [](const Json &item, SensorOverride &rule) {
        read_int32(item, "matchType", rule.match_type);
        read_string(item, "matchNameContains", rule.match_name_contains,
                    ConfigLimits::kMaxRuleStringBytes);
        read_string(item, "matchVendorContains", rule.match_vendor_contains,
                    ConfigLimits::kMaxRuleStringBytes);
        read_string(item, "newName", rule.new_name, ConfigLimits::kMaxRuleStringBytes);
        read_string(item, "newVendor", rule.new_vendor, ConfigLimits::kMaxRuleStringBytes);
        read_int32(item, "newType", rule.new_type);
        read_int32(item, "newHandle", rule.new_handle);
    });

    read_object_array<SensorInjection>(j, "sensorInjections", config.sensor_injections,
                                       [](const Json &item, SensorInjection &entry) {
        read_string(item, "name", entry.name, ConfigLimits::kMaxRuleStringBytes);
        read_string(item, "vendor", entry.vendor, ConfigLimits::kMaxRuleStringBytes);
        read_int32(item, "type", entry.type);
        read_int32(item, "handle", entry.handle);
    });

    read_object_array<SensorPrecision>(j, "sensorPrecisionRules",
                                       config.sensor_precision_rules,
                                       [](const Json &item, SensorPrecision &rule) {
        read_int32(item, "type", rule.type);
        read_int32(item, "level", rule.level);
    });
    // Level 0 is the app's "original precision" sentinel and is never written;
    // drop anything outside the documented 1..3 so the engine has one meaning
    // per level.
    config.sensor_precision_rules.erase(
        std::remove_if(config.sensor_precision_rules.begin(),
                       config.sensor_precision_rules.end(),
                       [](const SensorPrecision &rule) {
                           return rule.type < 0 || rule.level < 1 || rule.level > 3;
                       }),
        config.sensor_precision_rules.end());

    read_int64(j, "sensorConfigVersion", config.sensor_config_version);
}

ConfigError classify_exception() {
    try {
        throw;
    } catch (const Json::parse_error &) {
        return ConfigError::kSyntax;
    } catch (const DepthExceeded &) {
        return ConfigError::kTooDeep;
    } catch (const std::length_error &) {
        return ConfigError::kLimitExceeded;
    } catch (const InvalidValue &) {
        return ConfigError::kInvalidValue;
    } catch (const std::bad_alloc &) {
        return ConfigError::kAllocation;
    } catch (const std::exception &) {
        return ConfigError::kSyntax;
    }
}

} // namespace

const char *config_error_name(ConfigError error) {
    switch (error) {
        case ConfigError::kNone: return "none";
        case ConfigError::kNoSource: return "no_source";
        case ConfigError::kEmpty: return "empty";
        case ConfigError::kTooLarge: return "too_large";
        case ConfigError::kSyntax: return "syntax";
        case ConfigError::kNotObject: return "not_object";
        case ConfigError::kTooDeep: return "too_deep";
        case ConfigError::kLimitExceeded: return "limit_exceeded";
        case ConfigError::kInvalidValue: return "invalid_value";
        case ConfigError::kAllocation: return "allocation";
    }
    return "unknown";
}

ParsedConfig parse_config_json(const std::string &json_str) {
    ParsedConfig result;
    if (json_str.empty()) {
        result.error = ConfigError::kEmpty;
        return result;
    }
    if (json_str.size() > ConfigLimits::kMaxConfigBytes) {
        result.error = ConfigError::kTooLarge;
        return result;
    }

    try {
        auto depth_limiter = [](int depth, Json::parse_event_t event, Json &) {
            const bool opening = event == Json::parse_event_t::object_start ||
                                 event == Json::parse_event_t::array_start;
            if (opening && depth > ConfigLimits::kMaxJsonDepth) {
                throw DepthExceeded();
            }
            return true;
        };
        const Json j = Json::parse(json_str, depth_limiter);
        if (!j.is_object()) {
            result.error = ConfigError::kNotObject;
            return result;
        }

        // Parse into a local copy and publish only once every bounded field
        // has been validated: a malformed late field must never leave a
        // half-new config behind.
        Config parsed;
        read_bool(j, "enabled", parsed.enabled);
        read_int64(j, "version", parsed.document_version);
        read_build_identity(j, parsed);
        read_sim_identity(j, parsed);
        read_unique_identifiers(j, parsed);
        read_reporting_versions(j, parsed);
        read_time_zones(j, parsed);
        read_sensors(j, parsed);

        result.config = std::move(parsed);
        return result;
    } catch (...) {
        result.error = classify_exception();
        return result;
    }
}

} // namespace arirang

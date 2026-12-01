#include "timezone_policy.hpp"

namespace arirang {
namespace {

// bionic's PROP_VALUE_MAX, including the NUL terminator. Kept as a literal so
// this policy compiles and tests on the host without the bionic headers; it is
// the property-value bound the CoW writer in timezone_prop_cow.cpp enforces.
constexpr size_t kPropValueMax = 92;

// SystemSettingPrefs.TIME_ZONE_ID in the manager app.
constexpr size_t kMaxTimezoneIdLength = 64;

} // namespace

std::string resolve_timezone_for_package(const Config &config,
                                         const std::string &package_name) {
    if (!config.enabled || !config.per_app_time_zone_enabled || !config.system_setting_enabled) {
        return {};
    }

    const auto it = config.time_zone_by_package.find(package_name);
    if (it != config.time_zone_by_package.end()) return it->second;
    return config.time_zone_global;
}

bool is_valid_timezone_id(const std::string &id) {
    // kPropValueMax counts the terminator, so the content limit is one less.
    const size_t content_limit =
        kPropValueMax - 1 < kMaxTimezoneIdLength ? kPropValueMax - 1 : kMaxTimezoneIdLength;
    if (id.empty() || id.size() > content_limit) return false;

    const char first = id[0];
    if (!((first >= 'a' && first <= 'z') || (first >= 'A' && first <= 'Z'))) return false;

    for (const char c : id) {
        const bool allowed = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                             (c >= '0' && c <= '9') || c == '/' || c == '_' ||
                             c == '-' || c == '+';
        if (!allowed) return false;
    }
    return true;
}

} // namespace arirang

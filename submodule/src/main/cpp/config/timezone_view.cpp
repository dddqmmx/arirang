#include "timezone_view.hpp"

#include "json.hpp"

#include <new>

namespace arirang {

std::string serialize_timezone_view(const Config &config) {
    try {
        nlohmann::json out;
        out["enabled"] = config.enabled;
        out["perAppTimeZoneEnabled"] = config.per_app_time_zone_enabled;
        out["systemSettingEnabled"] = config.system_setting_enabled;
        out["timeZoneGlobal"] = config.time_zone_global;
        out["systemSettingConfigVersion"] = config.system_setting_config_version;

        nlohmann::json by_package = nlohmann::json::object();
        for (const auto &entry : config.time_zone_by_package) {
            by_package[entry.first] = entry.second;
        }
        out["timeZoneByPackage"] = std::move(by_package);
        return out.dump();
    } catch (const std::bad_alloc &) {
        return {};
    } catch (const std::exception &) {
        return {};
    }
}

} // namespace arirang

#include "sensor_policy.hpp"

#include <algorithm>
#include <cctype>
#include <cmath>

namespace arirang {
namespace {

std::string to_lower(const std::string &value) {
    std::string out = value;
    std::transform(out.begin(), out.end(), out.begin(), [](unsigned char c) {
        return static_cast<char>(std::tolower(c));
    });
    return out;
}

// Case-insensitive substring test. An empty needle matches everything, which
// is how "this constraint is not set" is spelled throughout the rules.
bool contains_ci(const std::string &haystack, const std::string &needle) {
    if (needle.empty()) return true;
    return to_lower(haystack).find(to_lower(needle)) != std::string::npos;
}

std::string replace_first_ci(const std::string &base, const std::string &keyword,
                             const std::string &replacement) {
    if (keyword.empty()) return base;
    const std::string lower_base = to_lower(base);
    const size_t position = lower_base.find(to_lower(keyword));
    if (position == std::string::npos) return base;
    std::string out = base;
    out.replace(position, keyword.size(), replacement);
    return out;
}

bool block_matches(const SensorView &sensor, const SensorBlock &rule) {
    const bool constrained = rule.type >= 0 || !rule.name_contains.empty() ||
                             !rule.vendor_contains.empty();
    if (!constrained) return false;

    if (rule.type >= 0 && sensor.type != rule.type) return false;
    if (!rule.name_contains.empty() && !contains_ci(sensor.name, rule.name_contains)) {
        return false;
    }
    if (!rule.vendor_contains.empty() && !contains_ci(sensor.vendor, rule.vendor_contains)) {
        return false;
    }
    return true;
}

bool is_blocked(const SensorView &sensor, const Config &config) {
    return std::any_of(config.sensor_blacklist.begin(), config.sensor_blacklist.end(),
                       [&](const SensorBlock &rule) { return block_matches(sensor, rule); });
}

void apply_vendor_replacement(SensorView &sensor, const Config &config) {
    if (config.sensor_global_vendor_replacement.empty()) return;
    if (config.sensor_vendor_keywords.empty()) return;

    for (const auto &keyword : config.sensor_vendor_keywords) {
        if (keyword.empty()) continue;
        sensor.name = replace_first_ci(sensor.name, keyword,
                                       config.sensor_global_vendor_replacement);
        sensor.vendor = replace_first_ci(sensor.vendor, keyword,
                                         config.sensor_global_vendor_replacement);
    }
}

bool override_matches(const SensorView &sensor, const SensorOverride &rule) {
    if (rule.match_type >= 0 && sensor.type != rule.match_type) return false;
    if (!rule.match_name_contains.empty() &&
        !contains_ci(sensor.name, rule.match_name_contains)) {
        return false;
    }
    if (!rule.match_vendor_contains.empty() &&
        !contains_ci(sensor.vendor, rule.match_vendor_contains)) {
        return false;
    }
    return true;
}

void apply_override(SensorView &sensor, const SensorOverride &rule) {
    if (!rule.new_name.empty()) sensor.name = rule.new_name;
    if (!rule.new_vendor.empty()) sensor.vendor = rule.new_vendor;
    if (rule.new_type >= 0) sensor.type = rule.new_type;
    if (rule.new_handle >= 0) sensor.handle = rule.new_handle;
}

void apply_overrides(SensorView &sensor, const Config &config) {
    for (const auto &rule : config.sensor_overrides) {
        if (override_matches(sensor, rule)) apply_override(sensor, rule);
    }
}

} // namespace

SensorPlan plan_sensor_list(const std::vector<SensorView> &input, const Config &config) {
    SensorPlan plan;
    if (!config.sensor_config_enabled) return plan;
    plan.applies = true;
    if (config.sensor_hide_all) return plan;

    plan.sensors.reserve(input.size() + config.sensor_injections.size());
    for (size_t index = 0; index < input.size(); ++index) {
        SensorView sensor = input[index];
        if (is_blocked(sensor, config)) continue;

        apply_vendor_replacement(sensor, config);
        apply_overrides(sensor, config);

        PlannedSensor planned;
        planned.source_index = index;
        planned.sensor = std::move(sensor);
        plan.sensors.push_back(std::move(planned));
    }

    for (const auto &entry : config.sensor_injections) {
        PlannedSensor planned;
        planned.sensor.type = entry.type;
        planned.sensor.handle = entry.handle;
        planned.sensor.name = entry.name;
        planned.sensor.vendor = entry.vendor;
        plan.sensors.push_back(std::move(planned));
    }

    return plan;
}

float round_sensor_value(float value, int level) {
    if (!std::isfinite(value)) return value;
    switch (level) {
        case 1: return static_cast<float>(std::round(static_cast<double>(value) * 10.0) / 10.0);
        case 2: return static_cast<float>(std::round(static_cast<double>(value) * 100.0) / 100.0);
        case 3: return std::roundf(value);
        default: return value;
    }
}

int precision_level_for_type(const Config &config, int32_t type) {
    for (const auto &rule : config.sensor_precision_rules) {
        if (rule.type == type) return rule.level;
    }
    return 0;
}

bool SensorPlan::is_identity_for(const std::vector<SensorView> &input) const {
    // A plan that does not apply is trivially a no-op; that is what makes a
    // disabled config inert instead of "hide everything".
    if (!applies) return true;
    if (sensors.size() != input.size()) return false;
    for (size_t index = 0; index < sensors.size(); ++index) {
        const PlannedSensor &entry = sensors[index];
        if (entry.source_index != index) return false;
        if (entry.sensor.type != input[index].type) return false;
        if (entry.sensor.handle != input[index].handle) return false;
        if (entry.sensor.name != input[index].name) return false;
        if (entry.sensor.vendor != input[index].vendor) return false;
    }
    return true;
}

} // namespace arirang

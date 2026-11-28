#include "status_policy.hpp"

#include <algorithm>
#include <array>

namespace arirang {
namespace status {
namespace {

// How many bytes the UTF-8 sequence starting at `lead` occupies, or 0 when the
// byte is not a valid lead.
size_t utf8_sequence_length(unsigned char lead) {
    if (lead < 0x80) return 1;
    if ((lead & 0xE0) == 0xC0) return 2;
    if ((lead & 0xF0) == 0xE0) return 3;
    if ((lead & 0xF8) == 0xF0) return 4;
    return 0;
}

struct KnownFeature {
    const char *name;
    // Component names this feature may report. The pair list is the whole
    // point: an unknown pair is dropped by the reader rather than rendered.
    std::array<const char *, 8> components;
};

// Kept in step with ConfigIds on the app side. "core" carries process-level
// components such as config loading and status writing.
constexpr std::array<KnownFeature, 13> kKnownFeatures{{
    {"core", {"activation", "config_load", "runtime_config", "status_write", nullptr, nullptr, nullptr, nullptr}},
    {"device_info", {"build_fields", "property_reads", nullptr, nullptr, nullptr, nullptr, nullptr, nullptr}},
    {"unique_identifier", {"drm_hook", "drm_stage", "settings_hooks", "gms_hooks", "property_reads", nullptr, nullptr, nullptr}},
    {"sim", {"telephony_hooks", "property_writes", "property_reads", nullptr, nullptr, nullptr, nullptr, nullptr}},
    {"wifi", {"service_hooks", nullptr, nullptr, nullptr, nullptr, nullptr, nullptr, nullptr}},
    {"bluetooth", {"manager_hooks", nullptr, nullptr, nullptr, nullptr, nullptr, nullptr, nullptr}},
    {"location", {"provider_hooks", nullptr, nullptr, nullptr, nullptr, nullptr, nullptr, nullptr}},
    {"package_list", {"visibility_hooks", nullptr, nullptr, nullptr, nullptr, nullptr, nullptr, nullptr}},
    {"sensor", {"sensor_list", "sensor_precision", nullptr, nullptr, nullptr, nullptr, nullptr, nullptr}},
    {"vpn_status", {"network_hooks", nullptr, nullptr, nullptr, nullptr, nullptr, nullptr, nullptr}},
    {"system_setting", {"time_zone", "locale", nullptr, nullptr, nullptr, nullptr, nullptr, nullptr}},
    {"clipboard", {"access_hooks", nullptr, nullptr, nullptr, nullptr, nullptr, nullptr, nullptr}},
    {"hook_log", {"log_switches", nullptr, nullptr, nullptr, nullptr, nullptr, nullptr, nullptr}},
}};

const KnownFeature *find_feature(const std::string &feature) {
    for (const auto &known : kKnownFeatures) {
        if (feature == known.name) return &known;
    }
    return nullptr;
}

} // namespace

const char *layer_name(StatusLayer layer) {
    switch (layer) {
        case StatusLayer::kNative: return "native";
        case StatusLayer::kXposed: return "xposed";
        case StatusLayer::kShell: return "shell";
        case StatusLayer::kDrm: return "drm";
    }
    return "";
}

bool parse_layer(const std::string &name, StatusLayer *out) {
    if (out == nullptr) return false;
    if (name == "native") { *out = StatusLayer::kNative; return true; }
    if (name == "xposed") { *out = StatusLayer::kXposed; return true; }
    if (name == "shell") { *out = StatusLayer::kShell; return true; }
    if (name == "drm") { *out = StatusLayer::kDrm; return true; }
    return false;
}

const char *state_name(StatusState state) {
    switch (state) {
        case StatusState::kOk: return "ok";
        case StatusState::kDegraded: return "degraded";
        case StatusState::kFailed: return "failed";
        case StatusState::kSkipped: return "skipped";
        case StatusState::kUnknown: return "unknown";
    }
    return "unknown";
}

bool parse_state(const std::string &name, StatusState *out) {
    if (out == nullptr) return false;
    if (name == "ok") { *out = StatusState::kOk; return true; }
    if (name == "degraded") { *out = StatusState::kDegraded; return true; }
    if (name == "failed") { *out = StatusState::kFailed; return true; }
    if (name == "skipped") { *out = StatusState::kSkipped; return true; }
    if (name == "unknown") { *out = StatusState::kUnknown; return true; }
    return false;
}

StatusState worst(StatusState a, StatusState b) {
    return static_cast<StatusState>(std::min(static_cast<int>(a), static_cast<int>(b)));
}

StatusState state_from_counts(int32_t attempted, int32_t failed, int32_t degraded) {
    if (attempted <= 0) return StatusState::kSkipped;
    if (failed > 0) return StatusState::kFailed;
    if (degraded > 0) return StatusState::kDegraded;
    return StatusState::kOk;
}

bool is_known_feature(const std::string &feature) { return find_feature(feature) != nullptr; }

bool is_known_component(const std::string &feature, const std::string &component) {
    const KnownFeature *known = find_feature(feature);
    if (known == nullptr) return false;
    for (const char *name : known->components) {
        if (name != nullptr && component == name) return true;
    }
    return false;
}

bool is_valid_producer(const std::string &producer) {
    if (producer.empty() || producer.size() > 32) return false;
    const unsigned char first = static_cast<unsigned char>(producer[0]);
    if (first < 'a' || first > 'z') return false;
    for (char c : producer) {
        const unsigned char value = static_cast<unsigned char>(c);
        const bool allowed = (value >= 'a' && value <= 'z') || (value >= '0' && value <= '9') ||
                             value == '_' || value == '.' || value == '-';
        if (!allowed) return false;
    }
    return true;
}

StatusBoot boot_identity(const std::string &boot_id, int64_t wall_ms, int64_t elapsed_ms) {
    StatusBoot boot;
    if (!boot_id.empty()) {
        boot.id = sanitize_text(boot_id, status_limits::kMaxStringBytes);
        boot.from_boot_id = true;
        return boot;
    }
    // Same derivation on both sides: the wall-clock instant the device booted,
    // floored to the minute so two processes sampling a few hundred ms apart
    // still agree.
    int64_t boot_ms = wall_ms - elapsed_ms;
    if (boot_ms < 0) boot_ms = 0;
    boot.id = "clock-" + std::to_string(boot_ms / 60000);
    boot.from_boot_id = false;
    return boot;
}

std::string sanitize_text(const std::string &value, size_t max_bytes) {
    std::string out;
    out.reserve(std::min(value.size(), max_bytes));
    size_t index = 0;
    while (index < value.size()) {
        const unsigned char lead = static_cast<unsigned char>(value[index]);
        size_t length = utf8_sequence_length(lead);
        if (length == 0 || index + length > value.size()) {
            // Not a valid sequence: keep one replacement byte so the result is
            // still valid UTF-8 and the length accounting stays honest.
            if (out.size() + 1 > max_bytes) break;
            out.push_back('?');
            ++index;
            continue;
        }
        if (out.size() + length > max_bytes) break;
        if (length == 1 && (lead < 0x20 || lead == 0x7f)) {
            out.push_back(' ');
        } else {
            out.append(value, index, length);
        }
        index += length;
    }
    return out;
}

std::string sanitize_tail(const std::string &value, size_t max_bytes) {
    if (value.size() <= max_bytes) return sanitize_text(value, max_bytes);
    size_t start = value.size() - max_bytes;
    // Move forward to the next UTF-8 code-point boundary so the tail is not a
    // broken sequence.
    while (start < value.size() &&
           (static_cast<unsigned char>(value[start]) & 0xC0) == 0x80) {
        ++start;
    }
    return sanitize_text(value.substr(start), max_bytes);
}

} // namespace status
} // namespace arirang

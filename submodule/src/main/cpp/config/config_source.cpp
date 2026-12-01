#include "config_source.hpp"

#include "arirang_build_config.hpp"
#include "io_utils.hpp"

#include <string>

namespace arirang {
namespace {

// Read order follows the boot sequence: DE exists before unlock, CE only
// after it, and the root-staged copy serves privileged domains (like radio)
// that cannot read app_data_file across SELinux MLS boundaries.
struct ConfigPath {
    const char *path;
    const char *label;
};

constexpr ConfigPath kConfigPaths[] = {
    {kConfigPathDe, "disk:de"},
    {kConfigPathCe, "disk:ce"},
    {kConfigPathStaged, "disk:staged"},
};

} // namespace

ConfigPayload read_config_payload_from_disk() {
    for (const auto &candidate : kConfigPaths) {
        std::string bytes;
        if (read_file_checked(candidate.path, ConfigLimits::kMaxConfigBytes, &bytes) !=
            FileReadStatus::kOk) {
            continue;
        }
        if (!bytes.empty()) return ConfigPayload{std::move(bytes), candidate.label};
    }
    return {};
}

LoadedConfig load_config_from_payload(ConfigPayload payload) {
    LoadedConfig loaded;
    if (payload.empty()) return loaded;

    ParsedConfig parsed = parse_config_json(payload.bytes);
    loaded.config = std::move(parsed.config);
    loaded.error = parsed.error;
    if (parsed.ok()) loaded.source = std::move(payload.source);
    return loaded;
}

LoadedConfig load_config_from_disk() {
    return load_config_from_payload(read_config_payload_from_disk());
}

} // namespace arirang

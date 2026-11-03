#include "config_source.hpp"

#include "arirang_build_config.hpp"
#include "companion_protocol.hpp"
#include "fd_guard.hpp"
#include "io_utils.hpp"
#include "logging.hpp"

#include <sys/socket.h>
#include <sys/time.h>

#include <string>

namespace arirang {
namespace {

// Read order follows the boot sequence: DE exists before unlock, CE only
// after it.
struct ConfigPath {
    const char *path;
    const char *label;
};

constexpr ConfigPath kConfigPaths[] = {
    {kConfigPathDe, "disk:de"},
    {kConfigPathCe, "disk:ce"},
};

// The companion is a local socket in the module manager's context. Bound both
// directions so a wedged peer can never stall a specializing process.
constexpr suseconds_t kCompanionTimeoutMicros = 250000;

bool configure_socket_timeout(int fd) {
    timeval timeout{};
    timeout.tv_usec = kCompanionTimeoutMicros;
    return setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout)) == 0 &&
           setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout)) == 0;
}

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

LoadedConfig load_config_from_companion(zygisk::Api *api) {
    if (api == nullptr) return {};

    const int fd = api->connectCompanion();
    if (fd < 0) {
        log_warn("connectCompanion failed; using defaults");
        return {};
    }
    ScopedFd connection(fd);
    if (!configure_socket_timeout(fd)) {
        log_warn("failed to configure companion socket timeout");
        return {};
    }

    std::string payload;
    if (!companion::read_frame(fd, ConfigLimits::kMaxConfigBytes, &payload)) {
        log_warn("failed to read submodule config frame; using defaults");
        return {};
    }
    return load_config_from_payload(ConfigPayload{std::move(payload), "companion"});
}

} // namespace arirang

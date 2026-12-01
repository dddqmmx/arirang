#include "companion_client.hpp"

#include "companion_protocol.hpp"
#include "fd_guard.hpp"
#include "logging.hpp"

#include <sys/socket.h>
#include <sys/time.h>

#include <string>

namespace arirang {
namespace {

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

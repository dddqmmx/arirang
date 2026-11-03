#include "companion_service.hpp"

#include "companion_protocol.hpp"
#include "companion_response.hpp"
#include "config_source.hpp"
#include "fd_guard.hpp"
#include "logging.hpp"

#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>

namespace arirang {
namespace {

// The companion is a local socket in the module manager's context. Bound both
// directions so a wedged peer can never pin a companion thread.
constexpr suseconds_t kCompanionTimeoutMicros = 250000;

bool configure_socket_timeout(int fd) {
    timeval timeout{};
    timeout.tv_usec = kCompanionTimeoutMicros;
    return setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout)) == 0 &&
           setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout)) == 0;
}

// Peer identity from the kernel, never from anything the peer sent.
bool read_peer_uid(int fd, unsigned *uid) {
    ucred peer{};
    socklen_t peer_len = sizeof(peer);
    if (getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &peer, &peer_len) != 0 ||
        peer_len != sizeof(peer)) {
        log_warn("companion: failed to read SO_PEERCRED");
        return false;
    }
    *uid = peer.uid;
    return true;
}

} // namespace

void CompanionService::serve_connection(int fd) const {
    if (fd < 0) return;
    ScopedFd connection(fd);
    if (!configure_socket_timeout(fd)) return;

    unsigned peer_uid = 0;
    if (!read_peer_uid(fd, &peer_uid)) return;

    const PeerClass peer = classify_peer_uid(peer_uid, static_cast<unsigned>(getuid()));
    const CompanionResponse response =
        build_companion_response(peer, read_config_payload_from_disk().bytes);
    if (response.bytes.empty()) {
        log_warn(std::string("companion: serving no config (") +
                 config_error_name(response.error) + ")");
    }

    // A zero-length frame is the protocol's "no config" answer; callers fall
    // back to compiled-in defaults instead of blocking.
    if (!companion::write_frame(fd, response.bytes)) {
        log_warn("companion: failed to write config frame");
    }
}

void companion_handler(int fd) {
    // One value per connection: the service holds no state, so a test can
    // drive it with an arbitrary descriptor.
    const CompanionService service;
    service.serve_connection(fd);
}

} // namespace arirang

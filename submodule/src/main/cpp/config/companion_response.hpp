#pragma once

#include "config_parser.hpp"

#include <string>

namespace arirang {

// Authorization tier of a companion peer: how much of the config a response
// may contain.
enum class PeerClass {
    // Root / system_server / com.android.phone / the module's own uid. These
    // already legitimately consume the full config.
    kPrivileged,
    // Any other process. Gets the trimmed, secret-free timezone view only,
    // because it connects at specialize time purely to resolve its own
    // per-app time zone override.
    kUntrusted,
};

struct CompanionResponse {
    // Frame body. Empty means "no config": the protocol's zero-length answer,
    // which leaves the caller on compiled-in defaults.
    std::string bytes;
    // Why `bytes` is empty, for the one log line per connection.
    ConfigError error = ConfigError::kNone;
};

// Maps a uid to its tier. `own_uid` is the companion process's uid
// (getuid()); a peer running as the same uid is treated as privileged.
PeerClass classify_peer_uid(unsigned uid, unsigned own_uid);

// Builds the bytes the companion sends for one connection.
//
// `payload` is the document as the manager app wrote it. A privileged peer
// receives it unchanged, so nothing can drift between the app's schema and
// what the native layer receives. An untrusted peer receives a re-serialized
// timezone-only view, derived from the parsed model: identity fields
// (androidId/gaid/gsfId/widevineDrmId/serial) are structurally unrepresentable
// in that view.
CompanionResponse build_companion_response(PeerClass peer, const std::string &payload);

} // namespace arirang

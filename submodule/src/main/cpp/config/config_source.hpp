#pragma once

#include "config.hpp"
#include "config_parser.hpp"

#include <string>

namespace arirang {

struct LoadedConfig {
    Config config;
    ConfigError error = ConfigError::kNoSource;
    // Where the payload came from, for the one log line per process. Empty
    // when nothing was loaded.
    std::string source;

    bool ok() const { return error == ConfigError::kNone; }
};

struct ConfigPayload {
    // The document exactly as the manager app wrote it (or the companion
    // forwarded it), never a re-serialization.
    std::string bytes;
    // Human-readable origin, for logging only.
    std::string source;

    bool empty() const { return bytes.empty(); }
};

// Reads the raw config.json bytes from disk.
//
// Device-encrypted storage is available earlier during boot; credential-
// encrypted storage becomes available after user unlock. DE is tried first,
// followed by CE, and finally the root-staged read-only snapshot under
// /data/misc/arirang/config.json (used by com.android.phone, whose SELinux
// domain cannot read app-owned MLS-categorized directories).
ConfigPayload read_config_payload_from_disk();

// read_config_payload_from_disk() + parse. Preferred over the raw form for
// anything that acts on the config.
LoadedConfig load_config_from_disk();

// The parse step on its own, for callers that already hold a payload (the
// companion, tests).
LoadedConfig load_config_from_payload(ConfigPayload payload);

} // namespace arirang

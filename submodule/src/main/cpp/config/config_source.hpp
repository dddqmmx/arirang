#pragma once

#include "config.hpp"
#include "config_parser.hpp"
#include "zygisk.hpp"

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

// Reads the raw config.json bytes from the manager app's private directory.
//
// Device-encrypted storage is available earlier during boot; credential-
// encrypted storage becomes available after user unlock. DE is tried first so
// post-fs-data/service paths work before unlock, with CE as the fallback for
// older installs or manual debug copies.
ConfigPayload read_config_payload_from_disk();

// read_config_payload_from_disk() + parse. Preferred over the raw form for
// anything that acts on the config.
LoadedConfig load_config_from_disk();

// The parse step on its own, for callers that already hold a payload (the
// companion, tests).
LoadedConfig load_config_from_payload(ConfigPayload payload);

// Asks the Zygisk companion (in the module manager's context) for the config
// snapshot over the Zygisk socket, then parses it.
//
// A Zygisk module cannot assume it can open the app's private config files,
// which is exactly why this path exists. Ordinary app processes receive a
// trimmed, secret-free timezone view from the companion instead of the full
// config; see companion_service.hpp.
//
// `api` is only valid during the specialize callback that calls this. Nothing
// here retains it; see runtime_config.hpp.
LoadedConfig load_config_from_companion(zygisk::Api *api);

} // namespace arirang

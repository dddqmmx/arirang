#pragma once

#include "config.hpp"

#include <string>

namespace arirang {

// Why a config.json payload was rejected. Callers turn this into a log line;
// the parser itself never logs, so it stays testable on the host.
enum class ConfigError {
    kNone,
    kNoSource,       // no payload was supplied at all (adapter-level)
    kEmpty,          // zero-length payload: no config file was found
    kTooLarge,       // beyond ConfigLimits::kMaxConfigBytes
    kSyntax,         // not valid JSON, or not valid UTF-8
    kNotObject,      // root node is not a JSON object
    kTooDeep,        // nesting deeper than ConfigLimits::kMaxJsonDepth
    kLimitExceeded,  // an array/object longer than its bound
    kInvalidValue,   // a bounded scalar is oversized or contains NUL
    kAllocation,     // out of memory
};

struct ParsedConfig {
    // Always usable: on failure this is a default-constructed Config, never a
    // half-updated one, so a rejected payload can never leave a torn state.
    Config config;
    ConfigError error = ConfigError::kNone;

    bool ok() const { return error == ConfigError::kNone; }
};

// Parses the manager app's config.json into a Config.
//
// The parser is tolerant by design: unknown keys are ignored and a malformed
// value leaves that field's default in place, so the app and the native
// submodule can roll forward independently. It is strict only about the
// bounds in ConfigLimits, because those protect the hooked process.
ParsedConfig parse_config_json(const std::string &json);

// Short stable name for a ConfigError, used in log lines and test failures.
const char *config_error_name(ConfigError error);

} // namespace arirang

#pragma once

#include "config.hpp"

#include <cstddef>

namespace arirang {

enum class GetpropExecAction {
    // Not a getprop invocation, uses non-value flags (-T / -Z / unknown),
    // invalid argument count, spoofing disabled, or single-key query for a
    // property that is not spoofed.
    kPassthrough,
    // Single-key `getprop <key> [default]` where `<key>` is spoofed.
    // The caller writes the formatted replacement + '\n' to stdout and _exit(0).
    kSingleValue,
    // No-argument `getprop` dump where at least one property spoof is active.
    // The caller enumerates properties, applies format_property_replacement()
    // to each key, writes "[key]: [value]\n", and _exit(0).
    kDumpAll,
};

struct GetpropExecPlan {
    GetpropExecAction action = GetpropExecAction::kPassthrough;
    // Byte length written to `value_buf` (excluding NUL) when action == kSingleValue.
    size_t value_length = 0;
};

// Returns true when `config` activates at least one property spoofing rule.
bool has_any_property_spoof(const Config &config);

// Formats the spoofed value (string or integer, e.g. ro.build.date.utc) for
// `key` into `out_buf` (size `out_capacity`, always NUL-terminated when
// `out_capacity > 0`, clamped to `max_value_len` bytes).
// Async-signal-safe: allocates no heap memory and acquires no locks.
bool format_property_replacement(const Config &config,
                                 const char *key,
                                 char *out_buf,
                                 size_t out_capacity,
                                 size_t max_value_len,
                                 size_t *out_length);

// Classifies an execve(pathname, argv, envp) call for external `getprop`
// spoofing. Supports `/system/bin/getprop`, bare `getprop`, `toolbox getprop`,
// `toybox getprop`, symlink argv[0]="getprop", and `--` end-of-options.
// Async-signal-safe: allocates no heap memory and acquires no locks.
GetpropExecPlan plan_getprop_exec(const Config &config,
                                  const char *pathname,
                                  const char *const argv[],
                                  char *value_buf,
                                  size_t value_buf_capacity,
                                  size_t max_value_len);

} // namespace arirang

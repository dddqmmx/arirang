#pragma once

#include "config.hpp"

#include <string>

namespace arirang {

// Resolves the effective time zone id for `package_name`.
//
// Returns an empty string when the package must keep the real zone: the
// feature is disabled, the package has an explicit empty-string exemption, or
// no override applies and no global zone is set.
//
// Lookup order:
//   1. An entry in time_zone_by_package wins outright (an empty value is the
//      app's "exempt from the global" marker, not a missing entry).
//   2. Otherwise the package follows time_zone_global.
std::string resolve_timezone_for_package(const Config &config,
                                         const std::string &package_name);

// Validates a zone id against the same grammar the manager app enforces
// (SystemSettingPrefs.TIME_ZONE_ID: ^[A-Za-z][A-Za-z0-9_+/-]*$, max 64 chars).
//
// The size bound is tighter than the regex alone: the id must fit in a bionic
// property value WITH its NUL terminator, because that is where it is written.
// Anything else (e.g. "GMT+05:30") is rejected rather than degraded into a
// partial illusion.
bool is_valid_timezone_id(const std::string &id);

} // namespace arirang

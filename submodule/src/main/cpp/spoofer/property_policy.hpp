#pragma once

#include "config.hpp"

#include <cstdint>
#include <string>

namespace arirang {

// A replacement value for one property read.
struct PropertyReplacement {
    // Points into `config`; valid for as long as the config snapshot the
    // caller holds. Never null on a successful lookup.
    const std::string *text = nullptr;
    // Numeric replacement, used by property reads that return integers.
    int64_t number = 0;
};

// Maps a property name to the value the hooks should report.
//
// Handles the partition-scoped mirrors Android exposes for build identity
// (ro.product.<partition>.brand and friends), so an app cannot recover the
// original identity by reading the vendor/system/product variant.
//
// Returns false when the property is not spoofed, when the master `enabled`
// flag or the relevant section (device_info_enabled, unique_identifier_enabled)
// is off, or when the configured value is empty -- an empty string always means
// "leave the real value alone" for the scalars here.
bool property_replacement_for(const Config &config, const char *key,
                              PropertyReplacement *out);

// Integer-valued properties (currently only ro.build.date.utc, in seconds).
bool integer_property_replacement_for(const Config &config, const char *key,
                                      int64_t *out);

} // namespace arirang

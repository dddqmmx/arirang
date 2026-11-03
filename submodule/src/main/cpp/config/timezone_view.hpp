#pragma once

#include "config.hpp"

#include <string>

namespace arirang {

// Serializes the secret-free view of a config that ordinary app processes are
// allowed to fetch from the companion at specialize time.
//
// The view carries ONLY what the per-app time zone CoW needs (master enable
// flag, per-package map, global zone, version). Identity data --
// androidId/gaid/gsfId/widevineDrmId/serial -- is structurally unrepresentable
// here, so a future field cannot leak by being added to Config.
//
// Deriving the view from the parsed model (rather than from the raw JSON) is
// deliberate: there is exactly one interpreter of the wire schema, so the
// trimmed view can never drift from what the parser accepts.
std::string serialize_timezone_view(const Config &config);

} // namespace arirang

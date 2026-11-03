#pragma once

// The sensor visibility rules, expressed over plain data.
//
// This header is the module's testable interface: it knows the rule semantics
// (blacklist, global vendor replacement, per-sensor override, injection) but
// nothing about AOSP's Sensor/Vector, refcounting, or which process it runs
// in. The adapter in sensor_rules.cpp feeds it RealSensorSnapshot from a live
// Vector<Sensor> and writes the resulting plan back.

#include "config.hpp"

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace arirang {

// The fields a rule may read or rewrite. Everything else on a real Sensor
// (resolution, power, FIFO counts, UUID, ...) is untouched by the rules.
struct SensorView {
    int32_t type = 0;
    int32_t handle = 0;
    std::string name;
    std::string vendor;
};

struct PlannedSensor {
    // Index into the input list this entry was derived from, or kInjected for
    // a sensor the injection rules created.
    static constexpr size_t kInjected = static_cast<size_t>(-1);
    size_t source_index = kInjected;
    SensorView sensor;
};

// The complete outcome of applying the rules: what the visible list should be,
// and whether the rules applied at all.
//
// `applies` is separate from an empty `sensors` list on purpose. "Hide every
// sensor" and "spoofing is switched off" both produce no sensors, but they
// demand opposite actions from the caller: clear the live list versus leave it
// exactly as it is. Folding them into one empty vector is how a disabled
// config would silently hide the whole device.
struct SensorPlan {
    bool applies = false;
    std::vector<PlannedSensor> sensors;

    // True when applying this plan to `input` would change nothing, so the
    // caller can skip touching the live list entirely.
    bool is_identity_for(const std::vector<SensorView> &input) const;
};

// Computes the visible sensor list: kept sensors in input order (with any
// rewrites applied), followed by injected sensors.
//
// Semantics, in application order:
//   1. sensor_hide_all hides everything (`applies` is true, the list is empty).
//   2. Each blacklist rule hides a sensor when every constraint it specifies
//      matches; a rule with no constraint matches nothing.
//   3. sensor_global_vendor_replacement rewrites the first case-insensitive
//      occurrence of each keyword in both name and vendor. A no-op unless at
//      least one keyword is configured.
//   4. Each override rule matches on its specified constraints and replaces
//      only the fields it sets. Overrides see the values produced by step 3.
//   5. Injections are appended verbatim.
//
// When `config.sensor_config_enabled` is false the returned plan has
// `applies == false`; its `sensors` list must be ignored.
SensorPlan plan_sensor_list(const std::vector<SensorView> &input, const Config &config);

// Reduces the precision of one sensor sample channel.
//
// level 1 = one decimal place, level 2 = two decimal places, level 3 = integer
// only; any other level (including 0, the app's "original precision") returns
// the value untouched. Non-finite values (NaN/Inf) are also returned untouched:
// rounding them cannot make them less identifying, and hashing stability is
// not worth the special case.
float round_sensor_value(float value, int level);

// The precision level configured for `type`, or 0 when no rule matches.
int precision_level_for_type(const Config &config, int32_t type);

} // namespace arirang

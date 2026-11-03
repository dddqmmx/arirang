#include "harness.hpp"
#include "spoofer/sensor_policy.hpp"

#include <cmath>
#include <limits>
#include <string>
#include <vector>

using namespace arirang;

namespace {

SensorView sensor(int32_t type, const char *name, const char *vendor,
                  int32_t handle = 0) {
    SensorView view;
    view.type = type;
    view.handle = handle;
    view.name = name;
    view.vendor = vendor;
    return view;
}

Config sensor_config() {
    Config config;
    config.enabled = true;
    config.sensor_config_enabled = true;
    return config;
}

std::vector<std::string> names(const SensorPlan &plan) {
    std::vector<std::string> out;
    for (const auto &entry : plan.sensors) out.push_back(entry.sensor.name);
    return out;
}

const std::vector<SensorView> &default_list() {
    static const std::vector<SensorView> list = {
        sensor(1, "Accelerometer", "Bosch"),
        sensor(2, "Magnetic Field", "AKM"),
        sensor(4, "Gyroscope", "Bosch"),
        sensor(5, "Light", "Capella"),
    };
    return list;
}

} // namespace

ARIRANG_TEST(sensor_policy_disabled_config_is_inert_not_hide_everything) {
    const Config disabled;
    const SensorPlan plan = plan_sensor_list(default_list(), disabled);

    // "Spoofing is off" and "hide every sensor" both yield no sensors, but
    // demand opposite actions from the adapter. `applies` is what separates
    // them; an empty list alone would make a disabled config blank the device.
    EXPECT_FALSE(plan.applies);
    EXPECT_TRUE(plan.is_identity_for(default_list()));
}

ARIRANG_TEST(sensor_policy_hide_all_hides_everything) {
    Config config = sensor_config();
    config.sensor_hide_all = true;
    // Injected sensors are userspace fiction too; hiding all means none appear.
    config.sensor_injections.push_back(SensorInjection{"injected", "Generic", 2, 7});

    const SensorPlan plan = plan_sensor_list(default_list(), config);
    EXPECT_TRUE(plan.applies);
    EXPECT_TRUE(plan.sensors.empty());
    EXPECT_FALSE(plan.is_identity_for(default_list()));
}

ARIRANG_TEST(sensor_policy_passes_everything_through_unchanged) {
    Config config = sensor_config();
    const SensorPlan plan = plan_sensor_list(default_list(), config);

    EXPECT_TRUE(plan.applies);
    ASSERT_EQ(plan.sensors.size(), default_list().size());
    for (size_t i = 0; i < plan.sensors.size(); ++i) {
        EXPECT_EQ(plan.sensors[i].source_index, i);
        EXPECT_EQ(plan.sensors[i].sensor.name, default_list()[i].name);
        EXPECT_EQ(plan.sensors[i].sensor.vendor, default_list()[i].vendor);
        EXPECT_EQ(plan.sensors[i].sensor.type, default_list()[i].type);
    }
    EXPECT_TRUE(plan.is_identity_for(default_list()));
}

ARIRANG_TEST(sensor_policy_blacklist_requires_every_set_constraint) {
    Config config = sensor_config();
    SensorBlock rule;
    rule.type = 4;
    rule.name_contains = "GYRO";
    config.sensor_blacklist.push_back(rule);

    auto plan = plan_sensor_list(default_list(), config);
    EXPECT_EQ(names(plan).size(), size_t{3});

    // Same name, different type: the type constraint keeps it visible.
    config.sensor_blacklist.front().name_contains = "Accelerometer";
    config.sensor_blacklist.front().type = 4;
    plan = plan_sensor_list(default_list(), config);
    EXPECT_EQ(names(plan).size(), size_t{4});
}

ARIRANG_TEST(sensor_policy_blacklist_matching_is_case_insensitive) {
    Config config = sensor_config();
    SensorBlock rule;
    rule.vendor_contains = "bosch";
    config.sensor_blacklist.push_back(rule);

    const SensorPlan plan = plan_sensor_list(default_list(), config);
    EXPECT_EQ(names(plan).size(), size_t{2});
    EXPECT_EQ(names(plan)[0], std::string("Magnetic Field"));
    EXPECT_EQ(names(plan)[1], std::string("Light"));
}

ARIRANG_TEST(sensor_policy_empty_blacklist_rule_matches_nothing) {
    Config config = sensor_config();
    config.sensor_blacklist.push_back(SensorBlock{});

    // A rule with no constraint would otherwise match every sensor and hide
    // the whole list -- a config typo, not a request.
    EXPECT_EQ(plan_sensor_list(default_list(), config).sensors.size(), default_list().size());
}

ARIRANG_TEST(sensor_policy_negative_type_matches_any_type) {
    Config config = sensor_config();
    SensorBlock rule;
    rule.type = -1;
    rule.name_contains = "Light";
    config.sensor_blacklist.push_back(rule);

    const SensorPlan plan = plan_sensor_list(default_list(), config);
    EXPECT_EQ(names(plan).size(), size_t{3});
}

ARIRANG_TEST(sensor_policy_vendor_replacement_applies_to_keywords_only) {
    Config config = sensor_config();
    config.sensor_global_vendor_replacement = "Generic";
    config.sensor_vendor_keywords = {"Bosch"};

    const SensorPlan plan = plan_sensor_list(default_list(), config);
    ASSERT_EQ(plan.sensors.size(), size_t{4});
    EXPECT_EQ(plan.sensors[0].sensor.name, std::string("Accelerometer"));
    EXPECT_EQ(plan.sensors[0].sensor.vendor, std::string("Generic"));
    EXPECT_EQ(plan.sensors[2].sensor.vendor, std::string("Generic"));
    // Vendors that do not contain a keyword are untouched.
    EXPECT_EQ(plan.sensors[1].sensor.vendor, std::string("AKM"));
}

ARIRANG_TEST(sensor_policy_vendor_replacement_rewrites_name_substrings_too) {
    Config config = sensor_config();
    config.sensor_global_vendor_replacement = "Generic";
    config.sensor_vendor_keywords = {"bosch"};

    const SensorPlan plan = plan_sensor_list(default_list(), config);
    // The keyword is matched case-insensitively in the sensor NAME as well;
    // "Accelerometer" does not contain it, so the name survives.
    EXPECT_EQ(plan.sensors[0].sensor.name, std::string("Accelerometer"));
}

ARIRANG_TEST(sensor_policy_vendor_replacement_needs_both_replacement_and_keywords) {
    const auto baseline = plan_sensor_list(default_list(), sensor_config());

    Config only_replacement = sensor_config();
    only_replacement.sensor_global_vendor_replacement = "Generic";
    EXPECT_TRUE(plan_sensor_list(default_list(), only_replacement)
                    .is_identity_for(default_list()));
    (void)baseline;

    Config only_keywords = sensor_config();
    only_keywords.sensor_vendor_keywords = {"Bosch"};
    EXPECT_TRUE(plan_sensor_list(default_list(), only_keywords)
                    .is_identity_for(default_list()));
}

ARIRANG_TEST(sensor_policy_override_replaces_only_the_fields_it_sets) {
    Config config = sensor_config();
    SensorOverride rule;
    rule.match_type = 4;
    rule.new_name = "gyroscope";
    config.sensor_overrides.push_back(rule);

    const SensorPlan plan = plan_sensor_list(default_list(), config);
    ASSERT_EQ(plan.sensors.size(), size_t{4});
    EXPECT_EQ(plan.sensors[2].sensor.name, std::string("gyroscope"));
    // Unset fields keep the original values.
    EXPECT_EQ(plan.sensors[2].sensor.vendor, std::string("Bosch"));
    EXPECT_EQ(plan.sensors[2].sensor.handle, 0);
}

ARIRANG_TEST(sensor_policy_override_can_rewrite_type_and_handle) {
    Config config = sensor_config();
    SensorOverride rule;
    rule.match_name_contains = "Gyro";
    rule.new_type = 99;
    rule.new_handle = 1234;
    config.sensor_overrides.push_back(rule);

    const SensorPlan plan = plan_sensor_list(default_list(), config);
    ASSERT_EQ(plan.sensors.size(), size_t{4});
    EXPECT_EQ(plan.sensors[2].sensor.type, 99);
    EXPECT_EQ(plan.sensors[2].sensor.handle, 1234);
}

ARIRANG_TEST(sensor_policy_overrides_stack_in_order) {
    Config config = sensor_config();
    SensorOverride rename;
    rename.match_type = 4;
    rename.new_name = "step-one";
    SensorOverride retype;
    retype.match_name_contains = "step-one";
    retype.new_vendor = "Generic";
    config.sensor_overrides.push_back(rename);
    config.sensor_overrides.push_back(retype);

    // The second rule matches the name the first rule produced, so rule order
    // is observable and must be preserved.
    const SensorPlan plan = plan_sensor_list(default_list(), config);
    ASSERT_EQ(plan.sensors.size(), size_t{4});
    EXPECT_EQ(plan.sensors[2].sensor.name, std::string("step-one"));
    EXPECT_EQ(plan.sensors[2].sensor.vendor, std::string("Generic"));
}

ARIRANG_TEST(sensor_policy_overrides_run_after_vendor_replacement) {
    Config config = sensor_config();
    config.sensor_global_vendor_replacement = "Generic";
    config.sensor_vendor_keywords = {"Bosch"};
    SensorOverride rule;
    rule.match_vendor_contains = "generic";
    rule.new_name = "matched-after-replacement";
    config.sensor_overrides.push_back(rule);

    const SensorPlan plan = plan_sensor_list(default_list(), config);
    ASSERT_EQ(plan.sensors.size(), size_t{4});
    EXPECT_EQ(plan.sensors[0].sensor.name, std::string("matched-after-replacement"));
    EXPECT_EQ(plan.sensors[2].sensor.name, std::string("matched-after-replacement"));
    EXPECT_EQ(plan.sensors[1].sensor.name, std::string("Magnetic Field"));
}

ARIRANG_TEST(sensor_policy_injections_are_appended_with_a_sentinel_index) {
    Config config = sensor_config();
    config.sensor_injections.push_back(SensorInjection{"virtual", "Generic", 2, 77});

    const SensorPlan plan = plan_sensor_list(default_list(), config);
    ASSERT_EQ(plan.sensors.size(), default_list().size() + 1);
    const PlannedSensor &injected = plan.sensors.back();
    EXPECT_EQ(injected.source_index, PlannedSensor::kInjected);
    EXPECT_EQ(injected.sensor.name, std::string("virtual"));
    EXPECT_EQ(injected.sensor.vendor, std::string("Generic"));
    EXPECT_EQ(injected.sensor.type, 2);
    EXPECT_EQ(injected.sensor.handle, 77);
}

ARIRANG_TEST(sensor_policy_blacklisted_sensors_are_not_rewritten) {
    Config config = sensor_config();
    config.sensor_blacklist.push_back(SensorBlock{-1, "Gyroscope", ""});
    SensorOverride rule;
    rule.match_type = 4;
    rule.new_name = "should-not-appear";
    config.sensor_overrides.push_back(rule);

    // A hidden sensor never reaches the rewrite stage, so the plan cannot show
    // a name that is not in the result anyway -- but the plan must not contain
    // two entries for it either.
    const SensorPlan plan = plan_sensor_list(default_list(), config);
    ASSERT_EQ(plan.sensors.size(), size_t{3});
    for (const auto &entry : plan.sensors) {
        EXPECT_NE(entry.sensor.name, std::string("should-not-appear"));
    }
}

ARIRANG_TEST(sensor_policy_plan_is_identity_detects_any_change) {
    Config config = sensor_config();
    EXPECT_TRUE(plan_sensor_list(default_list(), config).is_identity_for(default_list()));

    config.sensor_hide_all = true;
    EXPECT_FALSE(plan_sensor_list(default_list(), config).is_identity_for(default_list()));

    Config with_injection = sensor_config();
    with_injection.sensor_injections.push_back(SensorInjection{"x", "y", 1, 1});
    EXPECT_FALSE(plan_sensor_list(default_list(), with_injection)
                     .is_identity_for(default_list()));
}

ARIRANG_TEST(sensor_precision_levels_round_as_documented) {
    EXPECT_EQ(round_sensor_value(1.23456f, 1), 1.2f);
    EXPECT_EQ(round_sensor_value(1.23456f, 2), 1.23f);
    EXPECT_EQ(round_sensor_value(1.7f, 3), 2.0f);
    EXPECT_EQ(round_sensor_value(-1.7f, 3), -2.0f);

    // Level 0 is the app's "original precision" sentinel.
    EXPECT_EQ(round_sensor_value(1.23456f, 0), 1.23456f);
    EXPECT_EQ(round_sensor_value(1.23456f, -1), 1.23456f);
    EXPECT_EQ(round_sensor_value(1.23456f, 4), 1.23456f);
}

ARIRANG_TEST(sensor_precision_leaves_non_finite_values_alone) {
    const float nan_value = std::nanf("");
    EXPECT_TRUE(std::isnan(round_sensor_value(nan_value, 1)));

    const float infinity = std::numeric_limits<float>::infinity();
    EXPECT_EQ(round_sensor_value(infinity, 3), infinity);
    EXPECT_EQ(round_sensor_value(-infinity, 1), -infinity);
}

ARIRANG_TEST(sensor_precision_lookup_uses_the_first_matching_rule) {
    Config config = sensor_config();
    config.sensor_precision_rules.push_back(SensorPrecision{1, 1});
    config.sensor_precision_rules.push_back(SensorPrecision{1, 3});

    EXPECT_EQ(precision_level_for_type(config, 1), 1);
    EXPECT_EQ(precision_level_for_type(config, 4), 0);
}

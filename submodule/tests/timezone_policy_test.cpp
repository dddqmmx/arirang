#include "harness.hpp"
#include "spoofer/timezone_policy.hpp"

#include <string>

using namespace arirang;

namespace {

Config timezone_config() {
    Config config;
    config.enabled = true;
    config.per_app_time_zone_enabled = true;
    config.system_setting_enabled = true;
    config.time_zone_global = "Asia/Shanghai";
    config.time_zone_by_package = {
        {"com.example.override", "America/New_York"},
        {"com.example.optout", ""},
    };
    return config;
}

} // namespace

ARIRANG_TEST(timezone_policy_package_override_wins_over_the_global_zone) {
    const Config config = timezone_config();
    EXPECT_EQ(resolve_timezone_for_package(config, "com.example.override"),
              std::string("America/New_York"));
}

ARIRANG_TEST(timezone_policy_absent_package_follows_the_global_zone) {
    const Config config = timezone_config();
    EXPECT_EQ(resolve_timezone_for_package(config, "com.example.other"),
              std::string("Asia/Shanghai"));
}

ARIRANG_TEST(timezone_policy_empty_entry_is_an_explicit_exemption) {
    const Config config = timezone_config();
    // An empty map entry must NOT fall through to the global zone: it is the
    // app's way of saying "this package keeps the real zone".
    EXPECT_EQ(resolve_timezone_for_package(config, "com.example.optout"), std::string(""));
}

ARIRANG_TEST(timezone_policy_global_feature_flag_gates_everything) {
    Config config = timezone_config();
    config.system_setting_enabled = false;
    EXPECT_EQ(resolve_timezone_for_package(config, "com.example.override"), std::string(""));
    EXPECT_EQ(resolve_timezone_for_package(config, "com.example.other"), std::string(""));

    config = timezone_config();
    config.per_app_time_zone_enabled = false;
    EXPECT_EQ(resolve_timezone_for_package(config, "com.example.override"), std::string(""));
    EXPECT_EQ(resolve_timezone_for_package(config, "com.example.other"), std::string(""));

    config = timezone_config();
    config.enabled = false;
    EXPECT_EQ(resolve_timezone_for_package(config, "com.example.override"), std::string(""));
}

ARIRANG_TEST(timezone_policy_missing_global_zone_means_no_change) {
    Config config = timezone_config();
    config.time_zone_global.clear();
    EXPECT_EQ(resolve_timezone_for_package(config, "com.example.other"), std::string(""));
    // An explicit per-package override still applies without a global default.
    EXPECT_EQ(resolve_timezone_for_package(config, "com.example.override"),
              std::string("America/New_York"));
}

ARIRANG_TEST(timezone_policy_accepts_real_zone_ids) {
    const char *const valid[] = {
        "UTC",       "Asia/Shanghai", "America/Argentina/Buenos_Aires",
        "GMT+05:30", // rejected below: ':' is not in the grammar
        "Etc/GMT+5", "Europe/Isle_of_Man",
    };
    EXPECT_TRUE(is_valid_timezone_id(valid[0]));
    EXPECT_TRUE(is_valid_timezone_id(valid[1]));
    EXPECT_TRUE(is_valid_timezone_id(valid[2]));
    EXPECT_TRUE(is_valid_timezone_id(valid[4]));
    EXPECT_TRUE(is_valid_timezone_id(valid[5]));
    // A Java-style raw offset is not a zone id and must be rejected rather
    // than written into the property area.
    EXPECT_FALSE(is_valid_timezone_id(valid[3]));
}

ARIRANG_TEST(timezone_policy_rejects_ids_that_cannot_be_written_safely) {
    EXPECT_FALSE(is_valid_timezone_id(""));
    // 64 characters is the app's limit; anything longer cannot round-trip.
    EXPECT_TRUE(is_valid_timezone_id(std::string(64, 'a')));
    EXPECT_FALSE(is_valid_timezone_id(std::string(65, 'a')));
    // The property value bound (92 bytes with terminator) is looser than the
    // 64-character id bound, so the id bound is what actually applies.
    EXPECT_FALSE(is_valid_timezone_id(std::string(91, 'a')));
}

ARIRANG_TEST(timezone_policy_requires_a_leading_letter) {
    EXPECT_FALSE(is_valid_timezone_id("1Asia/Shanghai"));
    EXPECT_FALSE(is_valid_timezone_id("_Asia/Shanghai"));
    EXPECT_FALSE(is_valid_timezone_id("-Asia/Shanghai"));
    EXPECT_FALSE(is_valid_timezone_id("/Asia/Shanghai"));
}

ARIRANG_TEST(timezone_policy_rejects_characters_outside_the_grammar) {
    const char *const invalid[] = {
        "Asia Shanghai", "Asia\\Shanghai", "Asia.Shanghai", "Asia/Shanghai\n",
        "Asia/Shanghai;rm", "../etc/passwd",
    };
    for (const char *id : invalid) {
        EXPECT_FALSE(is_valid_timezone_id(id));
    }
}

#include "harness.hpp"
#include "config/config_parser.hpp"

#include <limits>
#include <string>

using namespace arirang;

namespace {

// A config.json as the manager app writes it, trimmed to the fields the native
// layer consumes.
std::string representative_document() {
    return R"({
        "version": 1724191800000,
        "enabled": true,
        "deviceInfoEnabled": true,
        "buildBrand": "google",
        "buildModel": "Pixel 8 Pro",
        "buildFingerprint": "google/husky/husky:16/CP1A.260505.005/15081906:user/release-keys",
        "buildTime": 1774392233000,
        "uniqueIdentifierEnabled": true,
        "androidId": "0123456789abcdef",
        "widevineDrmId": "00112233445566778899aabbccddeeff",
        "serial": "SN0000000001",
        "gsmSimOperatorIsoCountry": "kp,",
        "gsmOperatorNumeric": "46705,",
        "globalConfigVersion": 9,
        "deviceInfoConfigVersion": 10,
        "simConfigVersion": 11,
        "uniqueIdentifierConfigVersion": 12,
        "bluetoothConfigVersion": 14,
        "packageListConfigVersion": 15,
        "perAppTimeZoneEnabled": true,
        "systemSettingEnabled": true,
        "timeZoneGlobal": "Asia/Shanghai",
        "timeZoneByPackage": {"com.example.app": "America/New_York", "com.example.optout": ""},
        "systemSettingConfigVersion": 13,
        "sensorConfigEnabled": true,
        "sensorHideAll": false,
        "sensorGlobalVendorReplacement": "Generic",
        "sensorVendorKeywords": ["Acme", "InvenSense"],
        "sensorBlacklist": [
            {"type": 1, "nameContains": "accelerometer"},
            {"vendorContains": "InvenSense"}
        ],
        "sensorOverrides": [
            {"matchType": 4, "newName": "gyroscope", "newVendor": "Generic", "newType": 4, "newHandle": 9}
        ],
        "sensorInjections": [
            {"name": "injected", "vendor": "Generic", "type": 2, "handle": 42}
        ],
        "sensorPrecisionRules": [
            {"type": 1, "level": 2},
            {"type": 4, "level": 0},
            {"type": 5, "level": 9},
            {"type": -1, "level": 3}
        ],
        "sensorConfigVersion": 14
    })";
}

} // namespace

ARIRANG_TEST(parser_accepts_a_representative_document) {
    const ParsedConfig parsed = parse_config_json(representative_document());
    ASSERT_TRUE(parsed.ok());
    EXPECT_EQ(config_error_name(parsed.error), std::string("none"));

    const Config &config = parsed.config;
    EXPECT_TRUE(config.enabled);
    EXPECT_TRUE(config.device_info_enabled);
    EXPECT_EQ(config.build_model, std::string("Pixel 8 Pro"));
    EXPECT_EQ(config.build_time, 1774392233000LL);

    EXPECT_TRUE(config.unique_identifier_enabled);
    EXPECT_EQ(config.android_id, std::string("0123456789abcdef"));
    EXPECT_EQ(config.widevine_id, std::string("00112233445566778899aabbccddeeff"));
    EXPECT_EQ(config.serial, std::string("SN0000000001"));

    EXPECT_EQ(config.gsm_sim_operator_iso_country, std::string("kp,"));
    EXPECT_EQ(config.gsm_operator_numeric, std::string("46705,"));

    // The document version and every per-section version the app emits are
    // read so the runtime-status document can report which snapshot this
    // process is serving.
    EXPECT_EQ(config.document_version, 1724191800000LL);
    EXPECT_EQ(config.global_config_version, 9LL);
    EXPECT_EQ(config.device_info_config_version, 10LL);
    EXPECT_EQ(config.sim_config_version, 11LL);
    EXPECT_EQ(config.unique_identifier_config_version, 12LL);
    EXPECT_EQ(config.bluetooth_config_version, 14LL);
    EXPECT_EQ(config.package_list_config_version, 15LL);

    EXPECT_TRUE(config.per_app_time_zone_enabled);
    EXPECT_TRUE(config.system_setting_enabled);
    EXPECT_EQ(config.time_zone_global, std::string("Asia/Shanghai"));
    EXPECT_EQ(config.time_zone_by_package.size(), size_t{2});
    EXPECT_EQ(config.time_zone_by_package.at("com.example.app"), std::string("America/New_York"));
    // An explicit empty entry is the app's "exempt from the global" marker and
    // must survive parsing as such, not be dropped as if it were absent.
    EXPECT_EQ(config.time_zone_by_package.at("com.example.optout"), std::string(""));

    EXPECT_TRUE(config.sensor_config_enabled);
    EXPECT_EQ(config.sensor_vendor_keywords.size(), size_t{2});
    EXPECT_EQ(config.sensor_vendor_keywords[0], std::string("Acme"));
    EXPECT_EQ(config.sensor_blacklist.size(), size_t{2});
    EXPECT_EQ(config.sensor_blacklist[0].type, 1);
    EXPECT_EQ(config.sensor_blacklist[1].vendor_contains, std::string("InvenSense"));
    EXPECT_EQ(config.sensor_overrides.size(), size_t{1});
    EXPECT_EQ(config.sensor_overrides[0].new_handle, 9);
    EXPECT_EQ(config.sensor_injections.size(), size_t{1});
    EXPECT_EQ(config.sensor_injections[0].handle, 42);
}

ARIRANG_TEST(parser_drops_precision_rules_outside_the_documented_levels) {
    const ParsedConfig parsed = parse_config_json(representative_document());
    ASSERT_TRUE(parsed.ok());

    // Level 0 is "original precision" and is never written by the app; levels
    // above 3 and negative types are not part of the contract either. Only the
    // valid rule must survive, so the engine has exactly one meaning per level.
    ASSERT_EQ(parsed.config.sensor_precision_rules.size(), size_t{1});
    EXPECT_EQ(parsed.config.sensor_precision_rules[0].type, 1);
    EXPECT_EQ(parsed.config.sensor_precision_rules[0].level, 2);
}

ARIRANG_TEST(parser_defaults_match_the_app_default_preset) {
    // A rejected config leaves the native layer on compiled-in defaults, which
    // must describe the same phone the app's DevicePresetCatalog does. They
    // drifted once already (caiman vs husky), so this pins them together.
    const ParsedConfig parsed = parse_config_json("{}");
    ASSERT_TRUE(parsed.ok());

    const Config &config = parsed.config;
    EXPECT_FALSE(config.enabled);
    EXPECT_FALSE(config.device_info_enabled);
    EXPECT_FALSE(config.per_app_time_zone_enabled);
    EXPECT_EQ(config.build_brand, std::string("google"));
    EXPECT_EQ(config.build_manufacturer, std::string("Google"));
    EXPECT_EQ(config.build_model, std::string("Pixel 8 Pro"));
    EXPECT_EQ(config.build_device, std::string("husky"));
    EXPECT_EQ(config.build_fingerprint,
              std::string("google/husky/husky:16/CP1A.260505.005/15081906:user/release-keys"));
    EXPECT_EQ(config.build_id, std::string("CP1A.260505.005"));
    EXPECT_EQ(config.build_display, std::string("CP1A.260505.005"));
    EXPECT_EQ(config.build_host, std::string("184aed4401b2"));
    EXPECT_EQ(config.build_time, 1774392233000LL);
}

ARIRANG_TEST(parser_rejects_the_documented_failure_classes) {
    EXPECT_EQ(parse_config_json("").error, ConfigError::kEmpty);

    const std::string oversized(ConfigLimits::kMaxConfigBytes + 1, ' ');
    EXPECT_EQ(parse_config_json(oversized).error, ConfigError::kTooLarge);

    EXPECT_EQ(parse_config_json("{").error, ConfigError::kSyntax);
    EXPECT_EQ(parse_config_json("[]").error, ConfigError::kNotObject);
    EXPECT_EQ(parse_config_json("\"text\"").error, ConfigError::kNotObject);
}

ARIRANG_TEST(parser_rejects_nesting_deeper_than_the_limit) {
    std::string deep = "{\"a\":";
    for (int i = 0; i < ConfigLimits::kMaxJsonDepth + 4; ++i) deep += "[";
    deep += "1";
    for (int i = 0; i < ConfigLimits::kMaxJsonDepth + 4; ++i) deep += "]";
    deep += "}";

    EXPECT_EQ(parse_config_json(deep).error, ConfigError::kTooDeep);
}

ARIRANG_TEST(parser_fails_closed_on_an_oversized_bounded_scalar) {
    const std::string too_long(ConfigLimits::kMaxScalarStringBytes + 1, 'x');
    const std::string document = "{\"enabled\": true, \"buildModel\": \"" + too_long + "\"}";

    // The whole payload is rejected rather than the single field being
    // dropped: a partially-applied config would describe an inconsistent
    // device (some fields new, some stale).
    const ParsedConfig parsed = parse_config_json(document);
    EXPECT_EQ(parsed.error, ConfigError::kInvalidValue);
    EXPECT_FALSE(parsed.config.enabled);
}

ARIRANG_TEST(parser_rejects_embedded_nul_bytes_in_strings) {
    std::string document = "{\"buildModel\": \"a";
    document += '\0';
    document += "b\"}";

    // A raw NUL is not valid JSON, and the escape form decodes to one. Both
    // must be refused: a truncated C string in a build field would make the
    // native and Java layers disagree about the device.
    EXPECT_FALSE(parse_config_json(document).ok());
    EXPECT_EQ(parse_config_json(R"({"buildModel": "a\u0000b"})").error,
              ConfigError::kInvalidValue);
}

ARIRANG_TEST(parser_is_tolerant_of_unknown_keys_and_wrong_types) {
    const ParsedConfig parsed = parse_config_json(R"({
        "enabled": true,
        "futureKeyThisModuleDoesNotKnow": {"nested": [1, 2, 3]},
        "buildModel": 12345,
        "buildBrand": true,
        "sensorBlacklist": "not-an-array"
    })");
    ASSERT_TRUE(parsed.ok());

    // The valid key applies; malformed values keep their defaults instead of
    // failing the whole document, so app and module can roll forward apart.
    EXPECT_TRUE(parsed.config.enabled);
    EXPECT_EQ(parsed.config.build_model, std::string("Pixel 8 Pro"));
    EXPECT_EQ(parsed.config.build_brand, std::string("google"));
    EXPECT_TRUE(parsed.config.sensor_blacklist.empty());
}

ARIRANG_TEST(parser_bounds_array_and_map_sizes) {
    std::string too_many_rules = "{\"sensorBlacklist\":[";
    for (size_t i = 0; i <= ConfigLimits::kMaxRuleEntries; ++i) {
        if (i != 0) too_many_rules += ",";
        too_many_rules += "{\"type\":1}";
    }
    too_many_rules += "]}";

    const ParsedConfig rules = parse_config_json(too_many_rules);
    EXPECT_EQ(rules.error, ConfigError::kLimitExceeded);

    std::string too_many_packages = "{\"timeZoneByPackage\":{";
    for (size_t i = 0; i <= ConfigLimits::kMaxPackageEntries; ++i) {
        if (i != 0) too_many_packages += ",";
        too_many_packages += "\"p" + std::to_string(i) + "\":\"UTC\"";
    }
    too_many_packages += "}}";
    // The 64 KiB byte limit trips first for this shape; either way the payload
    // must be rejected rather than accepted half-parsed.
    const ParsedConfig packages = parse_config_json(too_many_packages);
    EXPECT_FALSE(packages.ok());
}

ARIRANG_TEST(parser_accepts_boundaries_exactly_at_the_limit) {
    std::string document = "{\"sensorBlacklist\":[";
    for (size_t i = 0; i < ConfigLimits::kMaxRuleEntries; ++i) {
        if (i != 0) document += ",";
        document += "{\"type\":1}";
    }
    document += "]}";

    const ParsedConfig parsed = parse_config_json(document);
    ASSERT_TRUE(parsed.ok());
    EXPECT_EQ(parsed.config.sensor_blacklist.size(), ConfigLimits::kMaxRuleEntries);
}

ARIRANG_TEST(parser_keeps_large_numeric_values_in_range) {
    const ParsedConfig parsed = parse_config_json(R"({
        "buildTime": 18446744073709551615,
        "simConfigVersion": -9223372036854775808,
        "sensorBlacklist": [{"type": 4294967296}]
    })");
    ASSERT_TRUE(parsed.ok());

    // Out-of-range values leave the default in place rather than wrapping.
    EXPECT_EQ(parsed.config.build_time, 1774392233000LL);
    EXPECT_EQ(parsed.config.sim_config_version, std::numeric_limits<int64_t>::min());
    EXPECT_EQ(parsed.config.sensor_blacklist.at(0).type, -1);
}

ARIRANG_TEST(parser_skips_non_object_rule_entries) {
    const ParsedConfig parsed = parse_config_json(
        R"({"sensorBlacklist": [1, "two", null, {"type": 5}]})");
    ASSERT_TRUE(parsed.ok());
    ASSERT_EQ(parsed.config.sensor_blacklist.size(), size_t{1});
    EXPECT_EQ(parsed.config.sensor_blacklist[0].type, 5);
}

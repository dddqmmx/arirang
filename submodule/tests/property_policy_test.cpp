#include "harness.hpp"
#include "spoofer/property_policy.hpp"

using namespace arirang;

namespace {

Config device_config() {
    Config config;
    config.enabled = true;
    config.device_info_enabled = true;
    config.unique_identifier_enabled = true;
    config.build_brand = "google";
    config.build_manufacturer = "Google";
    config.build_model = "Pixel 8 Pro";
    config.build_device = "husky";
    config.build_product = "husky";
    config.build_board = "husky";
    config.build_hardware = "husky";
    config.build_display = "husky-user";
    config.build_host = "android-build";
    config.build_id = "CP1A.260505.005";
    config.build_tags = "release-keys";
    config.build_type = "user";
    config.build_user = "android-build";
    config.build_fingerprint = "fp";
    config.build_time = 1774392233000LL;
    config.serial = "SN0001";
    config.gsm_sim_operator_iso_country = "kp,";
    config.gsm_operator_iso_country = "kp,";
    config.gsm_sim_operator_numeric = "46705,";
    config.gsm_operator_numeric = "46705,";
    config.gsm_sim_operator_alpha = "Koryolink,";
    config.gsm_operator_alpha = "Koryolink,";
    return config;
}

// The value reported for `key`, or an empty string when nothing is spoofed.
std::string lookup(const Config &config, const char *key) {
    PropertyReplacement replacement;
    if (!property_replacement_for(config, key, &replacement)) return {};
    return *replacement.text;
}

} // namespace

ARIRANG_TEST(property_policy_covers_every_product_partition) {
    const Config config = device_config();

    // Android exposes each product field in six partition-scoped namespaces.
    // A missed namespace is a direct leak: an app reading
    // ro.product.vendor.model would see the real handset.
    const char *const partitions[] = {"", "vendor.", "system.", "odm.", "product.",
                                      "system_ext."};
    struct Field {
        const char *suffix;
        const char *expected;
    };
    const Field fields[] = {
        {"brand", "google"},
        {"manufacturer", "Google"},
        {"model", "Pixel 8 Pro"},
        {"device", "husky"},
        {"name", "husky"},
    };

    for (const char *partition : partitions) {
        for (const Field &field : fields) {
            const std::string key = std::string("ro.product.") + partition + field.suffix;
            EXPECT_EQ(lookup(config, key.c_str()), std::string(field.expected));
        }
    }
}

ARIRANG_TEST(property_policy_matches_the_non_product_aliases) {
    const Config config = device_config();
    EXPECT_EQ(lookup(config, "ro.product.board"), std::string("husky"));
    EXPECT_EQ(lookup(config, "ro.board.platform"), std::string("husky"));
    EXPECT_EQ(lookup(config, "ro.hardware"), std::string("husky"));
    EXPECT_EQ(lookup(config, "ro.boot.hardware"), std::string("husky"));
    EXPECT_EQ(lookup(config, "ro.build.display.id"), std::string("husky-user"));
    EXPECT_EQ(lookup(config, "ro.build.host"), std::string("android-build"));
    EXPECT_EQ(lookup(config, "ro.build.id"), std::string("CP1A.260505.005"));
    EXPECT_EQ(lookup(config, "ro.build.tags"), std::string("release-keys"));
    EXPECT_EQ(lookup(config, "ro.build.type"), std::string("user"));
    EXPECT_EQ(lookup(config, "ro.build.user"), std::string("android-build"));
}

ARIRANG_TEST(property_policy_covers_every_fingerprint_mirror) {
    const Config config = device_config();
    const char *const keys[] = {
        "ro.build.fingerprint",       "ro.vendor.build.fingerprint",
        "ro.system.build.fingerprint", "ro.odm.build.fingerprint",
        "ro.product.build.fingerprint", "ro.system_ext.build.fingerprint",
        "ro.bootimage.build.fingerprint",
    };
    for (const char *key : keys) {
        EXPECT_EQ(lookup(config, key), std::string("fp"));
    }
}

ARIRANG_TEST(property_policy_never_truncates_a_prefix_to_a_longer_name) {
    const Config config = device_config();
    // "ro.product.model_extra" is a different property; a prefix compare would
    // wrongly answer it with the spoofed model.
    EXPECT_EQ(lookup(config, "ro.product.model_extra"), std::string(""));
    EXPECT_EQ(lookup(config, "ro.product.extramodel"), std::string(""));
    EXPECT_EQ(lookup(config, "xro.product.model"), std::string(""));
}

ARIRANG_TEST(property_policy_gates_build_identity_on_its_own_flag) {
    Config config = device_config();
    config.device_info_enabled = false;

    EXPECT_EQ(lookup(config, "ro.product.model"), std::string(""));
    EXPECT_EQ(lookup(config, "ro.build.fingerprint"), std::string(""));

    // SIM identity is a separate feature: disabling device info must not stop
    // the telephony properties from being spoofed.
    config.enabled = true;
    EXPECT_EQ(lookup(config, "gsm.operator.numeric"), std::string("46705,"));
}

ARIRANG_TEST(property_policy_gates_serial_on_unique_identifier_enabled) {
    Config config = device_config();
    EXPECT_EQ(lookup(config, "ro.serialno"), std::string("SN0001"));
    EXPECT_EQ(lookup(config, "ro.boot.serialno"), std::string("SN0001"));

    config.unique_identifier_enabled = false;
    EXPECT_EQ(lookup(config, "ro.serialno"), std::string(""));

    // An empty serial is "leave the real value alone", not "spoof to empty".
    config.unique_identifier_enabled = true;
    config.serial.clear();
    EXPECT_EQ(lookup(config, "ro.serialno"), std::string(""));

    // Unique-identifier serial spoofing does not depend on device_info_enabled.
    Config serial_only = device_config();
    serial_only.device_info_enabled = false;
    EXPECT_EQ(lookup(serial_only, "ro.serialno"), std::string("SN0001"));
    EXPECT_EQ(lookup(serial_only, "ro.boot.serialno"), std::string("SN0001"));
}

ARIRANG_TEST(property_policy_reports_a_loaded_sim) {
    const Config config = device_config();
    // A spoofed operator alongside "state=ABSENT" would be an obvious tell.
    EXPECT_EQ(lookup(config, "gsm.sim.state"), std::string("LOADED,LOADED"));

    // Once SIM overrides are cleared (SIM spoofing disabled or hideSim enabled),
    // gsm.sim.state must stop being forced to LOADED,LOADED.
    Config sim_disabled = device_config();
    sim_disabled.gsm_sim_operator_iso_country.clear();
    sim_disabled.gsm_operator_iso_country.clear();
    sim_disabled.gsm_sim_operator_numeric.clear();
    sim_disabled.gsm_operator_numeric.clear();
    sim_disabled.gsm_sim_operator_alpha.clear();
    sim_disabled.gsm_operator_alpha.clear();
    EXPECT_EQ(lookup(sim_disabled, "gsm.sim.state"), std::string(""));
}

ARIRANG_TEST(property_policy_master_switch_short_circuits_every_section) {
    Config config = device_config();
    config.enabled = false;

    // The master flag gates the SIM properties too, which have no per-feature
    // flag of their own.
    EXPECT_EQ(lookup(config, "gsm.operator.numeric"), std::string(""));
    EXPECT_EQ(lookup(config, "gsm.sim.state"), std::string(""));
    EXPECT_EQ(lookup(config, "ro.product.model"), std::string(""));

    int64_t value = 0;
    EXPECT_FALSE(integer_property_replacement_for(config, "ro.build.date.utc", &value));
}

ARIRANG_TEST(property_policy_leaves_unknown_properties_alone) {
    const Config config = device_config();
    EXPECT_EQ(lookup(config, "ro.debuggable"), std::string(""));
    EXPECT_EQ(lookup(config, ""), std::string(""));

    PropertyReplacement replacement;
    EXPECT_FALSE(property_replacement_for(config, nullptr, &replacement));
    EXPECT_FALSE(property_replacement_for(config, "ro.product.model", nullptr));
}

ARIRANG_TEST(property_policy_returns_pointer_into_the_config) {
    const Config config = device_config();
    PropertyReplacement replacement;
    ASSERT_TRUE(property_replacement_for(config, "ro.product.model", &replacement));
    // The hook returns this string straight into JNI; it must alias the config
    // rather than point at a temporary.
    EXPECT_EQ(replacement.text, &config.build_model);
}

ARIRANG_TEST(property_policy_converts_build_time_to_seconds) {
    const Config config = device_config();
    int64_t value = 0;
    ASSERT_TRUE(integer_property_replacement_for(config, "ro.build.date.utc", &value));
    EXPECT_EQ(value, 1774392233LL);

    // Build.TIME is milliseconds; a seconds property must not inherit them.
    EXPECT_FALSE(integer_property_replacement_for(config, "ro.build.date", &value));
    EXPECT_FALSE(integer_property_replacement_for(config, nullptr, &value));

    Config disabled = config;
    disabled.device_info_enabled = false;
    EXPECT_FALSE(integer_property_replacement_for(disabled, "ro.build.date.utc", &value));
}

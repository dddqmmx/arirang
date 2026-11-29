#include "harness.hpp"
#include "spoofer/getprop_exec.hpp"

#include <array>
#include <string>

using namespace arirang;

namespace {

constexpr size_t kMaxPropValue = 91; // Android PROP_VALUE_MAX - 1

Config full_config() {
    Config config;
    config.enabled = true;
    config.device_info_enabled = true;
    config.unique_identifier_enabled = true;
    config.build_brand = "google";
    config.build_manufacturer = "Google";
    config.build_model = "Pixel 7 Pro";
    config.build_device = "cheetah";
    config.build_product = "cheetah";
    config.build_board = "cheetah";
    config.build_hardware = "cheetah";
    config.build_fingerprint = "google/cheetah/cheetah:14/AP2A.240805.005/12025142:user/release-keys";
    config.build_time = 1724191800000LL;
    config.serial = "710E7AA05B8D";
    config.gsm_sim_operator_numeric = "44011";
    config.gsm_operator_numeric = "44011";
    config.gsm_sim_operator_alpha = "Rakuten";
    config.gsm_operator_alpha = "Rakuten";
    config.gsm_sim_operator_iso_country = "jp";
    config.gsm_operator_iso_country = "jp";
    return config;
}

} // namespace

ARIRANG_TEST(getprop_exec_spoofs_single_key_and_default_arg) {
    const Config config = full_config();
    std::array<char, 128> buf{};

    const char *argv_direct[] = {"getprop", "ro.product.model", nullptr};
    const GetpropExecPlan direct = plan_getprop_exec(
        config, "/system/bin/getprop", argv_direct, buf.data(), buf.size(), kMaxPropValue);
    EXPECT_EQ(static_cast<int>(direct.action), static_cast<int>(GetpropExecAction::kSingleValue));
    EXPECT_EQ(std::string(buf.data(), direct.value_length), std::string("Pixel 7 Pro"));

    const char *argv_with_default[] = {"getprop", "ro.serialno", "unknown", nullptr};
    const GetpropExecPlan with_default = plan_getprop_exec(
        config, "/system/bin/getprop", argv_with_default, buf.data(), buf.size(), kMaxPropValue);
    EXPECT_EQ(static_cast<int>(with_default.action), static_cast<int>(GetpropExecAction::kSingleValue));
    EXPECT_EQ(std::string(buf.data(), with_default.value_length), std::string("710E7AA05B8D"));

    const char *argv_sim[] = {"getprop", "gsm.sim.operator.numeric", nullptr};
    const GetpropExecPlan sim = plan_getprop_exec(
        config, "getprop", argv_sim, buf.data(), buf.size(), kMaxPropValue);
    EXPECT_EQ(static_cast<int>(sim.action), static_cast<int>(GetpropExecAction::kSingleValue));
    EXPECT_EQ(std::string(buf.data(), sim.value_length), std::string("44011"));
}

ARIRANG_TEST(getprop_exec_spoofs_integer_properties) {
    const Config config = full_config();
    std::array<char, 128> buf{};

    const char *argv[] = {"getprop", "ro.build.date.utc", nullptr};
    const GetpropExecPlan plan = plan_getprop_exec(
        config, "/system/bin/getprop", argv, buf.data(), buf.size(), kMaxPropValue);
    EXPECT_EQ(static_cast<int>(plan.action), static_cast<int>(GetpropExecAction::kSingleValue));
    EXPECT_EQ(std::string(buf.data(), plan.value_length), std::string("1724191800"));
}

ARIRANG_TEST(getprop_exec_handles_toolbox_toybox_and_end_of_options) {
    const Config config = full_config();
    std::array<char, 128> buf{};

    const char *argv_toolbox[] = {"toolbox", "getprop", "ro.product.brand", nullptr};
    const GetpropExecPlan toolbox = plan_getprop_exec(
        config, "/system/bin/toolbox", argv_toolbox, buf.data(), buf.size(), kMaxPropValue);
    EXPECT_EQ(static_cast<int>(toolbox.action), static_cast<int>(GetpropExecAction::kSingleValue));
    EXPECT_EQ(std::string(buf.data(), toolbox.value_length), std::string("google"));

    const char *argv_toybox[] = {"toybox", "getprop", "--", "ro.hardware", nullptr};
    const GetpropExecPlan toybox = plan_getprop_exec(
        config, "/system/bin/toybox", argv_toybox, buf.data(), buf.size(), kMaxPropValue);
    EXPECT_EQ(static_cast<int>(toybox.action), static_cast<int>(GetpropExecAction::kSingleValue));
    EXPECT_EQ(std::string(buf.data(), toybox.value_length), std::string("cheetah"));

    const char *argv_symlink[] = {"/system/bin/getprop", "ro.product.device", nullptr};
    const GetpropExecPlan symlink = plan_getprop_exec(
        config, "/system/bin/toolbox", argv_symlink, buf.data(), buf.size(), kMaxPropValue);
    EXPECT_EQ(static_cast<int>(symlink.action), static_cast<int>(GetpropExecAction::kSingleValue));
    EXPECT_EQ(std::string(buf.data(), symlink.value_length), std::string("cheetah"));
}

ARIRANG_TEST(getprop_exec_plans_dump_all_for_no_argument_invocation) {
    const Config config = full_config();
    std::array<char, 128> buf{};

    const char *argv_no_args[] = {"getprop", nullptr};
    const GetpropExecPlan dump = plan_getprop_exec(
        config, "/system/bin/getprop", argv_no_args, buf.data(), buf.size(), kMaxPropValue);
    EXPECT_EQ(static_cast<int>(dump.action), static_cast<int>(GetpropExecAction::kDumpAll));

    const char *argv_dash_dash[] = {"toolbox", "getprop", "--", nullptr};
    const GetpropExecPlan dump_dd = plan_getprop_exec(
        config, "/system/bin/toolbox", argv_dash_dash, buf.data(), buf.size(), kMaxPropValue);
    EXPECT_EQ(static_cast<int>(dump_dd.action), static_cast<int>(GetpropExecAction::kDumpAll));

    Config empty_rules;
    empty_rules.enabled = true;
    empty_rules.device_info_enabled = false;
    empty_rules.unique_identifier_enabled = false;
    empty_rules.gsm_sim_operator_iso_country.clear();
    empty_rules.gsm_operator_iso_country.clear();
    empty_rules.gsm_sim_operator_numeric.clear();
    empty_rules.gsm_operator_numeric.clear();
    empty_rules.gsm_sim_operator_alpha.clear();
    empty_rules.gsm_operator_alpha.clear();
    const GetpropExecPlan no_rules = plan_getprop_exec(
        empty_rules, "/system/bin/getprop", argv_no_args, buf.data(), buf.size(), kMaxPropValue);
    EXPECT_EQ(static_cast<int>(no_rules.action), static_cast<int>(GetpropExecAction::kPassthrough));
}

ARIRANG_TEST(getprop_exec_passes_through_flags_unknown_keys_and_other_binaries) {
    const Config config = full_config();
    std::array<char, 128> buf{};

    const char *argv_flag_t[] = {"getprop", "-T", "ro.product.model", nullptr};
    EXPECT_EQ(static_cast<int>(plan_getprop_exec(
        config, "/system/bin/getprop", argv_flag_t, buf.data(), buf.size(), kMaxPropValue).action),
        static_cast<int>(GetpropExecAction::kPassthrough));

    const char *argv_flag_z[] = {"getprop", "-Z", nullptr};
    EXPECT_EQ(static_cast<int>(plan_getprop_exec(
        config, "/system/bin/getprop", argv_flag_z, buf.data(), buf.size(), kMaxPropValue).action),
        static_cast<int>(GetpropExecAction::kPassthrough));

    const char *argv_unspoofed[] = {"getprop", "ro.debuggable", nullptr};
    EXPECT_EQ(static_cast<int>(plan_getprop_exec(
        config, "/system/bin/getprop", argv_unspoofed, buf.data(), buf.size(), kMaxPropValue).action),
        static_cast<int>(GetpropExecAction::kPassthrough));

    const char *argv_too_many[] = {"getprop", "ro.product.model", "def", "extra", nullptr};
    EXPECT_EQ(static_cast<int>(plan_getprop_exec(
        config, "/system/bin/getprop", argv_too_many, buf.data(), buf.size(), kMaxPropValue).action),
        static_cast<int>(GetpropExecAction::kPassthrough));

    const char *argv_other_bin[] = {"my_getprop_wrapper", "ro.product.model", nullptr};
    EXPECT_EQ(static_cast<int>(plan_getprop_exec(
        config, "/data/local/tmp/my_getprop_wrapper", argv_other_bin, buf.data(), buf.size(), kMaxPropValue).action),
        static_cast<int>(GetpropExecAction::kPassthrough));

    const char *argv_other_toolbox[] = {"toolbox", "setprop", "ro.product.model", "x", nullptr};
    EXPECT_EQ(static_cast<int>(plan_getprop_exec(
        config, "/system/bin/toolbox", argv_other_toolbox, buf.data(), buf.size(), kMaxPropValue).action),
        static_cast<int>(GetpropExecAction::kPassthrough));

    Config disabled = config;
    disabled.enabled = false;
    const char *argv_model[] = {"getprop", "ro.product.model", nullptr};
    EXPECT_EQ(static_cast<int>(plan_getprop_exec(
        disabled, "/system/bin/getprop", argv_model, buf.data(), buf.size(), kMaxPropValue).action),
        static_cast<int>(GetpropExecAction::kPassthrough));
}

ARIRANG_TEST(getprop_exec_clamps_long_values_to_max_value_len) {
    Config config = full_config();
    config.build_fingerprint = std::string(120, 'A');
    std::array<char, 128> buf{};

    const char *argv[] = {"getprop", "ro.build.fingerprint", nullptr};
    const GetpropExecPlan plan = plan_getprop_exec(
        config, "/system/bin/getprop", argv, buf.data(), buf.size(), kMaxPropValue);
    EXPECT_EQ(static_cast<int>(plan.action), static_cast<int>(GetpropExecAction::kSingleValue));
    EXPECT_EQ(plan.value_length, kMaxPropValue);
    EXPECT_EQ(std::string(buf.data(), plan.value_length), std::string(kMaxPropValue, 'A'));
}

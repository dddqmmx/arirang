#include "harness.hpp"
#include "core/process_role.hpp"

using namespace arirang;

namespace {

ProcessIdentity identity(const char *process_name, const char *package_name, int32_t uid) {
    ProcessIdentity out;
    out.process_name = process_name;
    out.package_name = package_name;
    out.uid = uid;
    return out;
}

constexpr const char *kManager = "asia.nana7mi.arirang";

} // namespace

ARIRANG_TEST(process_role_identifies_oneplus_phone_by_name_and_uid) {
    EXPECT_EQ(classify_app_process(identity("com.android.phone", "com.android.phone", 1001),
                                   kManager),
              ProcessRole::kPhoneProcess);
}

ARIRANG_TEST(process_role_requires_the_phone_uid_too) {
    // An untrusted APK can request a misleading nice name; the uid is the
    // part it cannot fake.
    EXPECT_EQ(classify_app_process(identity("com.android.phone", "com.android.phone", 10123),
                                   kManager),
              ProcessRole::kOrdinaryApp);
}

ARIRANG_TEST(process_role_identifies_the_manager_app) {
    EXPECT_EQ(classify_app_process(identity("asia.nana7mi.arirang", "asia.nana7mi.arirang", 10123),
                                   kManager),
              ProcessRole::kManagerApp);
}

ARIRANG_TEST(process_role_does_not_confuse_a_namesake_with_the_manager) {
    // Same nice name, different uid: not the manager, and not privileged.
    EXPECT_EQ(classify_app_process(
                  identity("asia.nana7mi.arirang", "com.example.fake", 10456), kManager),
              ProcessRole::kOrdinaryApp);
}

ARIRANG_TEST(process_role_leaves_isolated_processes_alone) {
    // AID_ISOLATED_START and above: webview sandboxes, isolated services.
    EXPECT_EQ(classify_app_process(identity("com.example:isolated", "com.example", 90000),
                                   kManager),
              ProcessRole::kIsolatedApp);
    EXPECT_EQ(classify_app_process(identity("x", "x", 99999), kManager),
              ProcessRole::kIsolatedApp);
}

ARIRANG_TEST(process_role_is_ordinary_for_normal_apps) {
    EXPECT_EQ(classify_app_process(identity("com.example", "com.example", 10000), kManager),
              ProcessRole::kOrdinaryApp);
    EXPECT_EQ(classify_app_process(identity("com.example:push", "com.example", 10000),
                                   kManager),
              ProcessRole::kOrdinaryApp);
    EXPECT_EQ(classify_app_process(identity("com.example", "com.example", 10999), kManager),
              ProcessRole::kOrdinaryApp);
}

ARIRANG_TEST(process_role_does_not_treat_a_system_uid_as_the_manager) {
    // uid 1000 (system) is below AID_APP_START, so carrying the manager's
    // package name must not make system_server look like the manager app.
    EXPECT_EQ(classify_app_process(identity("system_server", kManager, 1000), kManager),
              ProcessRole::kOrdinaryApp);
}

ARIRANG_TEST(process_role_keeps_only_the_two_provider_processes_resident) {
    EXPECT_TRUE(keeps_module_resident(ProcessRole::kPhoneProcess));
    EXPECT_TRUE(keeps_module_resident(ProcessRole::kSystemServer));
    EXPECT_FALSE(keeps_module_resident(ProcessRole::kManagerApp));
    EXPECT_FALSE(keeps_module_resident(ProcessRole::kOrdinaryApp));
    EXPECT_FALSE(keeps_module_resident(ProcessRole::kIsolatedApp));
}

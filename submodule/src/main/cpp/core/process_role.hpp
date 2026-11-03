#pragma once

#include <cstdint>
#include <string>

namespace arirang {

// What the module decided to do with one forked process.
//
// Extracted from ArirangZygisk so the decision itself is testable without a
// Zygisk runtime: it is a pure function of the process name, the package
// derived from app_data_dir, and the uid.
enum class ProcessRole {
    // com.android.phone: keeps the module resident and installs telephony
    // property hooks.
    kPhoneProcess,
    // system_server: keeps the module resident and installs sensor + property
    // hooks.
    kSystemServer,
    // The manager app itself. Behaves exactly like kOrdinaryApp (it must not
    // keep the module resident either) but additionally receives the
    // per-process presence marker env var.
    kManagerApp,
    // Any other app: gets at most a per-app time zone CoW, then the module is
    // DLCLOSEd out of the process.
    kOrdinaryApp,
    // Isolated processes (uid >= AID_ISOLATED_START) own no meaningful package
    // identity and are left completely alone.
    kIsolatedApp,
};

struct ProcessIdentity {
    // Zygisk's nice_name: the process name being specialized.
    std::string process_name;
    // Package name derived from app_data_dir ("<user-dir>/<pkg>"), so that
    // "<pkg>:push" and other secondary processes still resolve to "<pkg>".
    std::string package_name;
    int32_t uid = -1;
};

// UIDs the module treats specially. Values are AOSP's AID_* constants.
struct AndroidUids {
    static constexpr int32_t kPhone = 1001;
    static constexpr int32_t kFirstApplication = 10000;
    static constexpr int32_t kIsolatedStart = 90000;
};

// Decides the role of an app process.
//
// Process-name matching alone is not enough to identify com.android.phone: an
// untrusted APK can request a misleading nice name, so the uid must match too.
// The manager app is identified by package name + app-uid range, which is
// enough because the package name comes from app_data_dir (kernel-controlled),
// not from the nice name an APK can pick.
ProcessRole classify_app_process(const ProcessIdentity &identity,
                                 const char *manager_package);

// True when the role keeps the module resident for the process's whole life.
inline bool keeps_module_resident(ProcessRole role) {
    return role == ProcessRole::kPhoneProcess || role == ProcessRole::kSystemServer;
}

} // namespace arirang

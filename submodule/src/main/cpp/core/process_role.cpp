#include "process_role.hpp"

namespace arirang {

ProcessRole classify_app_process(const ProcessIdentity &identity,
                                 const char *manager_package) {
    const bool is_isolated = identity.uid >= AndroidUids::kIsolatedStart;
    if (is_isolated) return ProcessRole::kIsolatedApp;

    if (identity.uid == AndroidUids::kPhone &&
        identity.process_name == "com.android.phone") {
        return ProcessRole::kPhoneProcess;
    }

    const bool is_manager_uid = identity.uid >= AndroidUids::kFirstApplication &&
                                identity.uid < AndroidUids::kIsolatedStart;
    if (is_manager_uid && manager_package != nullptr &&
        identity.package_name == manager_package) {
        return ProcessRole::kManagerApp;
    }

    return ProcessRole::kOrdinaryApp;
}

} // namespace arirang

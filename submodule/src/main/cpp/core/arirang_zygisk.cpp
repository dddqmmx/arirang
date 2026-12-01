#include "arirang_build_config.hpp"
#include "companion_client.hpp"
#include "companion_service.hpp"
#include "config_source.hpp"
#include "logging.hpp"
#include "process_role.hpp"
#include "status_reporter.hpp"
#include "timezone_policy.hpp"
#include "timezone_prop_cow.hpp"
#include "zygisk.hpp"

#include <cstdlib>
#include <string>

namespace arirang {
namespace {

// Per-process presence marker handed to the manager app when the optional
// per-app time zone Zygisk library is enabled.
constexpr const char *kPresenceEnvVar = "ARIRANG_SUBMODULE_VERSION";

// Reads a zygote-provided jstring into `out`. Clears (and ignores) any pending
// exception: a failed read must not leave the VM dirty for the app's own code.
std::string read_string(JNIEnv *env, jstring value) {
    if (env == nullptr || value == nullptr) return {};
    const char *chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return {};
    }
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

// app_data_dir is "<user-dir>/<pkg>"; the package is its last component.
std::string package_from_data_dir(const std::string &data_dir) {
    const size_t slash = data_dir.find_last_of('/');
    if (slash == std::string::npos || slash + 1 >= data_dir.size()) return {};
    return data_dir.substr(slash + 1);
}

} // namespace

// Optional, opt-in Zygisk module dedicated SOLELY to per-app time zone CoW.
//
// By default this library is NOT staged under $MODDIR/zygisk/, so Zygisk never
// loads it into any app process at all. System-provider native hooks
// (SensorService, Build fields, libc SystemProperties, execve getprop) live in
// the separate non-Zygisk libarirang_system_hook.so loaded exclusively by the
// LSPosed module inside system_server and com.android.phone.
//
// Only when the user explicitly enables `perAppTimeZoneEnabled` in Advanced
// Settings and reboots does post-fs-data.sh stage this library into
// $MODDIR/zygisk/arm64-v8a.so. Even then, this module never stays resident in
// any process and always requests DLCLOSE_MODULE_LIBRARY.
class ArirangZygisk final : public zygisk::ModuleBase {
public:
    void onLoad(zygisk::Api *api, JNIEnv *env) override {
        api_ = api;
        env_ = env;
        if (api_ == nullptr || env_ == nullptr) {
            log_warn("onLoad: Zygisk API or JNIEnv unavailable; module disabled for this process");
        }
    }

    void preAppSpecialize(zygisk::AppSpecializeArgs *args) override {
        reset_app_state();
        if (args == nullptr) {
            unload_module();
            return;
        }

        ProcessIdentity identity;
        identity.process_name = read_string(env_, args->nice_name);
        identity.package_name = package_from_data_dir(read_string(env_, args->app_data_dir));
        identity.uid = args->uid;
        role_ = classify_app_process(identity, kApplicationId);

        // System providers (com.android.phone) and isolated sandbox processes
        // are never touched by the optional per-app time zone library.
        if (role_ == ProcessRole::kPhoneProcess || role_ == ProcessRole::kIsolatedApp) {
            unload_module();
            return;
        }

        if (role_ == ProcessRole::kManagerApp) {
            setenv(kPresenceEnvVar, kModuleVersion, 1);
        } else if (identity.package_name.empty()) {
            unload_module();
            return;
        }

        load_config_once();
        if (!identity.package_name.empty()) {
            app_timezone_ = resolve_timezone_for_package(config_, identity.package_name);
        }

        if (role_ != ProcessRole::kManagerApp && app_timezone_.empty()) {
            unload_module();
        }
    }

    void preServerSpecialize(zygisk::ServerSpecializeArgs *) override {
        // system_server native hooks are installed by libarirang_system_hook.so
        // via NativeSystemBridge, never by Zygisk.
        role_ = ProcessRole::kSystemServer;
        unload_module();
    }

    void postAppSpecialize(const zygisk::AppSpecializeArgs *) override {
        if (role_ == ProcessRole::kManagerApp) {
            manager_timezone_applied_ = !app_timezone_.empty() &&
                install_timezone_illusion(env_, app_timezone_);
            publish_app_status_for_manager();
            unload_module();
            return;
        }

        if (role_ == ProcessRole::kOrdinaryApp && !app_timezone_.empty()) {
            install_timezone_illusion(env_, app_timezone_);
        }
        unload_module();
    }

    void postServerSpecialize(const zygisk::ServerSpecializeArgs *) override {
        unload_module();
    }

private:
    void reset_app_state() {
        role_ = ProcessRole::kOrdinaryApp;
        app_timezone_.clear();
        config_loaded_ = false;
        manager_timezone_applied_ = false;
        loaded_ok_ = false;
        loaded_error_ = ConfigError::kNoSource;
    }

    void fill_config_status(StatusReport *report) const {
        if (config_loaded_ && loaded_ok_) report->set_config(loaded_);
        else report->set_config_failure(loaded_error_);
    }

    void publish_app_status_for_manager() {
        StatusReport report;
        fill_config_status(&report);
        if (app_timezone_.empty()) {
            report.add("system_setting", "time_zone", StatusState::kSkipped, "no override");
        } else if (manager_timezone_applied_) {
            report.add("system_setting", "time_zone", StatusState::kOk, "cow-applied");
        } else {
            report.add("system_setting", "time_zone", StatusState::kFailed, "cow failed");
        }
        if (!publish_app_status(report)) {
            log_warn("status: could not publish the manager app report");
        }
    }

    void load_config_once() {
        if (config_loaded_) return;
        config_loaded_ = true;

        LoadedConfig loaded = load_config_from_disk();
        if (!loaded.ok()) {
            LoadedConfig from_companion = load_config_from_companion(api_);
            if (from_companion.ok()) loaded = std::move(from_companion);
        }

        loaded_error_ = loaded.error;
        loaded_ok_ = loaded.ok();
        if (!loaded.ok()) {
            log_warn(std::string("submodule timezone config unavailable (") +
                     config_error_name(loaded.error) + "); using compiled-in defaults");
            config_ = Config();
            return;
        }
        log_info(std::string("loaded timezone config from ") + loaded.source +
                 " perAppTimeZoneEnabled=" + (loaded.config.per_app_time_zone_enabled ? "true" : "false") +
                 " systemSettingEnabled=" + (loaded.config.system_setting_enabled ? "true" : "false") +
                 " timeZoneByPackage=" + std::to_string(loaded.config.time_zone_by_package.size()));
        loaded_ = std::move(loaded);
        config_ = loaded_.config;
    }

    void unload_module() {
        if (api_ != nullptr) api_->setOption(zygisk::DLCLOSE_MODULE_LIBRARY);
    }

    zygisk::Api *api_ = nullptr;
    JNIEnv *env_ = nullptr;
    Config config_;
    ProcessRole role_ = ProcessRole::kOrdinaryApp;
    std::string app_timezone_;
    bool config_loaded_ = false;
    LoadedConfig loaded_;
    bool loaded_ok_ = false;
    ConfigError loaded_error_ = ConfigError::kNoSource;
    bool manager_timezone_applied_ = false;
};

REGISTER_ZYGISK_MODULE(ArirangZygisk)
REGISTER_ZYGISK_COMPANION(arirang::companion_handler)

} // namespace arirang

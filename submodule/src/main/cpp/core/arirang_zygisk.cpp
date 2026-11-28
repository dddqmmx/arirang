#include "arirang_build_config.hpp"
#include "build_spoofer.hpp"
#include "companion_service.hpp"
#include "config_source.hpp"
#include "logging.hpp"
#include "sensor_spoofer.hpp"
#include "status_reporter.hpp"
#include "install_status.hpp"
#include "system_property_spoofer.hpp"
#include "timezone_policy.hpp"
#include "timezone_prop_cow.hpp"
#include "process_role.hpp"
#include "zygisk.hpp"

#include <cstdlib>
#include <string>

namespace arirang {
namespace {

// Per-process presence marker handed to the manager app.
//
// Environment variables are per-process: setenv() below writes into THIS
// forked child before the app starts, and every other app forks its own zygote
// child that never inherits it. This is the same per-process targeting Zygisk
// uses to decide inject-vs-skip, applied to reporting "the submodule is
// installed" back to the manager.
//
// Deliberately NOT a system property or shared file: those are globally
// readable and would leak module presence to the very apps being spoofed.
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

class ArirangZygisk final : public zygisk::ModuleBase {
public:
    // onLoad deliberately does no work.
    //
    // It runs in every forked process, which is why preAppSpecialize has to
    // DLCLOSE the module out of ordinary apps. Reading the config and
    // JNI-writing android.os.Build here therefore did both in every
    // third-party app's VM before that unload decision was made: a disk read
    // and ~15 static field writes on every cold start, plus per-process
    // identity spoofing in apps this module is explicitly not allowed to touch.
    // See the MANDATORY DESIGN COMPLIANCE note in preAppSpecialize -- global
    // Build/property identity is resetprop.sh's job, and it already spoofs
    // ro.product.* and ro.build.fingerprint at boot.
    //
    // Config loading and Build spoofing happen only in the two processes the
    // module actually stays resident in: com.android.phone and system_server.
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
            role_ = ProcessRole::kOrdinaryApp;
            return;
        }

        ProcessIdentity identity;
        identity.process_name = read_string(env_, args->nice_name);
        identity.package_name = package_from_data_dir(read_string(env_, args->app_data_dir));
        identity.uid = args->uid;
        role_ = classify_app_process(identity, kApplicationId);

        if (role_ == ProcessRole::kManagerApp) {
            setenv(kPresenceEnvVar, kModuleVersion, 1);
        }

        /* 
         * MANDATORY DESIGN COMPLIANCE: Arirang is a system-level privacy model.
         * 
         * 1. DO NOT inject hooks into arbitrary third-party applications. This avoids
         *    unnecessary performance impact and runtime behavior interference.
         * 2. Global property protection (e.g. build info, serials) MUST be handled via 
         *    system-level modifications (like resetprop in post-fs-data.sh) rather than 
         *    per-process hooks.
         * 3. Hooks are reserved EXCLUSIVELY for framework-level components that serve 
         *    as data providers (e.g., com.android.phone for SIM/IMEI data).
         *
         * The per-app time zone feature (§4) is the one deliberate exception whose
         * constraint is different: it does NOT inject any hook. It performs a
         * data-only property-area CoW during the specialize callback that fires in
         * every forked process anyway, then lets DLCLOSE remove the module. See
         * timezone_prop_cow.cpp and the research doc.
         */
        load_config_once();

        if (keeps_module_resident(role_)) return;

        // Ordinary app: resolve this package's time zone override now, while
        // the config snapshot is in hand. DLCLOSE is deferred to
        // postAppSpecialize so the CoW can run against the final credentialed
        // address space before the module is unloaded.
        //
        // Isolated processes (uid >= AID_ISOLATED_START) are skipped on
        // purpose: they do not own a meaningful package identity, so the
        // app_data_dir-derived package name would be an implementation detail
        // of whatever sandboxed service spawned them, not a user-facing app.
        if (role_ == ProcessRole::kIsolatedApp || identity.package_name.empty()) return;
        app_timezone_ = resolve_timezone_for_package(config_, identity.package_name);
    }

    void preServerSpecialize(zygisk::ServerSpecializeArgs *) override {
        role_ = ProcessRole::kSystemServer;
        load_config_once();
        // Some Zygisk implementations used by KernelSU Next keep the module
        // mapped in system_server but do not reliably call
        // postServerSpecialize. Install the SensorService hooks before
        // specialization instead.
        if (config_.sensor_config_enabled) {
            sensor_result_ = install_sensor_spoofer(api_, env_, config_, true);
        }
        // Publish the early path too: some Zygisk implementations never call postServerSpecialize.
        StatusReport report;
        fill_config_status(&report);
        add_sensor_status(&report, sensor_result_);
        report.add("core", "runtime_config", StatusState::kOk, "pre-specialize");
        if (!publish_spool_status(report, "system_server")) log_warn("status: early sensor report failed");
        log_info("preServerSpecialize: installed early system_server hooks");
    }

    void postAppSpecialize(const zygisk::AppSpecializeArgs *) override {
        if (role_ == ProcessRole::kPhoneProcess) {
            // The phone process owns several telephony property write/read
            // paths. Keep hooks here source-level so third-party apps observe
            // spoofed data through normal framework IPC rather than by being
            // injected.
            load_config_once();
            const BuildSpoofResult build = spoof_build_fields(env_, config_);
            const PropertySpooferResult property =
                install_system_property_spoofer(api_, env_, config_, true);
            log_info("installed phone process native hooks");
            publish_status("phone", build, &property, nullptr);
            return;
        }

        // The manager app itself: this is the one process that may write the
        // app's private status directory, because at this point it already runs
        // as the app. It is also the app's best evidence that the submodule is
        // alive in its own process.
        //
        // It still gets the per-app time zone illusion first: the app is an
        // ordinary app for that purpose, so it must see the value its
        // configuration asks for like any other app would.
        if (role_ == ProcessRole::kManagerApp) {
            manager_timezone_applied_ = !app_timezone_.empty() &&
                install_timezone_illusion(env_, app_timezone_);
            publish_app_status_for_manager();
            unload_module();
            return;
        }

        // Ordinary app: apply the per-process time zone illusion if this
        // package has an override, then always unload the module. Ordinary apps
        // do not report: their only installed artefact is the CoW above, and
        // they are not a process the app can ask about.
        if (!app_timezone_.empty()) {
            install_timezone_illusion(env_, app_timezone_);
        }
        unload_module();
    }

    void postServerSpecialize(const zygisk::ServerSpecializeArgs *) override {
        load_config_once();
        log_info(std::string("postServerSpecialize: enter sensor_enabled=") +
                 (config_.sensor_config_enabled ? "true" : "false"));
        const BuildSpoofResult build = spoof_build_fields(env_, config_);
        const PropertySpooferResult property =
            install_system_property_spoofer(api_, env_, config_, true);
        if (config_.sensor_config_enabled) {
            // SensorService lives in system_server on current target builds.
            // Installing here makes sensor-list and sensor-event spoofing apply
            // to every app through the normal SensorManager service.
            sensor_result_ = install_sensor_spoofer(api_, env_, config_, true);
        } else {
            log_info("postServerSpecialize: sensor disabled by config, skipping");
        }
        log_info("installed system_server native hooks");
        publish_status("system_server", build, &property, &sensor_result_);
    }

private:
    void reset_app_state() {
        role_ = ProcessRole::kOrdinaryApp;
        app_timezone_.clear();
        config_loaded_ = false;
        sensor_result_ = SensorSpooferResult();
        manager_timezone_applied_ = false;
        loaded_ok_ = false;
        loaded_error_ = ConfigError::kNoSource;
    }

    // Builds this process's status report from what the installers returned.
    StatusReport build_status_report(const BuildSpoofResult &build,
                                     const PropertySpooferResult *property,
                                     const SensorSpooferResult *sensor) const {
        StatusReport report;
        fill_config_status(&report);
        const status::InstallEvidence build_evidence{true, build.enabled, build.expected, build.applied, false};
        report.add("device_info", "build_fields", status::installation_state(build_evidence),
                   status::installation_detail(build_evidence));

        if (property != nullptr) {
            // execve interception logs an external getprop but cannot replace its output.
            // It is not a successful property reader and must not conceal this coverage gap.
            const int32_t readers = (property->jni_get ? 1 : 0) + (property->jni_get_long ? 1 : 0) +
                (property->libc_get ? 1 : 0) + (property->libc_read_callback ? 1 : 0) +
                (property->libc_read ? 1 : 0);
            const auto add_property = [&](const char *feature, bool requested) {
                const status::InstallEvidence evidence{property->active, requested, 5, readers, true};
                report.add(feature, "property_reads", status::installation_state(evidence),
                    status::installation_detail(evidence) + (requested ? " external-getprop-uncovered" : ""));
            };
            add_property("device_info", config_.enabled && config_.device_info_enabled);
            add_property("unique_identifier", config_.enabled && config_.unique_identifier_enabled && !config_.serial.empty());
            add_property("sim", config_.enabled && (!config_.gsm_sim_operator_numeric.empty() ||
                !config_.gsm_operator_numeric.empty() || !config_.gsm_sim_operator_alpha.empty() ||
                !config_.gsm_operator_alpha.empty() || !config_.gsm_sim_operator_iso_country.empty() ||
                !config_.gsm_operator_iso_country.empty()));
        }
        if (sensor != nullptr) add_sensor_status(&report, *sensor);
        return report;
    }

    void fill_config_status(StatusReport *report) const {
        if (config_loaded_ && loaded_ok_) report->set_config(loaded_);
        else report->set_config_failure(loaded_error_);
    }

    void add_sensor_status(StatusReport *report, const SensorSpooferResult &sensor) const {
        // In the disabled early path the installer is deliberately not called.
        const bool requested = config_.enabled && config_.sensor_config_enabled;
        const status::InstallEvidence list{true, requested, 2,
            sensor.on_transact ? (sensor.bridge ? 2 : 1) : 0, false};
        report->add("sensor", "sensor_list", status::installation_state(list),
            status::installation_detail(list) + " helpers=" + (sensor.bridge ? "yes" : "no") +
            " onTransact=" + (sensor.on_transact ? "yes" : "no"));
        const status::InstallEvidence precision{true, requested, 1, sensor.send_objects ? 1 : 0, false};
        report->add("sensor", "sensor_precision", status::installation_state(precision),
            status::installation_detail(precision) + " sendObjects=" + (sensor.send_objects ? "yes" : "no"));
    }

    // Phone and system_server cannot write the app's private directory (DAC +
    // SELinux MLS), so they publish into the root-owned spool. A failure here is
    // silent by contract: the hooked process must behave identically whether or
    // not the status file landed.
    void publish_status(const char *producer, const BuildSpoofResult &build,
                        const PropertySpooferResult *property,
                        const SensorSpooferResult *sensor) {
        const StatusReport report = build_status_report(build, property, sensor);
        if (!publish_spool_status(report, producer)) {
            log_warn(std::string("status: could not publish the ") + producer + " report");
        }
    }

    // The manager app's own report goes straight into its private directory; if
    // the directory is not there yet (first launch after install, because
    // Application.onCreate has not run), the write simply fails and the next
    // launch succeeds.
    void publish_app_status_for_manager() {
        StatusReport report;
        fill_config_status(&report);
        if (app_timezone_.empty()) {
            report.add("system_setting", "time_zone", StatusState::kSkipped, "no override");
        } else if (manager_timezone_applied_) {
            report.add("system_setting", "time_zone", StatusState::kOk, "cow-applied");
        } else {
            // `install_timezone_illusion` fails closed; saying "ok" here would
            // claim a CoW that was never installed.
            report.add("system_setting", "time_zone", StatusState::kFailed, "cow failed");
        }
        if (!publish_app_status(report)) {
            log_warn("status: could not publish the manager app report");
        }
    }

    // Loads the config once per process.
    //
    // Prefers direct disk config: it is available even when the companion
    // socket cannot be used, and in the two processes that keep the module the
    // uid is privileged enough to read it. Ordinary apps cannot open the
    // app-owned paths, so the companion serves them a trimmed, secret-free
    // timezone view instead.
    void load_config_once() {
        if (config_loaded_) return;
        config_loaded_ = true;

        LoadedConfig loaded = load_config_from_disk();
        if (!loaded.ok()) {
            // The companion is the fallback for processes that cannot read the
            // app's private directory -- every ordinary app, and any privileged
            // process that boots before the file is readable. It is tried even
            // when the disk copy parsed but was rejected: an ordinary app is
            // served a trimmed view, so the same rejection does not apply to it.
            LoadedConfig from_companion = load_config_from_companion(api_);
            if (from_companion.ok()) loaded = std::move(from_companion);
        }

        loaded_error_ = loaded.error;
        loaded_ok_ = loaded.ok();
        if (!loaded.ok()) {
            log_warn(std::string("submodule config unavailable (") +
                     config_error_name(loaded.error) + "); using compiled-in defaults");
            config_ = Config();
            return;
        }
        log_config_summary(loaded);
        loaded_ = std::move(loaded);
        config_ = loaded_.config;
    }

    static void log_config_summary(const LoadedConfig &loaded) {
        const Config &config = loaded.config;
        log_info(
            std::string("loaded submodule config from ") + loaded.source +
            " uniqueIdentifierEnabled=" + (config.unique_identifier_enabled ? "true" : "false") +
            " widevineLen=" + std::to_string(config.widevine_id.size()) +
            " locationConfigVersion=" + std::to_string(config.location_config_version) +
            " wifiConfigVersion=" + std::to_string(config.wifi_config_version) +
            " sensorConfigEnabled=" + (config.sensor_config_enabled ? "true" : "false") +
            " sensorBlacklist=" + std::to_string(config.sensor_blacklist.size()) +
            " sensorOverrides=" + std::to_string(config.sensor_overrides.size()) +
            " sensorInjections=" + std::to_string(config.sensor_injections.size()) +
            " systemSettingEnabled=" + (config.system_setting_enabled ? "true" : "false") +
            " timeZoneByPackage=" + std::to_string(config.time_zone_by_package.size()));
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
    // What load_config_once established, kept for the status report: the
    // document must be able to say "defaults, because syntax" rather than only
    // "ok".
    LoadedConfig loaded_;
    bool loaded_ok_ = false;
    ConfigError loaded_error_ = ConfigError::kNoSource;
    SensorSpooferResult sensor_result_;
    bool manager_timezone_applied_ = false;
};

REGISTER_ZYGISK_MODULE(ArirangZygisk)
REGISTER_ZYGISK_COMPANION(arirang::companion_handler)

} // namespace arirang

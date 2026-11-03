#pragma once

#include "config.hpp"
#include "config_source.hpp"
#include "status_document.hpp"

#include <string>
#include <vector>

namespace arirang {

// Collects one process's runtime-status components and writes the single
// document that process publishes.
//
// Deliberately not a registry with global state: a producer builds a
// StatusReport on the stack in the specialize callback, appends components as
// the installers return, and publishes once. That keeps the write inside the
// only window where the Zygisk API and the process's final uid are both
// available, and keeps every hook path free of status code.

struct StatusReport {
    std::vector<StatusComponent> components;

    // The config this process is serving, as loaded by config_source.
    void set_config(const LoadedConfig &loaded);
    // Convenience for the case where loading failed outright.
    void set_config_failure(ConfigError error);

    void add(const char *feature, const char *component, StatusState state,
             const std::string &detail = std::string());

    // Records the outcome of one install attempt: `succeeded` out of
    // `attempted` sub-hooks. Nothing attempted is "skipped", never "ok".
    void add_install(const char *feature, const char *component, int32_t attempted,
                     int32_t succeeded, const std::string &detail = std::string());

    // The config this process loaded, so the document can report which snapshot
    // it is actually serving.
    const Config &config() const { return config_; }
    const std::string &configSource() const { return config_source_; }
    ConfigError configError() const { return config_error_; }
    bool hasConfig() const { return has_config_; }

private:
    Config config_;
    std::string config_source_ = "none";
    ConfigError config_error_ = ConfigError::kNone;
    bool has_config_ = false;
};

// Writes `report` for the manager app's own process, into the app's private
// status directory. Requires no policy change: at this point the process runs
// as the app itself.
bool publish_app_status(const StatusReport &report);

// Writes `report` into the root-owned spool that the shell relay and the
// Xposed module in this process drain. Used by com.android.phone and
// system_server, which cannot write the app's private directory (DAC + MLS).
bool publish_spool_status(const StatusReport &report, const char *producer);

} // namespace arirang

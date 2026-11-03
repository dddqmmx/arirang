#include "status_reporter.hpp"

#include "arirang_build_config.hpp"
#include "logging.hpp"
#include "status_policy.hpp"
#include "status_writer.hpp"

#include <algorithm>
#include <string>

namespace arirang {
namespace {

// One file name per producer, so two producers can never interleave writes to
// the same inode.
constexpr const char *kAppDocument = "native-app.json";

void fill_config(StatusConfig *config, const Config &loaded, const std::string &source,
                 ConfigError error) {
    config->source = source;
    config->error = config_error_name(error);
    config->document_version = loaded.document_version;
    config->sections = {
        {"global", loaded.global_config_version},
        {"deviceInfo", loaded.device_info_config_version},
        {"uniqueIdentifier", loaded.unique_identifier_config_version},
        {"sim", loaded.sim_config_version},
        {"hookLog", loaded.hook_log_config_version},
        {"wifi", loaded.wifi_config_version},
        {"bluetooth", loaded.bluetooth_config_version},
        {"location", loaded.location_config_version},
        {"packageList", loaded.package_list_config_version},
        {"sensor", loaded.sensor_config_version},
        {"systemSetting", loaded.system_setting_config_version},
    };
}

// Drops components whose (feature, component) pair the app cannot render, so a
// typo here cannot invent a row in the UI.
void keep_known_components(StatusDocument *document) {
    auto &components = document->components;
    components.erase(
        std::remove_if(components.begin(), components.end(),
                       [](const StatusComponent &component) {
                           return !status::is_known_component(component.feature,
                                                              component.component);
                       }),
        components.end());
}

StatusDocument build_document(const StatusReport &report, StatusLayer layer, const char *producer,
                              const char *process_name, const char *process_role) {
    StatusDocument document;
    status::initialize_document(&document, layer, producer, process_name, process_role,
                                kModuleVersion);
    document.components = report.components;
    keep_known_components(&document);
    return document;
}

} // namespace

void StatusReport::set_config(const LoadedConfig &loaded) {
    if (!loaded.ok()) {
        set_config_failure(loaded.error);
        return;
    }
    config_ = loaded.config;
    config_error_ = ConfigError::kNone;
    config_source_ = loaded.source;
    has_config_ = true;
    add("core", "config_load", StatusState::kOk, loaded.source);
}

void StatusReport::set_config_failure(ConfigError error) {
    config_ = Config();
    config_error_ = error;
    config_source_ = "defaults";
    has_config_ = true;
    add("core", "config_load", StatusState::kDegraded, config_error_name(error));
}

void StatusReport::add(const char *feature, const char *component, StatusState state,
                       const std::string &detail) {
    components.push_back({feature, component, state, detail});
}

void StatusReport::add_install(const char *feature, const char *component, int32_t attempted,
                               int32_t succeeded, const std::string &detail) {
    const StatusState state = status::state_from_counts(
        attempted, attempted - succeeded, 0);
    add(feature, component, state, detail);
}

bool publish_app_status(const StatusReport &report) {
    StatusDocument document =
        build_document(report, StatusLayer::kNative, "app", "app", "manager_app");
    if (report.hasConfig()) {
        fill_config(&document.config, report.config(), report.configSource(),
                    report.configError());
    }
    // DE first, as the config does: it exists before unlock. The CE copy is the
    // pre-unlock fallback for the same reason.
    if (status::write_document(kStatusDirDe, kAppDocument, document)) return true;
    return status::write_document(kStatusDirCe, kAppDocument, document);
}

bool publish_spool_status(const StatusReport &report, const char *producer) {
    if (producer == nullptr || !status::is_valid_producer(producer)) return false;
    StatusDocument document =
        build_document(report, StatusLayer::kNative, producer, producer, producer);
    if (report.hasConfig()) {
        fill_config(&document.config, report.config(), report.configSource(),
                    report.configError());
    }
    // One subdirectory per producer: each writer only needs write access to its
    // own, and the relay reads them all.
    const std::string directory = std::string(kStatusSpoolDir) + "/" + producer;
    return status::write_document(directory.c_str(), "status.json", document);
}

} // namespace arirang

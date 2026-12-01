#include "sensor_spoofer.hpp"

#include "logging.hpp"
#include "runtime_config.hpp"
#include "sensor_aosp_bridge.hpp"
#include "sensor_precision.hpp"
#include "sensor_shared_state.hpp"
#include "sensor_vtable_patch.hpp"
#include "config.hpp"

#include <dlfcn.h>
#include <mutex>
#include <string>

namespace arirang {

namespace {

std::mutex s_install_mutex;
bool s_hooks_installed = false;
SensorSpooferResult last_install_result;

} // namespace

SensorSpooferResult install_sensor_spoofer(
    JNIEnv * /*env*/,
    const Config &config,
    bool should_spoof_system_server
) {
    SensorSpooferResult result;
    result.active = should_spoof_system_server;
    result.enabled = config.sensor_config_enabled;

    sensor::set_active_process(should_spoof_system_server);

    log_info(std::string("install_sensor_spoofer: called enabled=") +
             (config.sensor_config_enabled ? "true" : "false") +
             " system_server=" + (should_spoof_system_server ? "true" : "false"));

    if (!should_spoof_system_server) {
        log_info("sensor_spoofer: not system_server, skipping");
        return result;
    }
    initialize_runtime_config(config);
    if (!config.sensor_config_enabled) {
        log_info("sensor_spoofer: disabled by config");
        return result;
    }

    std::lock_guard<std::mutex> install_lock(s_install_mutex);
    if (s_hooks_installed) {
        log_info("sensor_spoofer: hooks already installed");
        result = last_install_result;
        result.already_installed = true;
        return result;
    }

    if (!sensor::init_aosp_helpers()) {
        log_warn("sensor_spoofer: AOSP helper initialization failed");
        return result;
    }
    result.bridge = true;

    // Best-effort dlopen fallback for processes in the default linker namespace;
    // when loaded from an isolated classloader namespace, the hook installers
    // resolve symbols directly from the already-loaded libsensor.so via
    // dl_iterate_phdr.
    void *libsensor = dlopen("libsensor.so", RTLD_NOW | RTLD_GLOBAL);
    if (libsensor == nullptr) {
        log_info("sensor_spoofer: dlopen libsensor.so unavailable in this namespace; using dl_iterate_phdr");
    }

    // Precision reduction hooks BitTube::sendObjects (the sensor-event write
    // path) and is independent of the sensor-list onTransact/vtable hook below.
    result.send_objects = install_send_objects_hook(libsensor);

    result.on_transact = install_on_transact_hook(libsensor);
    s_hooks_installed = result.send_objects || result.on_transact;
    last_install_result = result;
    return result;
}

} // namespace arirang

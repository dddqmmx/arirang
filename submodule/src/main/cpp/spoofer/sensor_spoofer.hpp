#pragma once

#include "config.hpp"
#include "zygisk.hpp"

#include <cstdint>

namespace arirang {

// What one sensor install attempt achieved. Three independent mechanisms, each
// of which can fail on its own while the others succeed -- which is exactly the
// kind of partial state the status layer exists to surface.
struct SensorSpooferResult {
    // The process was asked to spoof (gate from the caller's role).
    bool active = false;
    // The config enabled sensors at all.
    bool enabled = false;
    // A previous call already installed the hooks.
    bool already_installed = false;
    // AOSP C++ helper symbols resolved.
    bool bridge = false;
    // BnSensorServer::onTransact discovery hook (and therefore the vtable patch
    // it triggers) is in place.
    bool on_transact = false;
    // BitTube::sendObjects precision hook.
    bool send_objects = false;

    int32_t attempted() const { return 3; }
    int32_t installed() const {
        return (bridge ? 1 : 0) + (on_transact ? 1 : 0) + (send_objects ? 1 : 0);
    }
    bool complete() const { return installed() == attempted(); }
};

// Install SensorService::getSensorList hooks in system_server.
// Should only be called from postServerSpecialize.
SensorSpooferResult install_sensor_spoofer(
    zygisk::Api *api,
    JNIEnv *env,
    const Config &config,
    bool should_spoof_system_server
);

} // namespace arirang

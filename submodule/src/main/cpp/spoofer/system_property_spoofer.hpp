#pragma once

#include "config.hpp"
#include "zygisk.hpp"

namespace arirang {

// What one install attempt actually landed.
//
// The installer used to be void: every sub-hook returned a bool that the caller
// threw away, and `hooks_installed` was set true even when all of them failed.
// These fields are that information, so the runtime-status document can say
// "libc 3/4" instead of nothing at all.
struct PropertySpooferResult {
    // The process was asked to spoof at all (the caller's gate).
    bool active = false;
    // `hooks_installed` for this process: a second call is a no-op.
    bool already_installed = false;
    bool jni_get = false;
    bool jni_get_long = false;
    bool libc_get = false;
    bool libc_read_callback = false;
    bool libc_read = false;
    bool execve = false;
    bool libc_foreach = false;

    // External `getprop` spoofing requires both the execve hook (for single-key
    // lookups) and bionic's __system_property_foreach + read callback (for
    // no-argument full property dumps).
    bool execve_getprop_spoofed() const {
        return execve && libc_foreach && libc_read_callback;
    }

    int32_t attempted() const {
        return 6;
    }
    int32_t installed() const {
        return (jni_get ? 1 : 0) + (jni_get_long ? 1 : 0) + (libc_get ? 1 : 0) +
               (libc_read_callback ? 1 : 0) + (libc_read ? 1 : 0) +
               (execve_getprop_spoofed() ? 1 : 0);
    }
    // A partially installed property layer is the degraded case: real reads
    // already resolve differently depending on which entry point the caller
    // uses.
    bool complete() const { return installed() == attempted(); }
};

// Installs the SystemProperties spoofing layers in the current process:
//
//   1. JNI natives of android.os.SystemProperties (native_get,
//      native_get_long), which is where framework Java callers land;
//   2. bionic property readers (__system_property_get,
//      __system_property_read_callback, __system_property_read), which native
//      code and in-process command helpers use directly.
//
// `should_spoof_process` gates every hook: false installs nothing, and also
// switches the process-wide flag off so a previously installed layer goes
// quiet. Values come from the runtime config snapshot published here.
PropertySpooferResult install_system_property_spoofer(zygisk::Api *api,
                                                       JNIEnv *env,
                                                       const Config &config,
                                                       bool should_spoof_process);

} // namespace arirang

#pragma once

#include "config.hpp"

#include <cstdint>
#include <string>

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

// Installs the native libc SystemProperties spoofing layer in the current
// process (__system_property_get, __system_property_read_callback,
// __system_property_read, execve). Java-level SystemProperties hooks are
// installed in the same process by NativeSystemBridge and query
// lookup_property_override / lookup_long_property_override.
//
// `should_spoof_process` gates every hook: false installs nothing, and also
// switches the process-wide flag off so a previously installed layer goes
// quiet. Values come from the runtime config snapshot published here.
PropertySpooferResult install_system_property_spoofer(const Config &config,
                                                      bool should_spoof_process);

// Queries the active runtime config for a spoofed string or integer property
// value. Used by NativeSystemBridge's Java SystemProperties hooks so JNI and
// native libc readers share one policy and snapshot.
bool lookup_property_override(const char *key, std::string *out);
bool lookup_long_property_override(const char *key, int64_t *out);

// Temporarily bypasses all in-process property spoofing (libc and lookup
// helpers) on the calling thread so callers such as SimSystemPropertyHooks can
// snapshot genuine system properties before writing spoofed values.
void set_property_spoof_thread_bypass(bool bypass);
bool is_property_spoof_thread_bypassed();

} // namespace arirang

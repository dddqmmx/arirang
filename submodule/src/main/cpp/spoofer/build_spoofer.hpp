#pragma once

#include "config.hpp"

#include <jni.h>

namespace arirang {

// What one Build-write pass achieved.
//
// The setters used to swallow every missing field silently, which made "the
// device identity is spoofed" indistinguishable from "three of sixteen fields
// landed". These counts are what the runtime-status document reports instead.
struct BuildSpoofResult {
    // The config asked for Build spoofing at all.
    bool enabled = false;
    int32_t applied = 0;
    int32_t expected = 0;

    bool complete() const { return expected == 0 || applied == expected; }
};

BuildSpoofResult spoof_build_fields(JNIEnv *env, const Config &config);

} // namespace arirang

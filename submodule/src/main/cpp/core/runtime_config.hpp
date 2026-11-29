#pragma once

#include "config.hpp"

#include <memory>

namespace arirang {

// Process-wide immutable config snapshot shared by native hooks.
//
// IMPORTANT: this intentionally does NOT take or retain a zygisk::Api*. The
// Api handed to onLoad/preAppSpecialize/postAppSpecialize/preServerSpecialize/
// postServerSpecialize is only valid for the duration of that specialize
// callback -- calling api->connectCompanion() later (e.g. from inside a
// property/sensor hook that fires long after specialization finished) is an
// indirect call through a vtable that may already be invalid and crashes the
// host process. The snapshot is therefore seeded once during specialization
// and read-only afterwards; see runtime_config.cpp for why no runtime refresh
// is possible from a hooked process.
class RuntimeConfigStore {
public:
    // Publishes `config` as the snapshot every hook in this process reads.
    void publish(const Config &config);

    // Current snapshot, or nullptr before the first publish(). The returned
    // pointer stays valid for as long as the caller holds the shared_ptr, even
    // if another thread publishes a newer snapshot.
    std::shared_ptr<const Config> snapshot() const;

    // Wait-free, async-signal-safe raw pointer to the current snapshot, or
    // nullptr before the first publish(). Published snapshots are retained for
    // the lifetime of the process so callers running between fork/vfork and
    // execve never acquire libc++ shared_ptr spinlocks or observe dangling memory.
    const Config *raw_snapshot() const;
};

// The process-wide store. A function-local static in an inline function is
// ODR-safe and shares one instance across every translation unit.
RuntimeConfigStore &runtime_config_store();

inline void initialize_runtime_config(const Config &config) {
    runtime_config_store().publish(config);
}

inline std::shared_ptr<const Config> current_runtime_config() {
    return runtime_config_store().snapshot();
}

inline const Config *current_runtime_config_raw() {
    return runtime_config_store().raw_snapshot();
}

} // namespace arirang

#include "runtime_config.hpp"

#include <atomic>
#include <memory>
#include <mutex>
#include <vector>

namespace arirang {
namespace {

// Immutable process-wide config snapshot. It is seeded once per hooked process
// during specialization (while the Zygisk Api/companion is still valid) and
// then only read.
//
// There is deliberately no periodic refresh: the only processes that retain
// this module past specialization are system_server and com.android.phone, both
// of which run in the zygote SELinux domain and cannot read the app-private
// config directory, and the root companion socket is only safe to use during
// the specialize window (using a cached Api* later crashes the host process).
// So config is fixed for a hooked process's lifetime; the app applies changes
// by having the framework re-fork the affected process.
//
// Accessed through the legacy std::atomic_*(std::shared_ptr*) free functions
// rather than std::atomic<std::shared_ptr<>> because NDK r23b's libc++ does
// not provide the C++20 atomic<shared_ptr> specialization.
std::shared_ptr<const Config> g_snapshot;
std::atomic<const Config *> g_raw_snapshot{nullptr};
std::mutex g_retained_mutex;
std::vector<std::shared_ptr<const Config>> g_retained;

} // namespace

void RuntimeConfigStore::publish(const Config &config) {
    // The free atomic_* functions require the exact shared_ptr<const Config>
    // type, so the const conversion happens through a named local.
    std::shared_ptr<const Config> next = std::make_shared<Config>(config);
    const Config *raw = next.get();
    {
        std::lock_guard<std::mutex> lock(g_retained_mutex);
        g_retained.push_back(next);
    }
    g_raw_snapshot.store(raw, std::memory_order_release);
    std::atomic_store_explicit(&g_snapshot, std::move(next),
                               std::memory_order_release);
}

std::shared_ptr<const Config> RuntimeConfigStore::snapshot() const {
    return std::atomic_load_explicit(&g_snapshot, std::memory_order_acquire);
}

const Config *RuntimeConfigStore::raw_snapshot() const {
    return g_raw_snapshot.load(std::memory_order_acquire);
}

RuntimeConfigStore &runtime_config_store() {
    static RuntimeConfigStore store;
    return store;
}

} // namespace arirang

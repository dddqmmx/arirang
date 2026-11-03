#include "drm_plugin_targets.hpp"

#include "logging.hpp"

#include <dlfcn.h>
#include <sys/stat.h>
#include <unistd.h>

namespace arirang {
namespace drm_plugin {
namespace {

// Widevine moved from a HIDL plugin (libwvhidl) to an AIDL one (libwvaidl)
// across Android releases, and OEMs use several paths for the mediadrm
// engine. Probing all of them in one list keeps the caller from having to
// know which Android generation the device is on.
constexpr const char *kCandidateLibraries[] = {
    "/vendor/lib64/mediadrm/libwvdrmengine.so",
    "/vendor/lib64/libwvhidl.so",
    "/vendor/lib64/libwvaidl.so",
    "/system/lib64/mediadrm/libwvdrmengine.so",
};

constexpr int kPollIntervalMs = 500;

// True when `library_path` is currently mapped into this process.
bool is_library_loaded(const char *library_path) {
    if (library_path == nullptr) return false;

    // stat first: the path must exist as a file the HAL could have mapped.
    struct stat metadata {};
    if (stat(library_path, &metadata) != 0) return false;

    // RTLD_NOLOAD asks the linker for an existing mapping without loading.
    void *handle = dlopen(library_path, RTLD_NOW | RTLD_NOLOAD);
    if (handle == nullptr) return false;
    dlclose(handle);
    return true;
}

} // namespace

bool poll_candidates(AttemptInstall attempt_install, void *context, int timeout_ms) {
    if (attempt_install == nullptr) return false;

    int waited_ms = 0;
    do {
        for (const char *candidate : kCandidateLibraries) {
            if (!is_library_loaded(candidate)) continue;
            if (attempt_install(candidate, context)) return true;
        }
        if (waited_ms >= timeout_ms) break;
        usleep(kPollIntervalMs * 1000);
        waited_ms += kPollIntervalMs;
    } while (true);

    return false;
}

} // namespace drm_plugin
} // namespace arirang

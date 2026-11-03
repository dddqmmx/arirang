#pragma once

#include "config.hpp"

#include <jni.h>
#include <string>

namespace arirang {

// Per-app default-time-zone illusion (see submodule/doc/timezone_per_app_research.md).
//
// Policy -- which zone a package should see -- lives in timezone_policy.hpp and
// is tested on the host. This header is only the mechanism that installs it.
//
// The default time zone is resolved in-process from the globally-shared
// `persist.sys.timezone` property, so unlike sensors/locale it cannot be served
// from system_server. This helper instead gives a single specializing process a
// private copy-on-write view of the property area by:
//   1. `__system_property_find` to fault in and locate the timezone VMA,
//   2. replacing that VMA with MAP_ANONYMOUS|MAP_PRIVATE|MAP_FIXED,
//   3. restoring the bytes and patching the `prop_info` value + serial,
//   4. `mprotect` back to PROT_READ,
//   5. clearing the Java/ICU default so the next read hits the patched property.
//
// After it returns the only residue is an anonymous private data page --
// indistinguishable from a benign mapping state, with no Arirang code or hook
// left behind. The caller must still `DLCLOSE_MODULE_LIBRARY` out of the app.

// Applies the per-process timezone illusion so this process's default time zone
// becomes [timezone_id], then clears the Java/ICU default cache.
//
// Returns true only on a clean install (patched value, read-only private
// mapping, cleared Java default caches). Returns false when nothing was
// installed: the process keeps the real time zone. Failure is deliberate and
// fail-closed — there is no Java-only fallback, because seeding
// TimeZone.setDefault alone cannot produce a consistent illusion: the property
// stays real, handleBindApplication's own setDefault(null) reverts the java.util
// half, and the ICU half freezes on the spoofed zone, leaving a torn state that
// is a stronger fingerprint than consistently failing (research doc §12.1/§12.4).
//
// Safe to call at postAppSpecialize for ordinary apps only.
bool install_timezone_illusion(JNIEnv *env, const std::string &timezone_id);

} // namespace arirang
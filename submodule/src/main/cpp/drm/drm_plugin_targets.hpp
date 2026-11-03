#pragma once

namespace arirang {
namespace drm_plugin {

// Probes the known Widevine plugin libraries and calls `attempt_install` on
// each one that is ALREADY mapped into this process.
//
// The DRM HAL loads its plugin lazily, well after libarirang_drm_hook.so's
// constructor runs, so this polls: one pass over the candidates every 500 ms
// until `attempt_install` succeeds or `timeout_ms` elapses.
//
// Only already-loaded libraries are offered. dlopen(RTLD_NOLOAD) would load
// the plugin into a process that was about to unload it anyway, and the whole
// point of hooking the plugin is to observe a mapping the HAL created itself.
//
// Called once per loaded candidate. Returning true stops the poll.
using AttemptInstall = bool (*)(const char *library_path, void *context);

// Returns true as soon as `attempt_install` returns true for a candidate.
//
// The callback is a plain function pointer plus an opaque context rather than a
// std::function: this library is LD_PRELOADed into a vendor daemon, and
// std::function would pull libc++'s template vtables into its dynamic symbol
// table for no benefit (the callback never needs to capture).
bool poll_candidates(AttemptInstall attempt_install, void *context, int timeout_ms);

} // namespace drm_plugin
} // namespace arirang

#pragma once

#include "status_document.hpp"

#include <cstddef>
#include <cstdint>
#include <string>

namespace arirang {
namespace status {

// Pure policy for the runtime-status layer: the names both sides agree on, the
// aggregation rule, the component allowlist, and the per-boot identity. No
// JNI, no /proc, no file I/O -- every function here is exercised by the host
// test build.

// --- vocabulary ------------------------------------------------------------

const char *layer_name(StatusLayer layer);
bool parse_layer(const std::string &name, StatusLayer *out);

const char *state_name(StatusState state);
bool parse_state(const std::string &name, StatusState *out);

// The aggregation rule: the worst of two states, per enum order. Not a
// tie-break, an ordering -- kFailed < kDegraded < kSkipped < kUnknown < kOk.
StatusState worst(StatusState a, StatusState b);

// Folds per-component counts into one state. `attempted == 0` means nothing
// was even tried, which is "skipped", not "ok": a component that was never
// installed must never read as healthy.
StatusState state_from_counts(int32_t attempted, int32_t failed, int32_t degraded);

// --- component allowlist ---------------------------------------------------

// True when `feature` is a ConfigIds value this layer may report on. "core" is
// allowed for process-level components.
bool is_known_feature(const std::string &feature);

// True when (feature, component) is a pair the UI knows how to render. Unknown
// pairs are dropped by the app decoder instead of surfacing as a blank row, so
// a typo in a producer cannot invent a component.
bool is_known_component(const std::string &feature, const std::string &component);

// True when `producer` is safe to use as a file-name stem.
bool is_valid_producer(const std::string &producer);

// --- per-boot identity -----------------------------------------------------

// Derives the document's boot identity.
//
// `boot_id` is the content of /proc/sys/kernel/random/boot_id (may be empty:
// some OEM policies deny it to untrusted_app). When it is unavailable the
// identity falls back to `wall_ms - elapsed_ms` rounded down to a minute, which
// is stable across processes for one boot without needing a privileged read.
// Both sides call this with the same inputs, so the two derivations agree.
StatusBoot boot_identity(const std::string &boot_id, int64_t wall_ms, int64_t elapsed_ms);

// --- bounds ----------------------------------------------------------------

// Truncates `value` to at most `max_bytes` UTF-8 code points without splitting
// a multi-byte sequence, and replaces control characters with '?' so a detail
// string can never break the one-line JSON the reader expects.
std::string sanitize_text(const std::string &value, size_t max_bytes);

// Truncates to at most `max_bytes`, keeping the tail. Used for ids in details
// where the distinguishing part is the end.
std::string sanitize_tail(const std::string &value, size_t max_bytes);

} // namespace status
} // namespace arirang

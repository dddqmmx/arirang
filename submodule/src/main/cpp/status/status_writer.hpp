#pragma once

#include "status_document.hpp"

#include <cstdint>
#include <string>

namespace arirang {
namespace status {

// The mechanism half of the status layer: paths, atomic writes, and the two
// pieces of process identity the document needs. Everything here touches the
// filesystem or /proc, which is why it is separate from status_policy and not
// part of the host-test build.

// Writes `document` to `<dir>/<file>` atomically.
//
// Creates `dir` when missing (mode 0755, never through a symlink), writes a
// sibling temporary file, fsyncs, then renames over the destination and chmods
// it 0644. Every failure is silent by contract: a hooked process must never
// change what it does because a status file could not be written. Returns
// whether the file landed.
bool write_document(const char *dir, const char *file, const StatusDocument &document);

// Reads /proc/sys/kernel/random/boot_id, or an empty string when the kernel
// will not show it to this process.
std::string read_boot_id();

// Milliseconds since the epoch and since boot, as two separate clocks. The
// caller passes both to `boot_identity()` so that the clock fallback agrees
// across processes.
struct Clocks {
    int64_t wall_ms = 0;
    int64_t elapsed_ms = 0;
};

Clocks read_clocks();

// Fills the fields every producer sets identically: schema, boot, process,
// module version and generation time. Callers then add config and components.
void initialize_document(StatusDocument *document, StatusLayer layer, const char *producer,
                         const char *process_name, const char *process_role,
                         const char *module_version);

} // namespace status
} // namespace arirang

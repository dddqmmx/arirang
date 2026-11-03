#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace arirang {

// One `/proc/<pid>/maps` line, with the permission column already decoded.
struct MemoryRegion {
    uintptr_t start = 0;
    uintptr_t end = 0;
    bool readable = false;
    bool writable = false;
    bool executable = false;
    bool private_mapping = false;
    // PROT_READ|PROT_WRITE|PROT_EXEC form, for handing straight to mprotect.
    int protection = 0;
    std::string path;
};

// Parses one maps line. Returns false for a malformed line, a zero-length or
// inverted range, or a line with fewer than the three mandatory columns.
bool parse_maps_line(const char *line, MemoryRegion *out);

// Reads and parses a maps file. Stops after `max_regions` lines so a
// pathological mapping table cannot exhaust memory; malformed lines are
// skipped rather than aborting the read.
std::vector<MemoryRegion> read_maps_file(const char *path, size_t max_regions);

// Reads /proc/self/maps.
std::vector<MemoryRegion> read_self_maps(size_t max_regions = 65536);

// Region fully containing [addr, addr+size). Returns nullptr when no single
// region covers the whole range. `addr` is expected to be untagged already.
const MemoryRegion *find_region(const std::vector<MemoryRegion> &regions,
                                uintptr_t addr,
                                size_t size);

// Clears AArch64 top-byte-ignore / MTE tags (bits 56-63). Binder objects and
// heap pointers handed to us may carry a tag that must be stripped before any
// comparison against a maps range.
uintptr_t untag_pointer(uintptr_t address);

} // namespace arirang

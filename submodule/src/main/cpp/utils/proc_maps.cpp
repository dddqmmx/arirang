#include "proc_maps.hpp"

#include <cstdio>
#include <sys/mman.h>

namespace arirang {
namespace {

const char *trim_leading_space(const char *text) {
    while (*text == ' ' || *text == '\t') ++text;
    return text;
}

} // namespace

bool parse_maps_line(const char *line, MemoryRegion *out) {
    if (line == nullptr || out == nullptr) return false;

    unsigned long long start = 0;
    unsigned long long end = 0;
    unsigned long long offset = 0;
    unsigned long long inode = 0;
    char permissions[8] = {};
    char device[32] = {};
    char path[512] = {};
    // Columns: address perms offset dev inode pathname. The pathname is
    // optional (anonymous mappings omit it) and may contain spaces, which the
    // %[^\n] conversion accepts up to the buffer bound.
    const int fields = std::sscanf(
        line, "%llx-%llx %7s %llx %31s %llu %511[^\n]",
        &start, &end, permissions, &offset, device, &inode, path);
    if (fields < 3) return false;
    if (start == 0 || start >= end) return false;

    MemoryRegion region;
    region.start = static_cast<uintptr_t>(start);
    region.end = static_cast<uintptr_t>(end);
    region.readable = permissions[0] == 'r';
    region.writable = permissions[1] == 'w';
    region.executable = permissions[2] == 'x';
    region.private_mapping = permissions[3] == 'p';
    region.protection = (region.readable ? PROT_READ : 0) |
                        (region.writable ? PROT_WRITE : 0) |
                        (region.executable ? PROT_EXEC : 0);
    if (fields >= 7) region.path = trim_leading_space(path);
    *out = std::move(region);
    return true;
}

std::vector<MemoryRegion> read_maps_file(const char *path, size_t max_regions) {
    std::vector<MemoryRegion> regions;
    if (path == nullptr || max_regions == 0) return regions;

    FILE *file = std::fopen(path, "re");
    if (file == nullptr) return regions;
    regions.reserve(256);

    char line[1024];
    while (regions.size() < max_regions && std::fgets(line, sizeof(line), file) != nullptr) {
        MemoryRegion region;
        if (parse_maps_line(line, &region)) regions.push_back(std::move(region));
    }
    std::fclose(file);
    return regions;
}

std::vector<MemoryRegion> read_self_maps(size_t max_regions) {
    return read_maps_file("/proc/self/maps", max_regions);
}

const MemoryRegion *find_region(const std::vector<MemoryRegion> &regions,
                                uintptr_t addr,
                                size_t size) {
    if (size == 0 || addr > UINTPTR_MAX - size) return nullptr;
    for (const auto &region : regions) {
        if (addr >= region.start && addr + size <= region.end) return &region;
    }
    return nullptr;
}

uintptr_t untag_pointer(uintptr_t address) {
    return address & ((static_cast<uintptr_t>(1) << 56) - 1);
}

} // namespace arirang

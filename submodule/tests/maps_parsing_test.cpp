#include "harness.hpp"
#include "utils/proc_maps.hpp"

#include <cstdio>
#include <cstring>
#include <sys/mman.h>
#include <vector>

using namespace arirang;

namespace {

MemoryRegion parse(const char *line) {
    MemoryRegion region;
    const bool ok = parse_maps_line(line, &region);
    EXPECT_TRUE(ok);
    return region;
}

} // namespace

ARIRANG_TEST(maps_parsing_decodes_permissions_and_path) {
    const MemoryRegion region = parse(
        "7f1234500000-7f1234600000 r-xp 00000000 fd:01 1234 /system/lib64/libc.so\n");

    EXPECT_EQ(region.start, uintptr_t{0x7f1234500000ULL});
    EXPECT_EQ(region.end, uintptr_t{0x7f1234600000ULL});
    EXPECT_TRUE(region.readable);
    EXPECT_FALSE(region.writable);
    EXPECT_TRUE(region.executable);
    EXPECT_TRUE(region.private_mapping);
    EXPECT_EQ(region.path, std::string("/system/lib64/libc.so"));

    // The decoded protection mask is what mprotect receives later, so it must
    // agree with the permission column rather than being recomputed elsewhere.
    const int expected = PROT_READ | PROT_EXEC;
    EXPECT_EQ(region.protection, expected);
}

ARIRANG_TEST(maps_parsing_handles_anonymous_and_shared_mappings) {
    const MemoryRegion anon = parse("7f0000000000-7f0000001000 rw-p 00000000 00:00 0 \n");
    EXPECT_TRUE(anon.writable);
    EXPECT_TRUE(anon.private_mapping); // 'p' -> private
    EXPECT_EQ(anon.path, std::string(""));

    const MemoryRegion shared =
        parse("7f0000001000-7f0000002000 r--s 00000000 00:00 0 /dev/__properties__/props_ctx\n");
    EXPECT_FALSE(shared.writable);
    EXPECT_FALSE(shared.private_mapping);
    EXPECT_EQ(shared.path, std::string("/dev/__properties__/props_ctx"));
}

ARIRANG_TEST(maps_parsing_preserves_spaces_in_paths) {
    // Deleted mappings and paths with spaces are common enough on Android that
    // truncating at the first space would misclassify a region.
    const MemoryRegion region = parse(
        "7f0000000000-7f0000001000 r-xp 00001000 fd:01 99 /data/app/com.example-x/base.apk (deleted)\n");
    EXPECT_EQ(region.path, std::string("/data/app/com.example-x/base.apk (deleted)"));
}

ARIRANG_TEST(maps_parsing_rejects_malformed_lines) {
    MemoryRegion region;
    EXPECT_FALSE(parse_maps_line("", &region));
    EXPECT_FALSE(parse_maps_line(nullptr, &region));
    EXPECT_FALSE(parse_maps_line("not a maps line", &region));
    EXPECT_FALSE(parse_maps_line("zz00-7f10 r-xp 0 fd:01 1 /x\n", &region)); // not hex
    EXPECT_FALSE(parse_maps_line("7f10-7f00 r-xp 0 fd:01 1 /x\n", &region)); // inverted
    EXPECT_FALSE(parse_maps_line("7f00-7f00 r-xp 0 fd:01 1 /x\n", &region)); // empty range
    EXPECT_FALSE(parse_maps_line("0000-7f00 r-xp 0 fd:01 1 /x\n", &region)); // page zero is impossible
}

ARIRANG_TEST(maps_parsing_reads_a_file_and_skips_bad_lines) {
    const char *path = "arirang_maps_test_fixture";
    FILE *file = std::fopen(path, "we");
    ASSERT_TRUE(file != nullptr);
    std::fputs("7f0000000000-7f0000001000 r-xp 0 fd:01 1 /a.so\n", file);
    std::fputs("garbage\n", file);
    std::fputs("7f0000002000-7f0000003000 rw-p 0 00:00 0 [heap]\n", file);
    std::fclose(file);

    const std::vector<MemoryRegion> regions = read_maps_file(path, 10);
    std::remove(path);

    ASSERT_EQ(regions.size(), size_t{2});
    EXPECT_EQ(regions[0].path, std::string("/a.so"));
    EXPECT_EQ(regions[1].path, std::string("[heap]"));
}

ARIRANG_TEST(maps_parsing_honours_the_region_cap) {
    const char *path = "arirang_maps_test_cap";
    FILE *file = std::fopen(path, "we");
    ASSERT_TRUE(file != nullptr);
    for (int i = 0; i < 5; ++i) {
        std::fprintf(file, "%llx-%llx r--p 0 fd:01 1 /r%d.so\n",
                     0x1000ULL * (i + 1), 0x1000ULL * (i + 2), i);
    }
    std::fclose(file);

    const std::vector<MemoryRegion> regions = read_maps_file(path, 3);
    std::remove(path);
    // A hard cap is what keeps a pathological mapping table from exhausting
    // memory in system_server, so it must truncate rather than grow.
    EXPECT_EQ(regions.size(), size_t{3});
}

ARIRANG_TEST(maps_lookup_requires_one_region_to_cover_the_whole_range) {
    const std::vector<MemoryRegion> regions = {
        parse("1000-2000 r-xp 0 fd:01 1 /a.so\n"),
        parse("2000-3000 r--p 0 fd:01 1 /a.so\n"),
    };

    EXPECT_TRUE(find_region(regions, 0x1000, 4) == &regions[0]);
    EXPECT_TRUE(find_region(regions, 0x2000, 4) == &regions[1]);

    // A range spanning the boundary is not covered by either region alone.
    EXPECT_TRUE(find_region(regions, 0x1ffe, 4) == nullptr);
    EXPECT_TRUE(find_region(regions, 0x3000, 4) == nullptr);
    EXPECT_TRUE(find_region(regions, 0x0fff, 4) == nullptr);

    // Zero-length and overflowing ranges are rejected instead of matching a
    // region at the very top of the address space.
    EXPECT_TRUE(find_region(regions, 0x1000, 0) == nullptr);
    EXPECT_TRUE(find_region(regions, UINTPTR_MAX, 4) == nullptr);
}

ARIRANG_TEST(maps_untag_strips_top_byte_ignore_bits) {
    const uintptr_t tagged = 0xb400000012345678ULL;
    EXPECT_EQ(untag_pointer(tagged), uintptr_t{0x0000000012345678ULL});
    // An untagged pointer is unchanged.
    EXPECT_EQ(untag_pointer(0x0000007f12345678ULL), uintptr_t{0x0000007f12345678ULL});
}

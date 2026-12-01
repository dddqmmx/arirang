#include "harness.hpp"
#include "drm/injector_policy.hpp"

#include <cstring>
#include <limits>

using namespace arirang::injector;

namespace {

MapEntry mapping(uintptr_t start, uintptr_t end, const char *path,
                 const char *perms = "rw-p") {
    MapEntry entry{start, end, {}, path};
    std::memcpy(entry.perms, perms, sizeof(entry.perms));
    return entry;
}

} // namespace

ARIRANG_TEST(injector_stack_scratch_keeps_path_above_call_frames) {
    const std::vector<MapEntry> maps = {mapping(0x100000, 0x140000, "[stack]")};
    constexpr uintptr_t sp = 0x13fff8;
    constexpr size_t path_len = 73;
    uintptr_t string_addr = 0;
    uintptr_t call_sp = 0;

    ASSERT_TRUE(select_stack_scratch(maps, sp, path_len, &string_addr, &call_sp));
    EXPECT_EQ(string_addr & 0xf, uintptr_t{0});
    EXPECT_EQ(call_sp & 0xf, uintptr_t{0});
    EXPECT_GE(call_sp - maps[0].start, uintptr_t{64 * 1024});
    EXPECT_LT(call_sp, string_addr);
    EXPECT_LE(string_addr + path_len, sp);
}

ARIRANG_TEST(injector_stack_scratch_preserves_sp_tag_and_handles_stack_top) {
    // A thread stack need not have a [stack] label. Only the mapping containing
    // its saved SP is eligible, even when it is at the mapping's upper bound.
    const std::vector<MapEntry> maps = {
        mapping(0x200000, 0x240000, ""),
        mapping(0x100000, 0x140000, "[anon:stack_and_tls:123]"),
    };
    constexpr uintptr_t tag = 0xb400000000000000ULL;
    uintptr_t string_addr = 0;
    uintptr_t call_sp = 0;
    ASSERT_TRUE(select_stack_scratch(maps, tag | 0x140000, 100, &string_addr, &call_sp));
    EXPECT_EQ(string_addr & 0xff00000000000000ULL, tag);
    EXPECT_EQ(call_sp & 0xff00000000000000ULL, tag);
    EXPECT_GE(call_sp & 0x00ffffffffffffffULL, maps[1].start + 64 * 1024);
    EXPECT_LT(string_addr & 0x00ffffffffffffffULL, maps[1].end);
}

ARIRANG_TEST(injector_stack_scratch_rejects_shallow_or_non_private_stacks) {
    uintptr_t string_addr = 0x55;
    uintptr_t call_sp = 0x66;
    const std::vector<MapEntry> maps = {mapping(0x100000, 0x140000, "[stack]")};
    EXPECT_FALSE(select_stack_scratch(maps, 0x110100, 100, &string_addr, &call_sp));
    EXPECT_FALSE(select_stack_scratch(maps, 0x140010, 100, &string_addr, &call_sp));
    EXPECT_EQ(string_addr, uintptr_t{0x55});
    EXPECT_EQ(call_sp, uintptr_t{0x66});

    for (const char *perms : {"rw-s", "r--p", "---p"}) {
        const std::vector<MapEntry> invalid = {mapping(0x100000, 0x140000, "[stack]", perms)};
        EXPECT_FALSE(select_stack_scratch(invalid, 0x140000, 100, &string_addr, &call_sp));
    }
}

ARIRANG_TEST(injector_scratch_fallback_prefers_anonymous_mapping_over_scudo) {
    std::vector<MapEntry> maps = {
        mapping(0x100000, 0x140000, "[anon:scudo:primary]"),
        mapping(0x200000, 0x240000, "/system/lib64/libc.so"),
        mapping(0x300000, 0x340000, ""),
    };
    EXPECT_TRUE(find_rw_scratch(maps, 100) == &maps[2]);
    maps.pop_back();
    EXPECT_TRUE(find_rw_scratch(maps, 100) == &maps[1]);
    maps.pop_back();
    EXPECT_TRUE(find_rw_scratch(maps, 100) == &maps[0]);
}

ARIRANG_TEST(injector_scratch_fallback_rejects_stacks_shared_and_small_mappings) {
    const std::vector<MapEntry> maps = {
        mapping(0x100000, 0x140000, "[stack]"),
        mapping(0x200000, 0x240000, "[anon:stack_and_tls:123]"),
        mapping(0x300000, 0x340000, "", "rw-s"),
        mapping(0x400000, 0x440000, "/system/lib64/libc.so", "r--p"),
        mapping(0x500000, 0x500100, ""),
        mapping(0x600000, 0x600100, "[anon:scudo:primary]"),
    };
    EXPECT_TRUE(find_rw_scratch(maps, 100) == nullptr);
    const std::vector<MapEntry> small = {mapping(0x100000, 0x102000, "")};
    EXPECT_TRUE(find_rw_scratch(small, 0x2000) == nullptr);
}

ARIRANG_TEST(injector_scratch_rejects_length_overflow) {
    const std::vector<MapEntry> maps = {mapping(0x100000, 0x140000, "")};
    uintptr_t string_addr = 0;
    uintptr_t call_sp = 0;
    const size_t oversized = std::numeric_limits<size_t>::max();
    EXPECT_FALSE(select_stack_scratch(maps, 0x140000, oversized, &string_addr, &call_sp));
    EXPECT_TRUE(find_rw_scratch(maps, oversized) == nullptr);
}

ARIRANG_TEST(injector_remote_return_requires_sigsegv_at_zero_pc) {
    EXPECT_TRUE(is_remote_call_return(SIGSEGV, 0));
    EXPECT_FALSE(is_remote_call_return(SIGSEGV, 0x1234));
    for (const int sig : {SIGBUS, SIGILL, SIGABRT, SIGFPE, SIGSYS}) {
        EXPECT_TRUE(is_fatal_fault_signal(sig));
        EXPECT_FALSE(is_remote_call_return(sig, 0));
        EXPECT_FALSE(is_remote_call_return(sig, 0x1234));
    }
    EXPECT_TRUE(is_fatal_fault_signal(SIGSEGV));
    for (const int sig : {SIGUSR1, SIGALRM, SIGSTOP, SIGTRAP}) {
        EXPECT_FALSE(is_fatal_fault_signal(sig));
        EXPECT_FALSE(is_remote_call_return(sig, 0));
    }
}

ARIRANG_TEST(injector_remote_resume_delivers_async_signals_and_suppresses_debug_stops) {
    for (const int sig : {SIGUSR1, SIGUSR2, SIGALRM, SIGCHLD, SIGTERM, SIGCONT}) {
        EXPECT_EQ(remote_resume_signal(sig), sig);
    }
    EXPECT_EQ(remote_resume_signal(SIGSTOP), 0);
    EXPECT_EQ(remote_resume_signal(SIGTRAP), 0);
}

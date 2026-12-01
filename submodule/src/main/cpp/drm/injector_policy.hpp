#pragma once

#include <csignal>
#include <cstddef>
#include <cstdint>
#include <limits>
#include <string>
#include <vector>

namespace arirang::injector {

struct MapEntry {
    uintptr_t start;
    uintptr_t end;
    char perms[5];
    std::string path;
};

inline bool is_private_rw(const MapEntry &e, size_t min_size) {
    return e.perms[0] == 'r' && e.perms[1] == 'w' && e.perms[3] == 'p' &&
           e.end > e.start && (e.end - e.start) >= min_size;
}

inline bool is_stack_mapping(const std::string &path) {
    return path == "[stack]" || path.find("stack_and_tls") != std::string::npos;
}

inline bool select_stack_scratch(const std::vector<MapEntry> &maps,
                                 uintptr_t sp,
                                 size_t path_len,
                                 uintptr_t *out_string_addr,
                                 uintptr_t *out_call_sp) {
    // Leave 64 KiB below the scratch slot for dlopen's own stack frames.
    constexpr size_t kMinStackHeadroom = 64 * 1024;
    constexpr size_t kOverhead = kMinStackHeadroom + 0x100 + 15 + 0x40;
    if (path_len > std::numeric_limits<size_t>::max() - kOverhead) return false;
    const size_t reserve = (path_len + 0x100 + 15) & ~static_cast<size_t>(15);
    const uintptr_t untagged_sp = sp & ((static_cast<uintptr_t>(1) << 56) - 1);

    for (const auto &e : maps) {
        if (!is_private_rw(e, kMinStackHeadroom + reserve + 0x40)) continue;
        if (untagged_sp < e.start || untagged_sp > e.end) continue;
        if (untagged_sp - e.start < kMinStackHeadroom + reserve + 0x40) return false;
        const uintptr_t str_addr = (sp - reserve) & ~static_cast<uintptr_t>(0xF);
        const uintptr_t new_sp = (str_addr - 0x20) & ~static_cast<uintptr_t>(0xF);
        *out_string_addr = str_addr;
        *out_call_sp = new_sp;
        return true;
    }
    return false;
}

// Only used when the stopped thread's stack lacks headroom. Other HAL Binder
// threads keep running, and Android 15-17 devices may tag Scudo slabs with MTE.
inline const MapEntry *find_rw_scratch(const std::vector<MapEntry> &maps, size_t path_len) {
    if (path_len > std::numeric_limits<size_t>::max() - 0x100) return nullptr;
    const size_t floor = path_len + 0x100;
    const size_t fallback_floor = floor > 4096 ? floor : 4096;

    // Prefer unnamed private anonymous mappings, then non-stack/non-Scudo ones.
    for (const auto &e : maps) {
        if (is_private_rw(e, fallback_floor) && e.path.empty()) return &e;
    }
    for (const auto &e : maps) {
        if (is_private_rw(e, fallback_floor) &&
            !is_stack_mapping(e.path) &&
            e.path.find("[anon:scudo:") == std::string::npos) {
            return &e;
        }
    }
    // Last resort: Scudo primary or libc_malloc.
    for (const auto &e : maps) {
        if (!is_private_rw(e, floor)) continue;
        if (e.path.find("[anon:scudo:primary]") != std::string::npos ||
            e.path.find("[anon:libc_malloc]") != std::string::npos) {
            return &e;
        }
    }
    return nullptr;
}

inline bool is_remote_call_return(int stop_sig, uint64_t pc) {
    return stop_sig == SIGSEGV && pc == 0;
}

inline bool is_fatal_fault_signal(int sig) {
    return sig == SIGSEGV || sig == SIGBUS || sig == SIGILL ||
           sig == SIGABRT || sig == SIGFPE || sig == SIGSYS;
}

inline int remote_resume_signal(int stop_sig) {
    // Suppress debugger stops; deliver asynchronous signals to their handlers.
    return stop_sig == SIGSTOP || stop_sig == SIGTRAP ? 0 : stop_sig;
}

} // namespace arirang::injector

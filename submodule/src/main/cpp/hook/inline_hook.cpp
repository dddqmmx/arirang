#include "inline_hook.hpp"

#include "aarch64.hpp"
#include "logging.hpp"

#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <sys/mman.h>
#include <unistd.h>

#ifndef MAP_FIXED_NOREPLACE
// Linux 4.17 之后提供 MAP_FIXED_NOREPLACE。旧内核会忽略这个 bit，
// mmap 会把传入地址当作普通 hint；后续代码会再次校验返回地址是否在
// AArch64 B 指令可达范围内，因此旧内核上也能安全降级。
#define MAP_FIXED_NOREPLACE 0x100000
#endif

namespace arirang {
namespace {

using namespace arirang::aarch64;

// 本文件有意把每个步骤拆成小函数，并通过早返回处理错误路径，避免单个
// 函数内出现超过三层的控制流嵌套。这样修改底层机器码时更容易审计。

// 近距 relay 页内的布局：handler 分发桩 + 原指令回调桩。
constexpr size_t kBranchDispatchSize = 32;
constexpr size_t kBranchRelaySize = 64;

// 目标 -> relay 的单条 B 指令在探测 relay 页时的上限。留出余量，避免正好
// 落在 ±128MB 边界上。
constexpr uintptr_t kRelaySearchLimit = 120u * 1024u * 1024u;

std::mutex g_install_mutex;

struct BranchPatchSite {
    // 被 B 指令覆盖的字节偏移（跳过 BTI / PAC 前缀）。
    size_t offset = 0;
    // 被跳过的 PAC 指令字，0 表示没有。
    uint32_t pac_instruction = 0;
};

BranchPatchSite select_branch_patch_site(const uint32_t *target_words) {
    BranchPatchSite site;
    if (is_bti(target_words[0])) site.offset = sizeof(uint32_t);

    const uint32_t next = target_words[site.offset / sizeof(uint32_t)];
    if (is_pac_prologue(next)) {
        site.pac_instruction = next;
        site.offset += sizeof(uint32_t);
    }
    return site;
}

bool page_span_for(void *addr, size_t length, uintptr_t *aligned, size_t *span) {
    const long page_size = sysconf(_SC_PAGESIZE);
    if (page_size <= 0 || length == 0) return false;

    const auto base = reinterpret_cast<uintptr_t>(addr);
    if (base > UINTPTR_MAX - length) return false;
    *aligned = base & ~static_cast<uintptr_t>(page_size - 1);
    *span = (base + length) - *aligned;
    return true;
}

bool set_page_protection(void *addr, size_t length, int protection) {
    uintptr_t aligned = 0;
    size_t span = 0;
    if (!page_span_for(addr, length, &aligned, &span)) return false;

    return mprotect(reinterpret_cast<void *>(aligned), span, protection) == 0;
}

bool unprotect_page(void *addr, size_t length) {
    // 目标页在写入期间仍保持可执行。如果临时去掉 EXEC，其他线程正好执行
    // 同一页代码时会直接崩溃；因此这里使用 R+W+X 作为很短的补丁窗口。
    return set_page_protection(addr, length, PROT_READ | PROT_WRITE | PROT_EXEC);
}

bool reprotect_page(void *addr, size_t length) {
    return set_page_protection(addr, length, PROT_READ | PROT_EXEC);
}

void clear_instruction_cache(void *start, size_t length) {
    auto *begin = static_cast<char *>(start);
    __builtin___clear_cache(begin, begin + length);
}

bool make_trampoline_rx(void *trampoline, size_t length, const char *tag) {
    if (mprotect(trampoline, length, PROT_READ | PROT_EXEC) == 0) {
        clear_instruction_cache(trampoline, length);
        return true;
    }

    log_warn(std::string(tag) + ": mprotect RX failed for trampoline");
    return false;
}

bool page_hint_near_target(uintptr_t target_addr,
                           uintptr_t offset,
                           int direction,
                           size_t page_size,
                           uintptr_t *hint) {
    if (direction < 0 && target_addr < offset) return false;
    if (direction > 0 && UINTPTR_MAX - target_addr < offset) return false;

    const uintptr_t raw = direction > 0 ? target_addr + offset : target_addr - offset;
    *hint = raw & ~static_cast<uintptr_t>(page_size - 1);
    return *hint != 0;
}

void *try_map_nearby_page(uintptr_t target_addr,
                          uintptr_t offset,
                          int direction,
                          size_t page_size) {
    uintptr_t hint = 0;
    if (!page_hint_near_target(target_addr, offset, direction, page_size, &hint)) {
        return nullptr;
    }

    void *result = mmap(reinterpret_cast<void *>(hint), page_size, PROT_READ | PROT_WRITE,
                        MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0);
    if (result == MAP_FAILED) return nullptr;

    const auto mapped_addr = reinterpret_cast<uintptr_t>(result);
    if (branch_reachable(target_addr, mapped_addr)) return result;

    munmap(result, page_size);
    return nullptr;
}

void *allocate_nearby_trampoline(uintptr_t target_addr, size_t page_size) {
    const int directions[] = {1, -1};

    // 单条 B 指令只能跳转 +/-128MB。按页向两侧探测，找到一个足够近的
    // RW 页面后再把它变成 RX trampoline。
    for (uintptr_t offset = page_size; offset < kRelaySearchLimit; offset += page_size) {
        for (const int direction : directions) {
            void *result = try_map_nearby_page(target_addr, offset, direction, page_size);
            if (result != nullptr) return result;
        }
    }

    return nullptr;
}

bool patch_target_with_branch(void *target,
                              uint32_t branch_instruction,
                              uint32_t original_instruction) {
    if (!unprotect_page(target, sizeof(uint32_t))) {
        log_warn("inline_hook_branch: mprotect failed");
        return false;
    }

    // 入口只写一条对齐的 32-bit B 指令。其他线程取指时看到的是旧指令或
    // 完整新指令，不会看到撕裂的一半机器码。
    auto *target_word = reinterpret_cast<uint32_t *>(target);
    uint32_t expected = original_instruction;
    if (!__atomic_compare_exchange_n(target_word, &expected, branch_instruction, false,
                                     __ATOMIC_RELEASE, __ATOMIC_ACQUIRE)) {
        reprotect_page(target, sizeof(uint32_t));
        log_warn("inline_hook_branch: target changed before patch publication");
        return false;
    }
    clear_instruction_cache(target, sizeof(uint32_t));

    if (!reprotect_page(target, sizeof(uint32_t))) {
        expected = branch_instruction;
        __atomic_compare_exchange_n(target_word, &expected, original_instruction, false,
                                    __ATOMIC_RELEASE, __ATOMIC_ACQUIRE);
        clear_instruction_cache(target, sizeof(uint32_t));
        reprotect_page(target, sizeof(uint32_t));
        log_warn("inline_hook_branch: protection restore failed; patch rolled back");
        return false;
    }

    return true;
}

// 构造 relay 页的两段桩：
//   [0, 32)  handler 分发桩：可选 AUTIASP/AUTIBSP + 绝对跳转 handler
//   [32, ..) 原指令桩：复制的 BTI/PAC 前缀 + 被覆盖的那条指令 + 跳回原函数
bool prepare_branch_trampoline(void *trampoline,
                               size_t page_size,
                               void *target,
                               const BranchPatchSite &site,
                               void *handler,
                               void **original_entry) {
    // 近 trampoline 仍然使用 LDR/BR 加 64-bit 绝对地址，因此 handler 可以在
    // 任意地址；只有 target -> trampoline 这一跳受 B 指令范围限制。
    auto *dispatch = static_cast<uint8_t *>(trampoline);
    const uint32_t authenticate = pac_authenticate_for(site.pac_instruction);
    if (authenticate != 0) {
        std::memcpy(dispatch, &authenticate, sizeof(authenticate));
        encode_absolute_jump(reinterpret_cast<uint32_t *>(dispatch + sizeof(uint32_t)), handler);
    } else {
        encode_absolute_jump(reinterpret_cast<uint32_t *>(dispatch), handler);
    }

    if (original_entry != nullptr) {
        auto *original = static_cast<uint8_t *>(trampoline) + kBranchDispatchSize;
        if (site.offset != 0) std::memcpy(original, target, site.offset);
        std::memcpy(original + site.offset, static_cast<uint8_t *>(target) + site.offset,
                    sizeof(uint32_t));

        const size_t branch_offset = site.offset + sizeof(uint32_t);
        uint32_t return_branch = 0;
        if (!encode_branch(reinterpret_cast<uintptr_t>(original + branch_offset),
                           reinterpret_cast<uintptr_t>(target) + branch_offset,
                           &return_branch)) {
            log_warn("inline_hook_branch: original trampoline return is out of range");
            return false;
        }
        std::memcpy(original + branch_offset, &return_branch, sizeof(return_branch));
        *original_entry = original;
    }
    return make_trampoline_rx(trampoline, page_size, "inline_hook_branch");
}

bool install_branch_hook(void *target, void *handler, void **out_trampoline) {
    if (target == nullptr || handler == nullptr ||
        (reinterpret_cast<uintptr_t>(target) & 3u) != 0) {
        return false;
    }

    const auto *target_words = static_cast<const uint32_t *>(target);
    const BranchPatchSite site = select_branch_patch_site(target_words);
    auto *patch_target = static_cast<uint8_t *>(target) + site.offset;
    const uint32_t original_instruction = __atomic_load_n(
        reinterpret_cast<uint32_t *>(patch_target), __ATOMIC_ACQUIRE);
    if (out_trampoline != nullptr && is_pc_relative(original_instruction)) {
        log_warn("inline_hook_branch: first instruction cannot be replayed safely");
        return false;
    }

    const long page_size = sysconf(_SC_PAGESIZE);
    if (page_size <= 0 || static_cast<size_t>(page_size) < kBranchRelaySize) return false;

    const uintptr_t target_addr = reinterpret_cast<uintptr_t>(patch_target);
    void *relay = allocate_nearby_trampoline(target_addr, static_cast<size_t>(page_size));
    if (relay == nullptr) {
        log_warn("inline_hook_branch: failed to allocate nearby trampoline");
        return false;
    }

    void *original_entry = nullptr;
    if (!prepare_branch_trampoline(relay, static_cast<size_t>(page_size), target, site, handler,
                                   out_trampoline == nullptr ? nullptr : &original_entry)) {
        munmap(relay, static_cast<size_t>(page_size));
        return false;
    }

    uint32_t branch_instruction = 0;
    if (!encode_branch(target_addr, reinterpret_cast<uintptr_t>(relay), &branch_instruction)) {
        munmap(relay, static_cast<size_t>(page_size));
        return false;
    }

    void *previous_original = nullptr;
    if (out_trampoline != nullptr) {
        previous_original = __atomic_load_n(out_trampoline, __ATOMIC_ACQUIRE);
        __atomic_store_n(out_trampoline, original_entry, __ATOMIC_RELEASE);
    }
    if (!patch_target_with_branch(patch_target, branch_instruction, original_instruction)) {
        if (out_trampoline != nullptr) {
            __atomic_store_n(out_trampoline, previous_original, __ATOMIC_RELEASE);
        }
        munmap(relay, static_cast<size_t>(page_size));
        return false;
    }

    log_info("inline_hook_branch: installed atomic relay");
    return true;
}

} // namespace

bool inline_hook_branch(void *target, void *handler, void **out_trampoline) {
    std::lock_guard<std::mutex> lock(g_install_mutex);
    if (out_trampoline == nullptr) return false;
    return install_branch_hook(target, handler, out_trampoline);
}

} // namespace arirang

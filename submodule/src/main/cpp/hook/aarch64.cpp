#include "aarch64.hpp"

#include <cstring>

namespace arirang {
namespace aarch64 {
namespace {

// Signed distance `to - from`, or false when it does not fit in intptr_t.
bool signed_distance(uintptr_t from, uintptr_t to, intptr_t *out) {
    if (to >= from) {
        const uintptr_t distance = to - from;
        if (distance > static_cast<uintptr_t>(INTPTR_MAX)) return false;
        *out = static_cast<intptr_t>(distance);
        return true;
    }
    const uintptr_t distance = from - to;
    if (distance > static_cast<uintptr_t>(INTPTR_MAX)) return false;
    *out = -static_cast<intptr_t>(distance);
    return true;
}

bool branch_offset_in_range(intptr_t byte_offset) {
    return byte_offset >= -kBranchRange && byte_offset <= kBranchRange - 4;
}

} // namespace

bool is_pc_relative(uint32_t instruction) {
    // ADR / ADRP.
    if ((instruction & 0x1F000000u) == 0x10000000u) return true;
    // B / BL.
    if ((instruction & 0x7C000000u) == 0x14000000u) return true;
    // B.cond.
    if ((instruction & 0xFF000010u) == 0x54000000u) return true;
    // CBZ / CBNZ.
    if ((instruction & 0x7E000000u) == 0x34000000u) return true;
    // TBZ / TBNZ.
    if ((instruction & 0x7E000000u) == 0x36000000u) return true;
    // LDR (literal) from the constant pool.
    if ((instruction & 0x3B000000u) == 0x18000000u) return true;
    return false;
}

bool is_bti(uint32_t instruction) {
    return (instruction & 0xffffff1fu) == 0xd503241fu;
}

bool is_pac_prologue(uint32_t instruction) {
    return instruction == kPaciasp || instruction == kPacibsp;
}

uint32_t pac_authenticate_for(uint32_t instruction) {
    if (instruction == kPaciasp) return kAutiasp;
    if (instruction == kPacibsp) return kAutibsp;
    return 0;
}

bool branch_reachable(uintptr_t from, uintptr_t to) {
    intptr_t offset = 0;
    return signed_distance(from, to, &offset) && branch_offset_in_range(offset);
}

bool encode_branch(uintptr_t from, uintptr_t to, uint32_t *out) {
    if (out == nullptr) return false;

    intptr_t offset = 0;
    if (!signed_distance(from, to, &offset)) return false;
    if (!branch_offset_in_range(offset) || (offset & 3) != 0) return false;

    const int32_t imm26 = static_cast<int32_t>(offset / 4);
    *out = 0x14000000u | (static_cast<uint32_t>(imm26) & 0x03FFFFFFu);
    return true;
}

void encode_absolute_jump(uint32_t *out, void *destination) {
    out[0] = kLdrX16Pc8;
    out[1] = kBrX16;
    std::memcpy(&out[2], &destination, sizeof(destination));
}

} // namespace aarch64
} // namespace arirang

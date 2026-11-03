#pragma once

// AArch64 instruction predicates and encoders used by the inline hook.
//
// Pure functions over 32-bit instruction words and addresses. Kept separate
// from inline_hook.cpp so the dispatch/relocation decisions can be tested on
// the host without mapping executable memory or assembling a target function.

#include <cstddef>
#include <cstdint>

namespace arirang {
namespace aarch64 {

// Instruction words the hook emits.
constexpr uint32_t kLdrX16Pc8 = 0x58000050u; // LDR x16, [pc, #8]
constexpr uint32_t kBrX16 = 0xd61f0200u;     // BR x16
constexpr uint32_t kPaciasp = 0xd503233fu;
constexpr uint32_t kPacibsp = 0xd503237fu;
constexpr uint32_t kAutiasp = 0xd50323bfu;
constexpr uint32_t kAutibsp = 0xd50323ffu;

// Byte range of a B instruction's imm26 field (+/- 128 MiB), and the largest
// in-range byte offset (the last encodable branch is 4 bytes before the end).
constexpr intptr_t kBranchRange = 128LL * 1024 * 1024;
constexpr size_t kInterpreterJumpSize = 16; // LDR + BR + 8-byte address

// True when the instruction computes a value from its own PC (ADR/ADRP, B/BL,
// B.cond, CBZ/CBNZ, TBZ/TBNZ) or reads from a PC-relative literal pool. Such
// an instruction cannot be relocated into a relay unchanged.
bool is_pc_relative(uint32_t instruction);

// True for any BTI variant (BTI, BTI c, BTI j, BTI jc).
bool is_bti(uint32_t instruction);

// True for PACIASP / PACIBSP, the two prologue PAC instructions.
bool is_pac_prologue(uint32_t instruction);

// Counterpart authenticating instruction for a PAC prologue word, or 0 when
// `instruction` is not a PAC prologue.
uint32_t pac_authenticate_for(uint32_t instruction);

// True when a B instruction at `from` can reach `to`.
bool branch_reachable(uintptr_t from, uintptr_t to);

// Encodes `B <to>` located at `from`. Returns false when the target is out of
// range or the offset is not 4-byte aligned.
bool encode_branch(uintptr_t from, uintptr_t to, uint32_t *out);

// Encodes the 16-byte absolute interpreter jump (LDR x16, #8 ; BR x16 ;
// <64-bit address>) into `out`, which must hold four words.
void encode_absolute_jump(uint32_t *out, void *destination);

} // namespace aarch64
} // namespace arirang

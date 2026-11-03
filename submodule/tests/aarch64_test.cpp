#include "harness.hpp"
#include "hook/aarch64.hpp"

#include <cstring>

using namespace arirang::aarch64;

ARIRANG_TEST(aarch64_branch_reach_is_signed_and_bounded) {
    const uintptr_t base = 0x7f0000000000ULL;
    uint32_t encoded = 0;

    // Forward by exactly one instruction.
    ASSERT_TRUE(encode_branch(base, base + 4, &encoded));
    EXPECT_EQ(encoded, 0x14000001u);

    // Backward by one instruction encodes a negative imm26.
    ASSERT_TRUE(encode_branch(base, base - 4, &encoded));
    EXPECT_EQ(encoded & 0x03FFFFFFu, 0x03FFFFFFu); // -1 in two's complement, 26 bits

    // The last in-range forward offset is 128 MiB - 4.
    EXPECT_TRUE(branch_reachable(base, base + (kBranchRange - 4)));
    EXPECT_TRUE(encode_branch(base, base + (kBranchRange - 4), &encoded));

    // One instruction further is out of range.
    EXPECT_FALSE(branch_reachable(base, base + kBranchRange));
    EXPECT_FALSE(encode_branch(base, base + kBranchRange, &encoded));
}

ARIRANG_TEST(aarch64_branch_rejects_unaligned_targets) {
    const uintptr_t base = 0x7f0000000000ULL;
    uint32_t encoded = 0;
    EXPECT_FALSE(encode_branch(base, base + 2, &encoded));
    EXPECT_FALSE(encode_branch(base, base + 6, &encoded));
}

ARIRANG_TEST(aarch64_branch_encoding_round_trips_through_a_decoder) {
    const uintptr_t from = 0x7f0000001000ULL;
    const uintptr_t targets[] = {from + 0x100, from - 0x4000, from + 0x4000000, from - 0x4000000};

    for (const uintptr_t target : targets) {
        uint32_t encoded = 0;
        ASSERT_TRUE(encode_branch(from, target, &encoded));

        EXPECT_EQ(encoded & 0xFC000000u, 0x14000000u); // always an unconditional B

        int32_t imm26 = static_cast<int32_t>(encoded & 0x03FFFFFFu);
        if ((imm26 & 0x02000000) != 0) imm26 |= static_cast<int32_t>(0xFC000000u);
        const intptr_t decoded = from + static_cast<intptr_t>(imm26) * 4;
        EXPECT_EQ(static_cast<uintptr_t>(decoded), target);
    }
}

ARIRANG_TEST(aarch64_absolute_jump_layout) {
    uint32_t words[4] = {};
    encode_absolute_jump(words, reinterpret_cast<void *>(0x123456789abcULL));

    EXPECT_EQ(words[0], kLdrX16Pc8);
    EXPECT_EQ(words[1], kBrX16);

    uint64_t address = 0;
    std::memcpy(&address, &words[2], sizeof(address));
    EXPECT_EQ(address, 0x123456789abcULL);
    EXPECT_EQ(kInterpreterJumpSize, sizeof(words));
}

ARIRANG_TEST(aarch64_bti_matches_every_variant) {
    // The four variants differ only in the target bits (c=0b01, j=0b10,
    // jc=0b11), so one mask must accept all of them.
    EXPECT_TRUE(is_bti(0xd503241fu)); // BTI
    EXPECT_TRUE(is_bti(0xd503245fu)); // BTI c
    EXPECT_TRUE(is_bti(0xd503249fu)); // BTI j
    EXPECT_TRUE(is_bti(0xd50324dfu)); // BTI jc

    EXPECT_FALSE(is_bti(kPaciasp));
    EXPECT_FALSE(is_bti(kPacibsp)); // PAC prologue is not a landing pad
    EXPECT_FALSE(is_bti(0xd503201fu)); // NOP
    EXPECT_FALSE(is_bti(0xd503251fu)); // not a BTI encoding at all
}

ARIRANG_TEST(aarch64_pac_prologue_pairs_with_its_authenticator) {
    EXPECT_TRUE(is_pac_prologue(kPaciasp));
    EXPECT_TRUE(is_pac_prologue(kPacibsp));
    EXPECT_FALSE(is_pac_prologue(kAutiasp));

    EXPECT_EQ(pac_authenticate_for(kPaciasp), kAutiasp);
    EXPECT_EQ(pac_authenticate_for(kPacibsp), kAutibsp);
    EXPECT_EQ(pac_authenticate_for(0xd503201fu), 0u); // NOP is not a PAC prologue
}

ARIRANG_TEST(aarch64_pc_relative_classification) {
    // One representative of each class the relay cannot relocate.
    const uint32_t pc_relative[] = {
        0x10000040u, // ADR x0, #8
        0x90000000u, // ADRP x0, #0
        0x14000002u, // B #8
        0x94000002u, // BL #8
        0x54000040u, // B.EQ #8
        0xb4000040u, // CBZ x0, #8
        0xb5000040u, // CBNZ x0, #8
        0x36000040u, // TBZ w0, #0, #8
        0x37000040u, // TBNZ w0, #0, #8
        0x58000040u, // LDR x0, #8 (literal)
    };
    for (const uint32_t instruction : pc_relative) {
        EXPECT_TRUE(is_pc_relative(instruction));
    }

    const uint32_t relocatable[] = {
        0xa9bf7bfdu, // STP x29, x30, [sp, #-16]!
        0x910003fdu, // MOV x29, sp
        0xd503201fu, // NOP
        0xf9400000u, // LDR x0, [x0]
        0x52800020u, // MOV w0, #1
    };
    for (const uint32_t instruction : relocatable) {
        EXPECT_FALSE(is_pc_relative(instruction));
    }
}

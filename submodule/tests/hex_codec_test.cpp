#include "harness.hpp"
#include "utils/hex_codec.hpp"

#include <string>
#include <vector>

using namespace arirang;

ARIRANG_TEST(hex_decode_accepts_both_cases) {
    std::vector<uint8_t> decoded;
    ASSERT_TRUE(hex_decode("00ff10aB", 8, &decoded));
    ASSERT_EQ(decoded.size(), size_t{4});
    EXPECT_EQ(decoded[0], 0x00);
    EXPECT_EQ(decoded[1], 0xff);
    EXPECT_EQ(decoded[2], 0x10);
    EXPECT_EQ(decoded[3], 0xab);
}

ARIRANG_TEST(hex_decode_rejects_malformed_input) {
    std::vector<uint8_t> decoded;
    EXPECT_FALSE(hex_decode("", 8, &decoded));   // empty
    EXPECT_FALSE(hex_decode("abc", 8, &decoded)); // odd length
    EXPECT_FALSE(hex_decode("0g", 8, &decoded));  // non-hex
    EXPECT_FALSE(hex_decode(" 0", 8, &decoded));  // space
}

ARIRANG_TEST(hex_decode_enforces_the_byte_budget) {
    std::vector<uint8_t> decoded;
    ASSERT_TRUE(hex_decode("00112233", 4, &decoded)); // exactly at the budget
    EXPECT_EQ(decoded.size(), size_t{4});
    // One byte over the budget must be refused rather than truncated: a
    // truncated device id would be a wrong id, not a shorter one.
    EXPECT_FALSE(hex_decode("0011223344", 4, &decoded));
}

ARIRANG_TEST(hex_decode_leaves_the_output_untouched_on_failure) {
    std::vector<uint8_t> decoded = {0xaa, 0xbb};
    EXPECT_FALSE(hex_decode("zz", 8, &decoded));
    ASSERT_EQ(decoded.size(), size_t{2});
    EXPECT_EQ(decoded[0], 0xaa);
    EXPECT_EQ(decoded[1], 0xbb);
}

ARIRANG_TEST(hex_decode_needs_an_output_buffer) {
    EXPECT_FALSE(hex_decode("00", 8, nullptr));
}

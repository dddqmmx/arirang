#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace arirang {

// Decodes an even-length hexadecimal string into bytes.
//
// Returns false for odd-length input, for any non-hex character, and for
// input larger than `max_bytes` (the decoded length must be <= max_bytes).
// `out` is only touched on success.
bool hex_decode(const std::string &hex, size_t max_bytes, std::vector<uint8_t> *out);

} // namespace arirang

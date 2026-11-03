#include "hex_codec.hpp"

#include <new>

namespace arirang {
namespace {

int hex_nibble(char value) {
    if (value >= '0' && value <= '9') return value - '0';
    if (value >= 'a' && value <= 'f') return value - 'a' + 10;
    if (value >= 'A' && value <= 'F') return value - 'A' + 10;
    return -1;
}

} // namespace

bool hex_decode(const std::string &hex, size_t max_bytes, std::vector<uint8_t> *out) {
    if (out == nullptr || hex.empty() || (hex.size() % 2) != 0) return false;
    if (hex.size() / 2 > max_bytes) return false;

    try {
        std::vector<uint8_t> decoded;
        decoded.reserve(hex.size() / 2);
        for (size_t i = 0; i < hex.size(); i += 2) {
            const int high = hex_nibble(hex[i]);
            const int low = hex_nibble(hex[i + 1]);
            if (high < 0 || low < 0) return false;
            decoded.push_back(static_cast<uint8_t>((high << 4) | low));
        }
        *out = std::move(decoded);
    } catch (const std::bad_alloc &) {
        return false;
    }
    return true;
}

} // namespace arirang

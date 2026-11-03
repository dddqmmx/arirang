#include "companion_protocol.hpp"

#include "io_utils.hpp"

#include <cstdint>
#include <new>

namespace arirang {
namespace companion {

bool read_frame(int fd, size_t max_bytes, std::string *payload) {
    if (payload == nullptr) return false;

    uint32_t size = 0;
    if (!read_exact(fd, &size, sizeof(size))) return false;
    if (size > max_bytes) return false;

    try {
        std::string content(size, '\0');
        if (size > 0 && !read_exact(fd, content.data(), size)) return false;
        *payload = std::move(content);
    } catch (const std::bad_alloc &) {
        return false;
    }
    return true;
}

bool write_frame(int fd, const std::string &payload) {
    if (payload.size() > UINT32_MAX) return false;
    const uint32_t size = static_cast<uint32_t>(payload.size());
    if (!write_exact(fd, &size, sizeof(size))) return false;
    if (size == 0) return true;
    return write_exact(fd, payload.data(), payload.size());
}

} // namespace companion
} // namespace arirang

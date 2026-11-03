#pragma once

#include <cstddef>
#include <string>

namespace arirang {

// Wire format of the Zygisk companion socket: one little-endian uint32 byte
// count followed by exactly that many bytes of UTF-8 JSON. A zero-length frame
// is a valid "no config" answer, so a caller can fall back to defaults without
// blocking module load.
namespace companion {

// Reads one frame into `payload`. Returns false on I/O failure, timeout, or a
// declared size above `max_bytes` (the frame is then left unread rather than
// allocated). A zero-length frame succeeds with an empty payload.
bool read_frame(int fd, size_t max_bytes, std::string *payload);

// Writes one frame. Returns false on any short or failed write.
bool write_frame(int fd, const std::string &payload);

} // namespace companion
} // namespace arirang

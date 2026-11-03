#pragma once

#include <cstddef>
#include <string>
#include <sys/types.h>

namespace arirang {

// Reads until `len` bytes have been transferred, retrying on EINTR.
bool read_exact(int fd, void *buf, size_t len);

// Writes until `len` bytes have been transferred, retrying on EINTR. Uses
// send(MSG_NOSIGNAL) on sockets so a closed peer cannot raise SIGPIPE, and
// falls back to write(2) for other descriptors.
bool write_exact(int fd, const void *buf, size_t len);

// Opens `path` without following any symlink in any component, and with
// O_CLOEXEC. Rejects relative paths and "."/".." components.
int open_file_no_symlinks(const char *path, int flags, mode_t mode = 0);

// Why a read_file_checked() call produced no content.
enum class FileReadStatus {
    kOk,
    kMissing,          // no such file, or not reachable
    kTooLarge,         // larger than the caller's budget
    kUnsafe,           // symlink, non-regular file, hardlink, world/group-writable
    kChangedDuringRead // the file was replaced or mutated while being read
};

// Reads a whole file with the safety rules the manager app's private
// directory needs: the path is opened component-wise without following
// symlinks, the file must be a single-link, non-group/world-writable regular
// file no larger than `max_size`, and it must be unchanged (dev/ino/size/mtime/
// ctime) from the moment it was opened to the moment it was fully read.
FileReadStatus read_file_checked(const char *path, size_t max_size, std::string *out);

// read_file_checked() without the reason: empty string on any failure.
std::string read_file(const char *path, size_t max_size);

} // namespace arirang

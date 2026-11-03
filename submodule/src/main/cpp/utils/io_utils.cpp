#include "io_utils.hpp"

#include <cerrno>
#include <cstdint>
#include <fcntl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <limits>
#include <new>
#include <string_view>

namespace arirang {
namespace {

// Ownership and permissions that make a file safe to trust as "written by the
// manager app": a regular file with exactly one link and no group/other write
// bit. A hardlink or a writable file could be swapped in by another uid.
bool metadata_is_trusted(const struct stat &metadata, size_t max_size) {
    return S_ISREG(metadata.st_mode) && metadata.st_nlink == 1 &&
           (metadata.st_mode & (S_IWGRP | S_IWOTH)) == 0 && metadata.st_size >= 0 &&
           static_cast<uint64_t>(metadata.st_size) <= max_size;
}

// Everything a reader can observe about the file's identity and content
// version. Any difference means the content read is not the content the
// caller would see now, so it must be discarded rather than used.
bool snapshot_matches(const struct stat &before, const struct stat &after) {
    return before.st_dev == after.st_dev && before.st_ino == after.st_ino &&
           before.st_mode == after.st_mode && before.st_uid == after.st_uid &&
           before.st_gid == after.st_gid && before.st_nlink == after.st_nlink &&
           before.st_size == after.st_size &&
           before.st_mtim.tv_sec == after.st_mtim.tv_sec &&
           before.st_mtim.tv_nsec == after.st_mtim.tv_nsec &&
           before.st_ctim.tv_sec == after.st_ctim.tv_sec &&
           before.st_ctim.tv_nsec == after.st_ctim.tv_nsec;
}

} // namespace

int open_file_no_symlinks(const char *path, int flags, mode_t mode) {
    if (path == nullptr || path[0] != '/') {
        errno = EINVAL;
        return -1;
    }

    int directory_fd = open("/", O_PATH | O_DIRECTORY | O_CLOEXEC);
    if (directory_fd < 0) return -1;

    std::string_view remaining(path + 1);
    while (!remaining.empty()) {
        const size_t slash = remaining.find('/');
        const std::string_view component = remaining.substr(0, slash);
        remaining = slash == std::string_view::npos
            ? std::string_view{}
            : remaining.substr(slash + 1);
        if (component.empty()) continue;
        if (component == "." || component == "..") {
            close(directory_fd);
            errno = EINVAL;
            return -1;
        }

        const std::string name(component);
        if (remaining.empty()) {
            const int result = openat(directory_fd, name.c_str(),
                                      flags | O_NOFOLLOW | O_CLOEXEC, mode);
            close(directory_fd);
            return result;
        }

        const int next_fd = openat(directory_fd, name.c_str(),
                                   O_PATH | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
        close(directory_fd);
        if (next_fd < 0) return -1;
        directory_fd = next_fd;
    }

    close(directory_fd);
    errno = EINVAL;
    return -1;
}

bool read_exact(int fd, void *buf, size_t len) {
    if (fd < 0 || (buf == nullptr && len != 0)) return false;
    auto *ptr = static_cast<char *>(buf);
    while (len > 0) {
        const size_t chunk = std::min(
            len, static_cast<size_t>(std::numeric_limits<ssize_t>::max()));
        const ssize_t read_count = read(fd, ptr, chunk);
        if (read_count < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        if (read_count == 0) return false;
        ptr += read_count;
        len -= static_cast<size_t>(read_count);
    }
    return true;
}

bool write_exact(int fd, const void *buf, size_t len) {
    if (fd < 0 || (buf == nullptr && len != 0)) return false;
    const auto *ptr = static_cast<const char *>(buf);
    while (len > 0) {
        const size_t chunk = std::min(
            len, static_cast<size_t>(std::numeric_limits<ssize_t>::max()));
        ssize_t write_count = send(fd, ptr, chunk, MSG_NOSIGNAL);
        if (write_count < 0 && errno == ENOTSOCK) {
            write_count = write(fd, ptr, chunk);
        }
        if (write_count < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        if (write_count == 0) return false;
        ptr += write_count;
        len -= static_cast<size_t>(write_count);
    }
    return true;
}

FileReadStatus read_file_checked(const char *path, size_t max_size, std::string *out) {
    if (path == nullptr || out == nullptr || max_size == 0) return FileReadStatus::kMissing;
    out->clear();

    // The manager app owns this path while Zygisk may read it as root. Never
    // follow an app-controlled symlink, and never block on a substituted
    // FIFO/device: O_NONBLOCK makes a FIFO open fail instead of waiting.
    const int fd = open_file_no_symlinks(path, O_RDONLY | O_NONBLOCK);
    if (fd < 0) return FileReadStatus::kMissing;

    struct stat before {};
    if (fstat(fd, &before) != 0) {
        close(fd);
        return FileReadStatus::kMissing;
    }
    if (S_ISREG(before.st_mode) && static_cast<uint64_t>(before.st_size) > max_size) {
        close(fd);
        return FileReadStatus::kTooLarge;
    }
    if (!metadata_is_trusted(before, max_size)) {
        close(fd);
        return FileReadStatus::kUnsafe;
    }

    try {
        std::string content(static_cast<size_t>(before.st_size), '\0');
        if (!content.empty() && !read_exact(fd, content.data(), content.size())) {
            close(fd);
            return FileReadStatus::kChangedDuringRead;
        }

        // The file must have ended exactly where stat said it would. Reading
        // the extra byte both detects growth and proves we are at EOF.
        char extra = 0;
        ssize_t extra_count;
        do {
            extra_count = read(fd, &extra, sizeof(extra));
        } while (extra_count < 0 && errno == EINTR);

        struct stat after {};
        const bool stable = extra_count == 0 && fstat(fd, &after) == 0 &&
                            metadata_is_trusted(after, max_size) &&
                            snapshot_matches(before, after);
        close(fd);
        if (!stable) return FileReadStatus::kChangedDuringRead;

        *out = std::move(content);
    } catch (const std::bad_alloc &) {
        close(fd);
        return FileReadStatus::kUnsafe;
    }
    return FileReadStatus::kOk;
}

std::string read_file(const char *path, size_t max_size) {
    std::string content;
    if (read_file_checked(path, max_size, &content) != FileReadStatus::kOk) return {};
    return content;
}

} // namespace arirang

#include "status_writer.hpp"

#include "io_utils.hpp"
#include "status_policy.hpp"

#include <cerrno>
#include <cstring>
#include <ctime>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

namespace arirang {
namespace status {
namespace {

constexpr size_t kMaxBootIdBytes = 64;
constexpr mode_t kDocumentMode = 0644;
constexpr mode_t kDirectoryMode = 0755;

bool ensure_directory(const char *dir) {
    if (dir == nullptr || dir[0] != '/') return false;

    struct stat metadata {};
    if (lstat(dir, &metadata) == 0) {
        // A symlinked directory is never ours to write through.
        return S_ISDIR(metadata.st_mode);
    }
    if (errno != ENOENT) return false;

    // mkdir(2) refuses an existing path, so a racing creator simply wins and
    // the lstat above is re-run on the next call. The parent already exists:
    // both the app's files dir and /dev are provisioned before this runs.
    if (mkdir(dir, kDirectoryMode) != 0 && errno != EEXIST) return false;
    return lstat(dir, &metadata) == 0 && S_ISDIR(metadata.st_mode);
}

// Reads a tiny text file without the st_size contract of read_file_checked:
// procfs reports size 0 for files that do have content.
std::string read_small_text(const char *path, size_t max_bytes) {
    const int fd = open(path, O_RDONLY | O_CLOEXEC | O_NONBLOCK);
    if (fd < 0) return {};
    std::string content;
    char buffer[64];
    while (content.size() < max_bytes) {
        const ssize_t count = read(fd, buffer, sizeof(buffer));
        if (count < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (count == 0) break;
        content.append(buffer, static_cast<size_t>(count));
    }
    close(fd);
    // The kernel terminates the id with a newline.
    while (!content.empty() && (content.back() == '\n' || content.back() == '\r')) {
        content.pop_back();
    }
    if (content.size() > max_bytes) content.resize(max_bytes);
    return content;
}

bool write_all(int fd, const std::string &payload) {
    return payload.empty() || write_exact(fd, payload.data(), payload.size());
}

} // namespace

bool write_document(const char *dir, const char *file, const StatusDocument &document) {
    if (dir == nullptr || file == nullptr || file[0] == '\0') return false;
    if (strchr(file, '/') != nullptr) return false;
    if (!ensure_directory(dir)) return false;

    std::string payload;
    if (!serialize_status_document(document, &payload)) return false;

    // The temporary name carries the pid: a writer killed between create and
    // rename would otherwise leave a file that O_EXCL refuses to reuse, and
    // that producer would never report again.
    const std::string temporary =
        std::string(dir) + "/." + file + "." + std::to_string(static_cast<long>(getpid())) + ".tmp";
    const std::string target = std::string(dir) + "/" + file;

    // O_EXCL so a stale temporary from a killed writer cannot be appended to;
    // O_NOFOLLOW so a planted symlink cannot redirect the write.
    const int fd = open_file_no_symlinks(
        temporary.c_str(), O_WRONLY | O_CREAT | O_EXCL | O_NONBLOCK, kDocumentMode);
    if (fd < 0) return false;

    bool ok = write_all(fd, payload);
    if (ok && fsync(fd) != 0) ok = false;
    close(fd);
    if (!ok) {
        unlink(temporary.c_str());
        return false;
    }

    // rename(2) replaces atomically; the reader either sees the old document or
    // the new one, never a half-written one.
    if (rename(temporary.c_str(), target.c_str()) != 0) {
        unlink(temporary.c_str());
        return false;
    }
    // rename preserves the temporary's mode, but an old file could have been
    // created by another writer with a narrower one.
    chmod(target.c_str(), kDocumentMode);
    return true;
}

std::string read_boot_id() {
    return read_small_text("/proc/sys/kernel/random/boot_id", kMaxBootIdBytes);
}

Clocks read_clocks() {
    Clocks clocks;
    timespec realtime{};
    if (clock_gettime(CLOCK_REALTIME, &realtime) == 0) {
        clocks.wall_ms = static_cast<int64_t>(realtime.tv_sec) * 1000 +
                         realtime.tv_nsec / 1000000;
    }
    // CLOCK_BOOTTIME, not CLOCK_MONOTONIC: this is the same clock Android's
    // `SystemClock.elapsedRealtime()` reports, which is what the app and the
    // Xposed side use for the boot-identity fallback. CLOCK_MONOTONIC stops
    // during suspend, so after one sleep the two derivations would disagree and
    // every document would look stale.
    timespec boottime{};
    if (clock_gettime(CLOCK_BOOTTIME, &boottime) == 0) {
        clocks.elapsed_ms = static_cast<int64_t>(boottime.tv_sec) * 1000 +
                            boottime.tv_nsec / 1000000;
    }
    return clocks;
}

void initialize_document(StatusDocument *document, StatusLayer layer, const char *producer,
                         const char *process_name, const char *process_role,
                         const char *module_version) {
    if (document == nullptr) return;
    document->schema = status_limits::kCurrentSchema;
    document->layer = layer;
    document->producer = producer == nullptr ? "" : producer;
    document->process.pid = static_cast<int32_t>(getpid());
    document->process.uid = static_cast<int32_t>(getuid());
    document->process.name = process_name == nullptr ? "" : process_name;
    document->process.role = process_role == nullptr ? "" : process_role;
    document->module_version = module_version == nullptr ? "" : module_version;

    const Clocks clocks = read_clocks();
    document->generated_at_ms = clocks.wall_ms;
    document->boot = boot_identity(read_boot_id(), clocks.wall_ms, clocks.elapsed_ms);
}

} // namespace status
} // namespace arirang

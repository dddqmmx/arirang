// arirang_injector
//
// Standalone ARM64 binary that uses ptrace to remote-load a .so into an
// existing native daemon process. Designed for one job only: inject
// libarirang_drm_hook.so into the Widevine DRM HAL daemon.
//
// Algorithm:
//   1. ptrace(PTRACE_ATTACH, pid).
//   2. Locate dlopen()/__loader_dlopen() in the target's address space by
//      translating a local dlsym() offset into the same mapped object in
//      /proc/<pid>/maps, with __loader_dlopen as a fallback.
//   3. Save target registers, select a small scratch area inside the
//      stopped thread's stack (or a fallback rw mapping), write the path, set
//      up x0/x1/x30 to call dlopen(path, RTLD_NOW), then PTRACE_CONT.
//   4. Wait for SIGSEGV at PC=0 from x30=0, forwarding asynchronous signals
//      and rejecting other faults; read x0 for the dlopen() return value.
//   5. Restore registers, PTRACE_DETACH.
//
// Every step from PTRACE_ATTACH onward is guarded by PtraceGuard: whatever
// register/memory state has been saved so far is restored and the tracee is
// detached on any exit from do_inject(), success or failure alike, instead
// of relying on manual cleanup duplicated at each error site.
//
// Errors are reported on stderr and propagated as non-zero exit codes.

#include <cerrno>
#include <csignal>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <elf.h>
#include <fcntl.h>
#include <link.h>
#include <string>
#include <sys/mman.h>
#include <sys/ptrace.h>
#include <sys/uio.h>
#include <sys/user.h>
#include <sys/wait.h>
#include <unistd.h>
#include <utility>
#include <vector>

#include "json.hpp"
#include "injector_policy.hpp"

namespace {

using arirang::injector::MapEntry;
using arirang::injector::find_rw_scratch;
using arirang::injector::is_fatal_fault_signal;
using arirang::injector::is_remote_call_return;
using arirang::injector::remote_resume_signal;
using arirang::injector::select_stack_scratch;

std::string read_file(const char *path) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return {};
    std::string out;
    char buf[4096];
    while (true) {
        ssize_t n = read(fd, buf, sizeof(buf));
        if (n < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (n == 0) break;
        out.append(buf, static_cast<size_t>(n));
    }
    close(fd);
    return out;
}

std::vector<MapEntry> read_maps(pid_t pid) {
    char path[64];
    std::snprintf(path, sizeof(path), "/proc/%d/maps", pid);
    std::string content = read_file(path);
    std::vector<MapEntry> out;
    size_t pos = 0;
    while (pos < content.size()) {
        size_t newline = content.find('\n', pos);
        if (newline == std::string::npos) newline = content.size();
        const std::string line = content.substr(pos, newline - pos);
        pos = newline + 1;
        if (line.empty()) continue;

        MapEntry e{};
        unsigned long long start = 0, end = 0;
        char perms[8] = {};
        char buf[1024] = {};
        const int n = std::sscanf(line.c_str(), "%llx-%llx %7s %*x %*s %*u %1023[^\n]",
                                   &start, &end, perms, buf);
        if (n < 3) continue;
        e.start = static_cast<uintptr_t>(start);
        e.end = static_cast<uintptr_t>(end);
        std::strncpy(e.perms, perms, sizeof(e.perms) - 1);
        if (n >= 4) {
            // sscanf %[^\n] keeps leading spaces; trim them.
            const char *p = buf;
            while (*p == ' ' || *p == '\t') ++p;
            e.path = p;
        }
        out.push_back(std::move(e));
    }
    return out;
}

// Mirrors module/service.sh's arirang_pid_start_time(): strip through the
// LAST ") " in the stat line (comm can itself contain ')'), then take the
// 20th whitespace-separated field of the remainder, which is proc(5)'s
// starttime field (field 22 of the whole line). Used to re-verify identity
// after PTRACE_ATTACH has stopped the process.
bool read_pid_start_time(pid_t pid, long long *out) {
    char path[64];
    std::snprintf(path, sizeof(path), "/proc/%d/stat", pid);
    const std::string content = read_file(path);
    if (content.empty()) return false;

    const size_t rparen = content.rfind(") ");
    if (rparen == std::string::npos) return false;
    const std::string remainder = content.substr(rparen + 2);

    size_t pos = 0;
    std::string field;
    for (int i = 0; i < 20; ++i) {
        while (pos < remainder.size() && (remainder[pos] == ' ' || remainder[pos] == '\t')) ++pos;
        const size_t start = pos;
        while (pos < remainder.size() && remainder[pos] != ' ' && remainder[pos] != '\t') ++pos;
        if (start == pos) return false;
        field = remainder.substr(start, pos - start);
    }
    if (field.empty()) return false;
    for (char c : field) {
        if (c < '0' || c > '9') return false;
    }

    errno = 0;
    char *end = nullptr;
    const long long value = std::strtoll(field.c_str(), &end, 10);
    if (errno != 0 || end == field.c_str() || *end != '\0') return false;
    *out = value;
    return true;
}

const char *map_path_basename(const std::string &path) {
    const size_t slash = path.find_last_of('/');
    return slash == std::string::npos ? path.c_str() : path.c_str() + slash + 1;
}

// Returns 0 on failure (never a valid resolved symbol address). Only reads
// local process info and the supplied snapshot of target mappings; does not touch
// target registers or memory, so it is safe to call without any ptrace
// cleanup obligations of its own.
uintptr_t resolve_symbol_in_target(const std::vector<MapEntry> &maps, const char *symbol_name) {
    void *sym_addr = dlsym(RTLD_DEFAULT, symbol_name);
    if (!sym_addr) return 0;

    Dl_info info{};
    if (!dladdr(sym_addr, &info) || info.dli_fname == nullptr || info.dli_fbase == nullptr) {
        return 0;
    }

    const uintptr_t local_base = reinterpret_cast<uintptr_t>(info.dli_fbase);
    const uintptr_t local_offset = reinterpret_cast<uintptr_t>(sym_addr) - local_base;

    const char *basename = std::strrchr(info.dli_fname, '/');
    basename = basename ? basename + 1 : info.dli_fname;

    const MapEntry *remote = nullptr;
    for (const auto &e : maps) {
        if (!e.path.empty() && std::strcmp(map_path_basename(e.path), basename) == 0) {
            if (!remote || e.start < remote->start) {
                remote = &e;
            }
        }
    }

    if (!remote) return 0;

    const uintptr_t remote_sym = remote->start + local_offset;
    std::fprintf(stderr,
                 "[arirang_injector] resolved %s (%s) @ local=%p (base=0x%lx) "
                 "remote=0x%lx (base=0x%lx)\n",
                 symbol_name, basename, sym_addr, (unsigned long)local_base,
                 (unsigned long)remote_sym, (unsigned long)remote->start);
    return remote_sym;
}

uintptr_t resolve_dlopen_in_target(const std::vector<MapEntry> &maps) {
    // Resolve the symbol in our own process first, then translate by offset
    // into the same mapped object in the target process. Never mix an offset
    // computed against libdl.so with a linker64 base address; if libdl.so is
    // absent in the target, resolve __loader_dlopen directly in the linker.
    uintptr_t remote_sym = resolve_symbol_in_target(maps, "dlopen");
    if (remote_sym == 0) {
        remote_sym = resolve_symbol_in_target(maps, "__loader_dlopen");
    }
    if (remote_sym == 0) {
        std::fprintf(stderr,
                     "[arirang_injector] could not resolve dlopen/__loader_dlopen in target maps\n");
    }
    return remote_sym;
}

bool ptrace_write_memory(pid_t pid, uintptr_t addr, const void *buf, size_t len) {
    iovec local{const_cast<void *>(buf), len};
    iovec remote{reinterpret_cast<void *>(addr), len};
    ssize_t written = process_vm_writev(pid, &local, 1, &remote, 1, 0);
    return written >= 0 && static_cast<size_t>(written) == len;
}

bool ptrace_read_memory(pid_t pid, uintptr_t addr, void *buf, size_t len) {
    iovec local{buf, len};
    iovec remote{reinterpret_cast<void *>(addr), len};
    ssize_t got = process_vm_readv(pid, &local, 1, &remote, 1, 0);
    return got >= 0 && static_cast<size_t>(got) == len;
}

enum class WaitOutcome { kStopped, kExited, kWaitFailed };

WaitOutcome wait_for_stop(pid_t pid, int *stop_sig = nullptr) {
    int status = 0;
    while (true) {
        pid_t w = waitpid(pid, &status, __WALL);
        if (w < 0) {
            if (errno == EINTR) continue;
            return WaitOutcome::kWaitFailed;
        }
        if (WIFSTOPPED(status)) {
            if (stop_sig != nullptr) *stop_sig = WSTOPSIG(status);
            return WaitOutcome::kStopped;
        }
        if (WIFEXITED(status) || WIFSIGNALED(status)) return WaitOutcome::kExited;
    }
}

bool get_regs(pid_t pid, user_regs_struct *regs) {
    iovec iov{regs, sizeof(*regs)};
    return ptrace(PTRACE_GETREGSET, pid,
                  reinterpret_cast<void *>(static_cast<uintptr_t>(NT_PRSTATUS)), &iov) >= 0;
}

bool set_regs(pid_t pid, user_regs_struct *regs) {
    iovec iov{regs, sizeof(*regs)};
    return ptrace(PTRACE_SETREGSET, pid,
                  reinterpret_cast<void *>(static_cast<uintptr_t>(NT_PRSTATUS)), &iov) >= 0;
}

// Restores whatever register/scratch-memory state has been recorded so far
// and detaches, on ANY exit from do_inject() (success, error return, or an
// exception unwind). This replaces the previous pattern of calling
// exit()/die() directly from deep call sites, which skipped this cleanup
// entirely and could leave a live, system-critical daemon's registers
// pointed mid-call at dlopen with no restore and no detach.
class PtraceGuard {
public:
    explicit PtraceGuard(pid_t pid) : pid_(pid) {}
    PtraceGuard(const PtraceGuard &) = delete;
    PtraceGuard &operator=(const PtraceGuard &) = delete;

    ~PtraceGuard() {
        if (!attached_) return;
        // Best-effort: if the target has already died, these all fail
        // harmlessly (ESRCH) and PTRACE_DETACH below is a no-op as well.
        if (scratch_saved_) {
            iovec local{scratch_bytes_.data(), scratch_bytes_.size()};
            iovec remote{reinterpret_cast<void *>(scratch_addr_), scratch_bytes_.size()};
            process_vm_writev(pid_, &local, 1, &remote, 1, 0);
        }
        if (regs_saved_) {
            iovec iov{&saved_regs_, sizeof(saved_regs_)};
            ptrace(PTRACE_SETREGSET, pid_,
                   reinterpret_cast<void *>(static_cast<uintptr_t>(NT_PRSTATUS)), &iov);
        }
        ptrace(PTRACE_DETACH, pid_, nullptr, nullptr);
    }

    void mark_attached() { attached_ = true; }

    void save_regs(const user_regs_struct &regs) {
        saved_regs_ = regs;
        regs_saved_ = true;
    }

    void save_scratch(uintptr_t addr, std::vector<uint8_t> bytes) {
        scratch_addr_ = addr;
        scratch_bytes_ = std::move(bytes);
        scratch_saved_ = true;
    }

private:
    pid_t pid_;
    bool attached_ = false;
    bool regs_saved_ = false;
    bool scratch_saved_ = false;
    user_regs_struct saved_regs_{};
    uintptr_t scratch_addr_ = 0;
    std::vector<uint8_t> scratch_bytes_;
};

int do_inject(pid_t pid, const char *so_path, const long long *expected_start_time) {
    if (ptrace(PTRACE_ATTACH, pid, nullptr, nullptr) < 0) {
        std::fprintf(stderr, "[arirang_injector] PTRACE_ATTACH: %s\n", std::strerror(errno));
        return 2;
    }
    PtraceGuard guard(pid);
    guard.mark_attached();

    const WaitOutcome attach_wait = wait_for_stop(pid);
    if (attach_wait == WaitOutcome::kExited) {
        std::fprintf(stderr, "[arirang_injector] target died during attach\n");
        return 3;
    }
    if (attach_wait == WaitOutcome::kWaitFailed) {
        std::fprintf(stderr, "[arirang_injector] waitpid: %s\n", std::strerror(errno));
        return 2;
    }

    // The shell caller (module/service.sh) verifies process identity/start
    // time immediately before exec, but a PID can still be reused by an
    // unrelated process in the window before PTRACE_ATTACH actually stops
    // it. When the caller supplies the expected start time, repeat the
    // check now that the process is guaranteed stopped.
    if (expected_start_time != nullptr) {
        long long actual_start = 0;
        if (!read_pid_start_time(pid, &actual_start) || actual_start != *expected_start_time) {
            std::fprintf(stderr,
                         "[arirang_injector] pid start time changed after attach; aborting\n");
            return 6;
        }
    }

    // Registers and scratch bytes are restored by PtraceGuard even if dlopen
    // returns NULL. The only lasting side effect intended here is the
    // dynamic library mapping created by a successful dlopen.
    user_regs_struct saved{};
    if (!get_regs(pid, &saved)) {
        std::fprintf(stderr, "[arirang_injector] PTRACE_GETREGSET: %s\n", std::strerror(errno));
        return 2;
    }
    guard.save_regs(saved);

    const auto maps = read_maps(pid);
    const uintptr_t dlopen_addr = resolve_dlopen_in_target(maps);
    if (dlopen_addr == 0) {
        std::fprintf(stderr, "[arirang_injector] failed to resolve dlopen in target\n");
        return 2;
    }

    const size_t path_len = std::strlen(so_path) + 1;
    uintptr_t string_addr = 0;
    uintptr_t call_sp = saved.sp;
    if (!select_stack_scratch(maps, saved.sp, path_len, &string_addr, &call_sp)) {
        const MapEntry *scratch = find_rw_scratch(maps, path_len);
        if (scratch == nullptr) {
            std::fprintf(stderr, "[arirang_injector] could not find rw scratch region in target\n");
            return 2;
        }
        // find_rw_scratch() guarantees space for the path and this buffer.
        string_addr = scratch->end - 0x100 - path_len;
    }

    // Save original bytes so we can restore them after the call.
    std::vector<uint8_t> saved_bytes(path_len);
    if (!ptrace_read_memory(pid, string_addr, saved_bytes.data(), path_len)) {
        std::fprintf(stderr, "[arirang_injector] process_vm_readv: %s\n", std::strerror(errno));
        return 2;
    }
    // Register cleanup before writing, so even a partial write is restored.
    guard.save_scratch(string_addr, std::move(saved_bytes));
    if (!ptrace_write_memory(pid, string_addr, so_path, path_len)) {
        std::fprintf(stderr, "[arirang_injector] process_vm_writev: %s\n", std::strerror(errno));
        return 2;
    }

    user_regs_struct regs = saved;
    regs.regs[0] = string_addr;       // x0 = path
    regs.regs[1] = RTLD_NOW;           // x1 = flags
    // __loader_dlopen takes (path, flags, caller). caller=NULL is fine; the
    // bionic loader treats NULL as system caller. For public dlopen we only
    // need two args; the extra register is harmless.
    regs.regs[2] = 0;
    regs.regs[30] = 0;                 // LR=0 -> SIGSEGV when call returns
    regs.pc = dlopen_addr;
    // Clear AArch64 PSTATE.BTYPE (bits 10..11) so entering dlopen cannot trap
    // on BTI if the tracee was stopped right after an indirect branch.
    regs.pstate &= ~(static_cast<uint64_t>(0x3) << 10);
    // Realign SP to 16 bytes (AArch64 ABI requirement).
    regs.sp = call_sp & ~static_cast<uint64_t>(0xF);

    if (!set_regs(pid, &regs)) {
        std::fprintf(stderr, "[arirang_injector] PTRACE_SETREGSET: %s\n", std::strerror(errno));
        return 2;
    }

    // We do not plant a breakpoint instruction. LR=0 makes the remote call
    // fault after dlopen returns, which gives us a reliable stop point while
    // leaving target code pages untouched.
    if (ptrace(PTRACE_CONT, pid, nullptr, nullptr) < 0) {
        std::fprintf(stderr, "[arirang_injector] PTRACE_CONT: %s\n", std::strerror(errno));
        return 2;
    }

    user_regs_struct after{};
    constexpr int kMaxCallStops = 64;
    bool call_returned = false;
    for (int i = 0; i < kMaxCallStops; ++i) {
        int stop_sig = 0;
        const WaitOutcome call_wait = wait_for_stop(pid, &stop_sig);
        if (call_wait == WaitOutcome::kExited) {
            std::fprintf(stderr, "[arirang_injector] target died during remote call\n");
            return 3;
        }
        if (call_wait == WaitOutcome::kWaitFailed) {
            std::fprintf(stderr, "[arirang_injector] waitpid: %s\n", std::strerror(errno));
            return 2;
        }
        if (!get_regs(pid, &after)) {
            std::fprintf(stderr, "[arirang_injector] PTRACE_GETREGSET (post-call): %s\n",
                         std::strerror(errno));
            return 2;
        }
        if (is_remote_call_return(stop_sig, after.pc)) {
            call_returned = true;
            break;
        }
        if (is_fatal_fault_signal(stop_sig)) {
            std::fprintf(stderr,
                         "[arirang_injector] remote call fault: signal=%d pc=0x%llx\n",
                         stop_sig, (unsigned long long)after.pc);
            return 5;
        }
        // Leave the tracee stopped at the limit so PtraceGuard can restore it.
        if (i + 1 == kMaxCallStops) break;
        const int resume_sig = remote_resume_signal(stop_sig);
        if (ptrace(PTRACE_CONT, pid, nullptr,
                   reinterpret_cast<void *>(static_cast<uintptr_t>(resume_sig))) < 0) {
            std::fprintf(stderr, "[arirang_injector] PTRACE_CONT: %s\n", std::strerror(errno));
            return 2;
        }
    }
    if (!call_returned) {
        std::fprintf(stderr, "[arirang_injector] remote call exceeded %d stops (pc=0x%llx)\n",
                     kMaxCallStops, (unsigned long long)after.pc);
        return 5;
    }
    const uintptr_t dl_result = static_cast<uintptr_t>(after.regs[0]);
    std::fprintf(stderr, "[arirang_injector] dlopen returned 0x%lx (pc=0x%llx)\n",
                 (unsigned long)dl_result,
                 (unsigned long long)after.pc);

    // Falling out of scope here runs PtraceGuard's destructor, which
    // restores the saved scratch bytes and registers and detaches.
    if (dl_result == 0) {
        std::fprintf(stderr, "[arirang_injector] dlopen returned NULL\n");
        return 4;
    }
    return 0;
}

int do_config(const char *path, const char *key) {
    // service.sh uses this lightweight JSON accessor to avoid carrying shell
    // JSON parsing assumptions. It intentionally supports only top-level keys,
    // matching the flat config snapshot written by the manager app.
    std::string content = read_file(path);
    if (content.empty()) return 10;
    try {
        auto j = nlohmann::json::parse(content);
        if (j.contains(key)) {
            auto val = j[key];
            if (val.is_string()) std::printf("%s", val.get<std::string>().c_str());
            else if (val.is_boolean()) std::printf("%s", val.get<bool>() ? "true" : "false");
            else if (val.is_number()) std::printf("%s", val.dump().c_str());
            else std::printf("%s", val.dump().c_str());
            return 0;
        }
    } catch (const std::exception &e) {
        std::fprintf(stderr, "[arirang_injector] config error: %s\n", e.what());
    }
    return 11;
}

} // namespace

int main(int argc, char **argv) {
    if (argc < 2) {
        std::fprintf(stderr, "usage:\n");
        std::fprintf(stderr, "  %s <pid> <absolute-path-to-.so> [expected-start-time]\n", argv[0]);
        std::fprintf(stderr, "  %s config <path> <key>\n", argv[0]);
        return 1;
    }

    if (std::strcmp(argv[1], "config") == 0) {
        if (argc != 4) {
            std::fprintf(stderr, "usage: %s config <path> <key>\n", argv[0]);
            return 1;
        }
        return do_config(argv[2], argv[3]);
    }

    if (argc != 3 && argc != 4) {
        std::fprintf(stderr, "usage: %s <pid> <absolute-path-to-.so> [expected-start-time]\n",
                     argv[0]);
        return 1;
    }

    const pid_t pid = static_cast<pid_t>(std::atoi(argv[1]));
    const char *path = argv[2];
    if (pid <= 0) {
        std::fprintf(stderr, "invalid pid\n");
        return 1;
    }

    long long expected_start = 0;
    const long long *expected_start_ptr = nullptr;
    if (argc == 4) {
        const char *start_str = argv[3];
        if (*start_str == '\0') {
            std::fprintf(stderr, "invalid start time argument\n");
            return 1;
        }
        for (const char *p = start_str; *p != '\0'; ++p) {
            if (*p < '0' || *p > '9') {
                std::fprintf(stderr, "invalid start time argument\n");
                return 1;
            }
        }
        errno = 0;
        char *end = nullptr;
        expected_start = std::strtoll(start_str, &end, 10);
        if (errno != 0 || end == start_str || *end != '\0') {
            std::fprintf(stderr, "invalid start time argument\n");
            return 1;
        }
        expected_start_ptr = &expected_start;
    }

    return do_inject(pid, path, expected_start_ptr);
}

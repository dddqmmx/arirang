#include "system_property_spoofer.hpp"

#include "getprop_exec.hpp"
#include "hook/inline_hook.hpp"
#include "jni_utils.hpp"
#include "logging.hpp"
#include "property_policy.hpp"
#include "runtime_config.hpp"

#include <algorithm>
#include <array>
#include <atomic>
#include <cerrno>
#include <cstring>
#include <dlfcn.h>
#include <limits.h>
#include <memory>
#include <mutex>
#include <sys/system_properties.h>
#include <unistd.h>

namespace arirang {
namespace {

using NativeGetWithDefault = jstring (*)(JNIEnv *, jclass, jstring, jstring);
using NativeGetLong = jlong (*)(JNIEnv *, jclass, jstring, jlong);

std::atomic<NativeGetWithDefault> original_native_get_with_default{nullptr};
std::atomic<NativeGetLong> original_native_get_long{nullptr};

using LibcSystemPropertyGet = int (*)(const char *, char *);
void *original_system_property_get = nullptr;

using LibcSystemPropertyReadCallback = void (*)(const prop_info *, void (*)(void *, const char *, const char *, uint32_t), void *);
void *original_system_property_read_callback = nullptr;

using LibcSystemPropertyRead = int (*)(const prop_info *, char *, char *);
void *original_system_property_read = nullptr;

using LibcSystemPropertyForeach = int (*)(void (*)(const prop_info *, void *), void *);
std::atomic<LibcSystemPropertyForeach> system_property_foreach_fn{nullptr};

using LibcExecve = int (*)(const char *, char *const [], char *const []);
void *original_execve = nullptr;

std::atomic<bool> active_process{false};
std::mutex install_mutex;
bool hooks_installed = false;
PropertySpooferResult last_install_result;

template <typename Function>
Function load_original(void *const *slot) {
    return reinterpret_cast<Function>(__atomic_load_n(slot, __ATOMIC_ACQUIRE));
}

bool install_libc_hook(void *target, void *handler, void **original, const char *name) {
    if (target == nullptr) return false;
    if (inline_hook_branch(target, handler, original)) return true;
    log_warn(std::string("failed to install atomic libc hook: ") + name);
    return false;
}

size_t copy_property_value(char *destination, const std::string &replacement) {
    if (destination == nullptr) return 0;
    const size_t copy_size = std::min(replacement.size(),
                                      static_cast<size_t>(PROP_VALUE_MAX - 1));
    std::memcpy(destination, replacement.data(), copy_size);
    destination[copy_size] = '\0';
    return copy_size;
}

jstring call_original_jni(JNIEnv *env, jclass clazz, jstring key, jstring fallback) {
    const auto original = original_native_get_with_default.load(std::memory_order_acquire);
    return original != nullptr
        ? original(env, clazz, key, fallback)
        : fallback;
}

jstring native_get_with_default(JNIEnv *env, jclass clazz, jstring key, jstring fallback) {
    // The master `enabled` flag is checked inside property_replacement_for, so
    // this guard only short-circuits the cases that must not touch JNI.
    const auto config = current_runtime_config();
    if (!active_process.load(std::memory_order_relaxed) || config == nullptr ||
        env == nullptr || key == nullptr) {
        return call_original_jni(env, clazz, key, fallback);
    }

    const char *chars = env->GetStringUTFChars(key, nullptr);
    if (chars == nullptr) return nullptr;
    PropertyReplacement replacement;
    const bool replaced = property_replacement_for(*config, chars, &replacement);
    env->ReleaseStringUTFChars(key, chars);
    if (replaced) {
        // Return a fresh Java string: the replacement lives in the immutable
        // runtime snapshot, which outlives this call but is not a JNI object.
        jstring result = new_jstring_utf8(env, *replacement.text);
        if (result == nullptr && env->ExceptionCheck()) return nullptr;
        return result != nullptr ? result : call_original_jni(env, clazz, key, fallback);
    }

    return call_original_jni(env, clazz, key, fallback);
}

jlong native_get_long(JNIEnv *env, jclass clazz, jstring key, jlong fallback) {
    const auto config = current_runtime_config();
    if (!active_process.load(std::memory_order_relaxed) || config == nullptr ||
        env == nullptr || key == nullptr) {
        const auto original = original_native_get_long.load(std::memory_order_acquire);
        return original != nullptr
            ? original(env, clazz, key, fallback)
            : fallback;
    }

    const char *chars = env->GetStringUTFChars(key, nullptr);
    if (chars == nullptr) return fallback;
    int64_t replacement = 0;
    const bool replaced = integer_property_replacement_for(*config, chars, &replacement);
    env->ReleaseStringUTFChars(key, chars);
    if (replaced) return static_cast<jlong>(replacement);

    const auto original = original_native_get_long.load(std::memory_order_acquire);
    return original != nullptr
        ? original(env, clazz, key, fallback)
        : fallback;
}

// Libc hooks
int fake_system_property_get(const char *name, char *value) {
    const auto config = current_runtime_config();
    if (active_process.load(std::memory_order_relaxed) && config != nullptr &&
        name != nullptr && value != nullptr) {
        PropertyReplacement replacement;
        if (property_replacement_for(*config, name, &replacement)) {
            // __system_property_get requires a NUL-terminated value no longer
            // than PROP_VALUE_MAX, even when the replacement came from JSON.
            return static_cast<int>(copy_property_value(value, *replacement.text));
        }
    }
    const auto original = load_original<LibcSystemPropertyGet>(&original_system_property_get);
    return original != nullptr
        ? original(name, value)
        : 0;
}

struct CallbackWrapper {
    void (*callback)(void *, const char *, const char *, uint32_t);
    void *cookie;
};

void fake_read_callback_handler(void *cookie, const char *name, const char *value, uint32_t serial) {
    auto *wrapper = static_cast<CallbackWrapper *>(cookie);
    if (wrapper == nullptr || wrapper->callback == nullptr) return;
    const auto config = current_runtime_config();
    if (active_process.load(std::memory_order_relaxed) && config != nullptr &&
        name != nullptr) {
        PropertyReplacement replacement;
        if (property_replacement_for(*config, name, &replacement)) {
            // Preserve the original property serial. Some callers use it as a
            // change token; changing it here would make the spoof observable.
            std::array<char, PROP_VALUE_MAX> bounded{};
            copy_property_value(bounded.data(), *replacement.text);
            wrapper->callback(wrapper->cookie, name, bounded.data(), serial);
            return;
        }
    }
    wrapper->callback(wrapper->cookie, name, value, serial);
}

void fake_system_property_read_callback(const prop_info *pi,
                                        void (*callback)(void *, const char *, const char *, uint32_t),
                                        void *cookie) {
    const auto original = load_original<LibcSystemPropertyReadCallback>(
        &original_system_property_read_callback);
    if (original == nullptr || callback == nullptr) return;
    CallbackWrapper wrapper = {callback, cookie};
    // The wrapper lives on this stack because bionic invokes the callback
    // synchronously from __system_property_read_callback.
    original(pi, fake_read_callback_handler, &wrapper);
}

int fake_system_property_read(const prop_info *pi, char *name, char *value) {
    const auto original = load_original<LibcSystemPropertyRead>(&original_system_property_read);
    if (original == nullptr) return 0;
    int res = original(pi, name, value);
    if (res > 0 && active_process.load(std::memory_order_relaxed) &&
        name != nullptr && value != nullptr) {
        const auto config = current_runtime_config();
        if (config != nullptr) {
            PropertyReplacement replacement;
            if (property_replacement_for(*config, name, &replacement)) {
                return static_cast<int>(copy_property_value(value, *replacement.text));
            }
        }
    }
    return res;
}

bool write_all_fd(int fd, const char *data, size_t length) {
    size_t offset = 0;
    while (offset < length) {
        const ssize_t written = ::write(fd, data + offset, length - offset);
        if (written > 0) {
            offset += static_cast<size_t>(written);
            continue;
        }
        if (written < 0 && errno == EINTR) continue;
        return false;
    }
    return true;
}

struct StackLineWriter {
    int fd = STDOUT_FILENO;
    char buffer[4096];
    size_t used = 0;
    bool ok = true;

    void flush() {
        if (!ok || used == 0) return;
        if (!write_all_fd(fd, buffer, used)) {
            ok = false;
        }
        used = 0;
    }

    void append(const char *data, size_t length) {
        if (!ok || data == nullptr || length == 0) return;
        if (length > sizeof(buffer) - used) {
            flush();
            if (!ok) return;
        }
        if (length > sizeof(buffer)) {
            if (!write_all_fd(fd, data, length)) {
                ok = false;
            }
            return;
        }
        std::memcpy(buffer + used, data, length);
        used += length;
    }

    void append_cstr(const char *str) {
        if (str != nullptr) append(str, std::strlen(str));
    }
};

struct DumpPropertiesContext {
    const Config *config = nullptr;
    StackLineWriter *writer = nullptr;
    LibcSystemPropertyReadCallback read_callback = nullptr;
};

void dump_property_value_cb(void *cookie, const char *name, const char *value, uint32_t) {
    auto *ctx = static_cast<DumpPropertiesContext *>(cookie);
    if (ctx == nullptr || ctx->config == nullptr || ctx->writer == nullptr ||
        !ctx->writer->ok || name == nullptr) {
        return;
    }
    std::array<char, PROP_VALUE_MAX> replaced{};
    size_t replaced_len = 0;
    const char *final_value = value != nullptr ? value : "";
    size_t final_len = std::strlen(final_value);
    if (format_property_replacement(*ctx->config, name, replaced.data(), replaced.size(),
                                    PROP_VALUE_MAX - 1, &replaced_len)) {
        final_value = replaced.data();
        final_len = replaced_len;
    }
    ctx->writer->append("[", 1);
    ctx->writer->append_cstr(name);
    ctx->writer->append("]: [", 4);
    ctx->writer->append(final_value, final_len);
    ctx->writer->append("]\n", 2);
}

void dump_property_entry_cb(const prop_info *pi, void *cookie) {
    auto *ctx = static_cast<DumpPropertiesContext *>(cookie);
    if (ctx == nullptr || ctx->read_callback == nullptr || ctx->writer == nullptr ||
        !ctx->writer->ok || pi == nullptr) {
        return;
    }
    ctx->read_callback(pi, dump_property_value_cb, ctx);
}

int fake_execve(const char *pathname, char *const argv[], char *const envp[]) {
    // Runs in a freshly forked/vforked child before image replacement.
    // Everything on this path is lock-free and heap-free (async-signal-safe).
    if (active_process.load(std::memory_order_acquire) && pathname != nullptr) {
        const Config *config = current_runtime_config_raw();
        if (config != nullptr) {
            std::array<char, PROP_VALUE_MAX + 1> value_buf{};
            const GetpropExecPlan plan = plan_getprop_exec(
                *config, pathname, argv, value_buf.data(), value_buf.size(), PROP_VALUE_MAX - 1);
            if (plan.action == GetpropExecAction::kSingleValue) {
                value_buf[plan.value_length] = '\n';
                const bool ok = write_all_fd(STDOUT_FILENO, value_buf.data(), plan.value_length + 1);
                _exit(ok ? 0 : 1);
            }
            if (plan.action == GetpropExecAction::kDumpAll) {
                const auto foreach_fn = system_property_foreach_fn.load(std::memory_order_acquire);
                const auto read_cb = load_original<LibcSystemPropertyReadCallback>(
                    &original_system_property_read_callback);
                if (foreach_fn != nullptr && read_cb != nullptr) {
                    StackLineWriter writer;
                    DumpPropertiesContext ctx{config, &writer, read_cb};
                    foreach_fn(dump_property_entry_cb, &ctx);
                    writer.flush();
                    _exit(writer.ok ? 0 : 1);
                }
            }
        }
    }
    const auto original = load_original<LibcExecve>(&original_execve);
    if (original != nullptr) return original(pathname, argv, envp);
    errno = ENOSYS;
    return -1;
}

} // namespace

PropertySpooferResult install_system_property_spoofer(
    zygisk::Api *api,
    JNIEnv *env,
    const Config &config,
    bool should_spoof_process
) {
    PropertySpooferResult result;
    result.active = should_spoof_process;

    active_process.store(should_spoof_process, std::memory_order_release);
    if (!should_spoof_process || api == nullptr || env == nullptr) return result;
    initialize_runtime_config(config);

    std::lock_guard<std::mutex> lock(install_mutex);
    if (hooks_installed) {
        result = last_install_result;
        result.already_installed = true;
        return result;
    }

    // Layer 1: framework Java callers normally reach android.os.SystemProperties
    // native_get/native_get_long. Zygisk gives us a stable JNI-native hook point
    // before apps start caching Build.* fields.
    JNINativeMethod methods[] = {
        {
            const_cast<char *>("native_get"),
            const_cast<char *>("(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"),
            reinterpret_cast<void *>(native_get_with_default),
        },
        {
            const_cast<char *>("native_get_long"),
            const_cast<char *>("(Ljava/lang/String;J)J"),
            reinterpret_cast<void *>(native_get_long),
        },
    };
    api->hookJniNativeMethods(env, "android/os/SystemProperties", methods, 2);
    if (methods[0].fnPtr != reinterpret_cast<void *>(native_get_with_default)) {
        original_native_get_with_default.store(
            reinterpret_cast<NativeGetWithDefault>(methods[0].fnPtr),
            std::memory_order_release);
        result.jni_get = true;
    }
    if (methods[1].fnPtr != reinterpret_cast<void *>(native_get_long)) {
        original_native_get_long.store(
            reinterpret_cast<NativeGetLong>(methods[1].fnPtr),
            std::memory_order_release);
        result.jni_get_long = true;
    }

    // Layer 2: native libraries can bypass android.os.SystemProperties and call
    // libc property APIs directly. Inline hooks cover the common bionic entry
    // points used by C/C++ code and command-line helpers inside the process.
    void *libc = dlopen("libc.so", RTLD_NOW);
    if (libc != nullptr) {
        void *get_fn = dlsym(libc, "__system_property_get");
        result.libc_get = install_libc_hook(
            get_fn, reinterpret_cast<void *>(fake_system_property_get),
            &original_system_property_get, "__system_property_get");
        void *read_fn = dlsym(libc, "__system_property_read_callback");
        result.libc_read_callback = install_libc_hook(
            read_fn, reinterpret_cast<void *>(fake_system_property_read_callback),
            &original_system_property_read_callback, "__system_property_read_callback");
        void *read_old_fn = dlsym(libc, "__system_property_read");
        result.libc_read = install_libc_hook(
            read_old_fn, reinterpret_cast<void *>(fake_system_property_read),
            &original_system_property_read, "__system_property_read");
        void *foreach_fn = dlsym(libc, "__system_property_foreach");
        if (foreach_fn != nullptr) {
            system_property_foreach_fn.store(
                reinterpret_cast<LibcSystemPropertyForeach>(foreach_fn),
                std::memory_order_release);
            result.libc_foreach = true;
        }
        void *execve_fn = dlsym(libc, "execve");
        result.execve = install_libc_hook(execve_fn, reinterpret_cast<void *>(fake_execve),
                                          &original_execve, "execve");
        dlclose(libc);
    }

    // Nothing landed: leave the flag open so a later attempt can still install.
    // Setting it regardless (as this used to) made "installed" a lie the
    // runtime-status layer would then repeat to the user.
    hooks_installed = result.installed() > 0 || result.execve;
    last_install_result = result;
    if (hooks_installed) {
        log_info("installed SystemProperties JNI and Libc hooks (expanded)");
    } else {
        log_warn("SystemProperties spoofing installed no hooks");
    }
    return result;
}

} // namespace arirang

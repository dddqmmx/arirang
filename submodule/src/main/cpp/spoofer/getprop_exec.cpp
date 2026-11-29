#include "getprop_exec.hpp"

#include "property_policy.hpp"

#include <algorithm>
#include <cstdint>
#include <cstring>

namespace arirang {
namespace {

constexpr size_t kMaxPathScan = 4096;

// Returns pointer to the basename component of `path`, or nullptr if `path` is
// null, empty, or exceeds kMaxPathScan bytes without NUL.
const char *safe_basename(const char *path) {
    if (path == nullptr) return nullptr;
    const char *base = path;
    for (size_t i = 0; i < kMaxPathScan; ++i) {
        const char ch = path[i];
        if (ch == '\0') {
            return *base == '\0' ? nullptr : base;
        }
        if (ch == '/') {
            base = path + i + 1;
        }
    }
    return nullptr;
}

bool equals_literal(const char *str, const char *literal) {
    return str != nullptr && std::strcmp(str, literal) == 0;
}

// Formats a signed 64-bit integer as base-10 ASCII into `buf` (at least 24 bytes).
// Async-signal-safe: avoids snprintf/locale/heap.
size_t format_int64_ascii(int64_t value, char *buf, size_t capacity) {
    if (buf == nullptr || capacity == 0) return 0;

    char tmp[24];
    size_t pos = 0;
    const bool negative = value < 0;
    uint64_t mag = negative
        ? (static_cast<uint64_t>(-(value + 1)) + 1ULL)
        : static_cast<uint64_t>(value);

    do {
        tmp[pos++] = static_cast<char>('0' + (mag % 10ULL));
        mag /= 10ULL;
    } while (mag > 0 && pos < sizeof(tmp));

    if (negative && pos < sizeof(tmp)) {
        tmp[pos++] = '-';
    }

    const size_t out_len = std::min(pos, capacity - 1);
    for (size_t i = 0; i < out_len; ++i) {
        buf[i] = tmp[pos - 1 - i];
    }
    buf[out_len] = '\0';
    return out_len;
}

bool resolve_getprop_arg_start(const char *pathname,
                               const char *const argv[],
                               size_t *out_arg_start) {
    if (pathname == nullptr || argv == nullptr || argv[0] == nullptr || out_arg_start == nullptr) {
        return false;
    }
    const char *path_base = safe_basename(pathname);
    if (path_base == nullptr) return false;

    if (equals_literal(path_base, "getprop")) {
        *out_arg_start = 1;
        return true;
    }

    if (equals_literal(path_base, "toolbox") || equals_literal(path_base, "toybox")) {
        const char *argv0_base = safe_basename(argv[0]);
        if (equals_literal(argv0_base, "getprop")) {
            *out_arg_start = 1;
            return true;
        }
        if (equals_literal(argv[1], "getprop")) {
            *out_arg_start = 2;
            return true;
        }
    }

    return false;
}

} // namespace

bool has_any_property_spoof(const Config &config) {
    if (!config.enabled) return false;
    if (config.device_info_enabled) return true;
    if (config.unique_identifier_enabled && !config.serial.empty()) return true;
    return !config.gsm_sim_operator_iso_country.empty() ||
           !config.gsm_operator_iso_country.empty() ||
           !config.gsm_sim_operator_numeric.empty() ||
           !config.gsm_operator_numeric.empty() ||
           !config.gsm_sim_operator_alpha.empty() ||
           !config.gsm_operator_alpha.empty();
}

bool format_property_replacement(const Config &config,
                                 const char *key,
                                 char *out_buf,
                                 size_t out_capacity,
                                 size_t max_value_len,
                                 size_t *out_length) {
    if (key == nullptr || out_buf == nullptr || out_capacity == 0 || out_length == nullptr) {
        return false;
    }
    const size_t limit = std::min(max_value_len, out_capacity - 1);

    PropertyReplacement replacement;
    if (property_replacement_for(config, key, &replacement)) {
        const size_t copy_len = std::min(replacement.text->size(), limit);
        if (copy_len > 0) {
            std::memcpy(out_buf, replacement.text->data(), copy_len);
        }
        out_buf[copy_len] = '\0';
        *out_length = copy_len;
        return true;
    }

    int64_t number = 0;
    if (integer_property_replacement_for(config, key, &number)) {
        char num_buf[24];
        const size_t num_len = format_int64_ascii(number, num_buf, sizeof(num_buf));
        const size_t copy_len = std::min(num_len, limit);
        if (copy_len > 0) {
            std::memcpy(out_buf, num_buf, copy_len);
        }
        out_buf[copy_len] = '\0';
        *out_length = copy_len;
        return true;
    }

    return false;
}

GetpropExecPlan plan_getprop_exec(const Config &config,
                                  const char *pathname,
                                  const char *const argv[],
                                  char *value_buf,
                                  size_t value_buf_capacity,
                                  size_t max_value_len) {
    GetpropExecPlan plan;
    if (!config.enabled) return plan;

    size_t arg_index = 0;
    if (!resolve_getprop_arg_start(pathname, argv, &arg_index)) {
        return plan;
    }

    // Handle options before positional arguments.
    // Android toolbox/toybox getprop accepts -T (type) and -Z (SELinux context);
    // neither prints property values, so any option other than "--" passes through.
    const char *first = argv[arg_index];
    if (first != nullptr && first[0] == '-') {
        if (equals_literal(first, "--")) {
            ++arg_index;
        } else {
            return plan;
        }
    }

    const char *arg0 = argv[arg_index];
    if (arg0 == nullptr) {
        if (has_any_property_spoof(config)) {
            plan.action = GetpropExecAction::kDumpAll;
        }
        return plan;
    }

    const char *arg1 = argv[arg_index + 1];
    const char *arg2 = (arg1 != nullptr) ? argv[arg_index + 2] : nullptr;
    if (arg2 != nullptr) {
        // getprop accepts at most [NAME [DEFAULT]]; let real getprop report usage error.
        return plan;
    }

    size_t len = 0;
    if (format_property_replacement(config, arg0, value_buf, value_buf_capacity,
                                    max_value_len, &len)) {
        plan.action = GetpropExecAction::kSingleValue;
        plan.value_length = len;
    }
    return plan;
}

} // namespace arirang

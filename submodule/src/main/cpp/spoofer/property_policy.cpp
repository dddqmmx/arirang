#include "property_policy.hpp"

#include <cstring>

namespace arirang {
namespace {

// Android exposes build identity through several partition-scoped property
// namespaces (ro.product.brand, ro.product.vendor.brand, ...). Matching every
// mirror is what stops an app from recovering the real value from a variant
// prefix that was overlooked.
struct ProductField {
    const char *suffix;
    std::string Config::*member;
};

constexpr ProductField kProductFields[] = {
    {"brand", &Config::build_brand},
    {"manufacturer", &Config::build_manufacturer},
    {"model", &Config::build_model},
    {"device", &Config::build_device},
    {"name", &Config::build_product},
};

constexpr const char *kPartitions[] = {
    "",
    "vendor.",
    "system.",
    "odm.",
    "product.",
    "system_ext.",
};

// Properties that exist in exactly one namespace, plus the non-product
// aliases of the same identity fields.
struct SingleField {
    const char *name;
    std::string Config::*member;
};

constexpr SingleField kSingleFields[] = {
    {"ro.product.board", &Config::build_board},
    {"ro.board.platform", &Config::build_board},
    {"ro.hardware", &Config::build_hardware},
    {"ro.boot.hardware", &Config::build_hardware},
    {"ro.build.display.id", &Config::build_display},
    {"ro.build.host", &Config::build_host},
    {"ro.build.id", &Config::build_id},
    {"ro.build.tags", &Config::build_tags},
    {"ro.build.type", &Config::build_type},
    {"ro.build.user", &Config::build_user},
};

constexpr const char *kFingerprintKeys[] = {
    "ro.build.fingerprint",
    "ro.vendor.build.fingerprint",
    "ro.system.build.fingerprint",
    "ro.odm.build.fingerprint",
    "ro.product.build.fingerprint",
    "ro.system_ext.build.fingerprint",
    "ro.bootimage.build.fingerprint",
};

constexpr const char *kSerialKeys[] = {
    "ro.serialno",
    "ro.boot.serialno",
};

// Mirrored from the app-side SIM config because native code can intercept libc
// property reads before any framework hook runs. These are gated on the master
// `enabled` flag only (checked by callers), not on device_info_enabled: they
// describe the SIM, not the handset.
struct GsmField {
    const char *name;
    std::string Config::*member;
};

constexpr GsmField kGsmFields[] = {
    {"gsm.sim.operator.iso-country", &Config::gsm_sim_operator_iso_country},
    {"gsm.operator.iso-country", &Config::gsm_operator_iso_country},
    {"gsm.sim.operator.numeric", &Config::gsm_sim_operator_numeric},
    {"gsm.operator.numeric", &Config::gsm_operator_numeric},
    {"gsm.sim.operator.alpha", &Config::gsm_sim_operator_alpha},
    {"gsm.operator.alpha", &Config::gsm_operator_alpha},
};

// A tree with a SIM in it. Reporting "not present" alongside a spoofed
// operator would be an obvious tell, so the state is pinned too.
const std::string kSimLoaded = "LOADED,LOADED";

// Allocation-free comparison of `key` against
// "ro.product." + <partition> + <suffix>; this runs on every hooked property
// read, so it must not build a std::string.
bool is_product_key(const char *key, const char *partition, const char *suffix) {
    constexpr char kPrefix[] = "ro.product.";
    constexpr size_t kPrefixLength = sizeof(kPrefix) - 1;

    const char *cursor = key;
    if (std::strncmp(cursor, kPrefix, kPrefixLength) != 0) return false;
    cursor += kPrefixLength;

    const size_t partition_length = std::strlen(partition);
    if (std::strncmp(cursor, partition, partition_length) != 0) return false;
    cursor += partition_length;

    return std::strcmp(cursor, suffix) == 0;
}

bool match_product_field(const char *key, const Config &config, const std::string **out) {
    for (const auto &field : kProductFields) {
        for (const char *partition : kPartitions) {
            if (is_product_key(key, partition, field.suffix)) {
                *out = &(config.*(field.member));
                return true;
            }
        }
    }
    return false;
}

bool match_single_field(const char *key, const Config &config, const std::string **out) {
    for (const auto &field : kSingleFields) {
        if (std::strcmp(key, field.name) == 0) {
            *out = &(config.*(field.member));
            return true;
        }
    }
    return false;
}

bool match_any_name(const char *key, const char *const *names, size_t count) {
    for (size_t i = 0; i < count; ++i) {
        if (std::strcmp(key, names[i]) == 0) return true;
    }
    return false;
}

const std::string *device_identity_value(const Config &config, const char *key) {
    if (!config.device_info_enabled) return nullptr;

    const std::string *value = nullptr;
    if (match_product_field(key, config, &value)) return value;
    if (match_single_field(key, config, &value)) return value;

    if (match_any_name(key, kFingerprintKeys,
                       sizeof(kFingerprintKeys) / sizeof(kFingerprintKeys[0]))) {
        return &config.build_fingerprint;
    }
    return nullptr;
}

const std::string *serial_value(const Config &config, const char *key) {
    if (!config.unique_identifier_enabled || config.serial.empty()) return nullptr;
    if (match_any_name(key, kSerialKeys, sizeof(kSerialKeys) / sizeof(kSerialKeys[0]))) {
        return &config.serial;
    }
    return nullptr;
}

bool has_gsm_override(const Config &config) {
    for (const auto &field : kGsmFields) {
        if (!(config.*(field.member)).empty()) return true;
    }
    return false;
}

const std::string *gsm_value(const Config &config, const char *key) {
    for (const auto &field : kGsmFields) {
        if (std::strcmp(key, field.name) == 0) return &(config.*(field.member));
    }
    if (std::strcmp(key, "gsm.sim.state") == 0 && has_gsm_override(config)) {
        return &kSimLoaded;
    }
    return nullptr;
}

} // namespace

bool property_replacement_for(const Config &config, const char *key,
                              PropertyReplacement *out) {
    if (key == nullptr || out == nullptr || !config.enabled) return false;

    const std::string *text = device_identity_value(config, key);
    if (text == nullptr) text = serial_value(config, key);
    if (text == nullptr) text = gsm_value(config, key);
    if (text == nullptr || text->empty()) return false;

    out->text = text;
    return true;
}

bool integer_property_replacement_for(const Config &config, const char *key,
                                      int64_t *out) {
    if (key == nullptr || out == nullptr || !config.enabled) return false;
    if (!config.device_info_enabled) return false;
    if (std::strcmp(key, "ro.build.date.utc") != 0) return false;

    // Build.TIME is milliseconds; the property is seconds.
    *out = config.build_time / 1000;
    return true;
}

} // namespace arirang

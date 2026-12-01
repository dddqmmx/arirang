#include "build_spoofer.hpp"
#include "config_source.hpp"
#include "install_status.hpp"
#include "jni_utils.hpp"
#include "logging.hpp"
#include "runtime_config.hpp"
#include "sensor_spoofer.hpp"
#include "status_reporter.hpp"
#include "system_property_spoofer.hpp"

#include <jni.h>
#include <unistd.h>

#include <cstdint>
#include <mutex>
#include <string>

namespace arirang {
namespace {

constexpr uid_t kSystemUid = 1000;
constexpr uid_t kPhoneUid = 1001;

std::mutex g_install_mutex;
bool g_installed = false;

jclass g_long_class = nullptr;
jmethodID g_long_value_of = nullptr;

std::string read_jstring(JNIEnv *env, jstring value) {
    if (env == nullptr || value == nullptr) return {};
    const char *chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return {};
    }
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    return out;
}

void log_config_summary(const LoadedConfig &loaded) {
    const Config &config = loaded.config;
    log_info(
        std::string("system_hook: loaded config from ") + loaded.source +
        " uniqueIdentifierEnabled=" + (config.unique_identifier_enabled ? "true" : "false") +
        " widevineLen=" + std::to_string(config.widevine_id.size()) +
        " locationConfigVersion=" + std::to_string(config.location_config_version) +
        " wifiConfigVersion=" + std::to_string(config.wifi_config_version) +
        " sensorConfigEnabled=" + (config.sensor_config_enabled ? "true" : "false") +
        " sensorBlacklist=" + std::to_string(config.sensor_blacklist.size()) +
        " sensorOverrides=" + std::to_string(config.sensor_overrides.size()) +
        " sensorInjections=" + std::to_string(config.sensor_injections.size()) +
        " systemSettingEnabled=" + (config.system_setting_enabled ? "true" : "false") +
        " perAppTimeZoneEnabled=" + (config.per_app_time_zone_enabled ? "true" : "false"));
}

void add_sensor_status(StatusReport *report, const Config &config,
                       const SensorSpooferResult &sensor) {
    const bool requested = config.enabled && config.sensor_config_enabled;
    const status::InstallEvidence list{
        true,
        requested,
        2,
        sensor.on_transact ? (sensor.bridge ? 2 : 1) : 0,
        false,
    };
    report->add("sensor", "sensor_list", status::installation_state(list),
                status::installation_detail(list) + " helpers=" + (sensor.bridge ? "yes" : "no") +
                    " onTransact=" + (sensor.on_transact ? "yes" : "no"));
    const status::InstallEvidence precision{true, requested, 1, sensor.send_objects ? 1 : 0, false};
    report->add("sensor", "sensor_precision", status::installation_state(precision),
                status::installation_detail(precision) +
                    " sendObjects=" + (sensor.send_objects ? "yes" : "no"));
}

StatusReport build_status_report(const LoadedConfig &loaded,
                                 const Config &config,
                                 const BuildSpoofResult &build,
                                 const PropertySpooferResult &property,
                                 const SensorSpooferResult *sensor) {
    StatusReport report;
    if (loaded.ok()) {
        report.set_config(loaded);
    } else {
        report.set_config_failure(loaded.error);
    }

    const status::InstallEvidence build_evidence{
        true, build.enabled, build.expected, build.applied, false};
    report.add("device_info", "build_fields", status::installation_state(build_evidence),
               status::installation_detail(build_evidence));

    const bool execve_covered = property.execve_getprop_spoofed();
    const int32_t readers = (property.jni_get ? 1 : 0) + (property.jni_get_long ? 1 : 0) +
        (property.libc_get ? 1 : 0) + (property.libc_read_callback ? 1 : 0) +
        (property.libc_read ? 1 : 0) + (execve_covered ? 1 : 0);
    const auto add_property = [&](const char *feature, bool requested) {
        const bool gap = requested && !execve_covered;
        const status::InstallEvidence evidence{property.active, requested, 6, readers, gap};
        report.add(feature, "property_reads", status::installation_state(evidence),
                   status::installation_detail(evidence) +
                       (gap ? " external-getprop-uncovered" : ""));
    };
    add_property("device_info", config.enabled && config.device_info_enabled);
    add_property("unique_identifier",
                 config.enabled && config.unique_identifier_enabled && !config.serial.empty());
    add_property("sim", config.enabled && (!config.gsm_sim_operator_numeric.empty() ||
        !config.gsm_operator_numeric.empty() || !config.gsm_sim_operator_alpha.empty() ||
        !config.gsm_operator_alpha.empty() || !config.gsm_sim_operator_iso_country.empty() ||
        !config.gsm_operator_iso_country.empty()));

    if (sensor != nullptr) {
        add_sensor_status(&report, config, *sensor);
    }
    return report;
}

jobject box_long(JNIEnv *env, int64_t value) {
    jclass long_cls = g_long_class;
    jmethodID value_of = g_long_value_of;
    jclass local_cls = nullptr;
    if (long_cls == nullptr || value_of == nullptr) {
        local_cls = env->FindClass("java/lang/Long");
        if (local_cls == nullptr) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            return nullptr;
        }
        value_of = env->GetStaticMethodID(local_cls, "valueOf", "(J)Ljava/lang/Long;");
        if (value_of == nullptr) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            env->DeleteLocalRef(local_cls);
            return nullptr;
        }
        long_cls = local_cls;
    }

    jobject boxed = env->CallStaticObjectMethod(long_cls, value_of, static_cast<jlong>(value));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        boxed = nullptr;
    }
    if (local_cls != nullptr) {
        env->DeleteLocalRef(local_cls);
    }
    return boxed;
}

} // namespace
} // namespace arirang

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *) {
    if (vm == nullptr) return JNI_ERR;
    JNIEnv *env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK || env == nullptr) {
        return JNI_ERR;
    }
    jclass local_long = env->FindClass("java/lang/Long");
    if (local_long != nullptr) {
        arirang::g_long_class = static_cast<jclass>(env->NewGlobalRef(local_long));
        arirang::g_long_value_of =
            env->GetStaticMethodID(local_long, "valueOf", "(J)Ljava/lang/Long;");
        env->DeleteLocalRef(local_long);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            arirang::g_long_value_of = nullptr;
        }
    } else if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_asia_nana7mi_arirang_hook_nativebridge_NativeSystemBridge_nativeInstall(
    JNIEnv *env,
    jclass,
    jboolean is_system_server,
    jboolean jni_get_hooked,
    jboolean jni_get_long_hooked) {
    using namespace arirang;

    const uid_t uid = getuid();
    const bool want_system_server = (is_system_server == JNI_TRUE);
    if (want_system_server ? (uid != kSystemUid) : (uid != kPhoneUid)) {
        log_warn(std::string("system_hook: refusing unauthorized uid=") + std::to_string(uid) +
                 " is_system_server=" + (want_system_server ? "true" : "false"));
        return JNI_FALSE;
    }

    std::lock_guard<std::mutex> lock(g_install_mutex);
    if (g_installed) return JNI_TRUE;

    LoadedConfig loaded = load_config_from_disk();
    Config config;
    if (loaded.ok()) {
        log_config_summary(loaded);
        config = loaded.config;
    } else {
        log_warn(std::string("system_hook: submodule config unavailable (") +
                 config_error_name(loaded.error) + "); using compiled-in defaults");
    }

    const BuildSpoofResult build = spoof_build_fields(env, config);
    PropertySpooferResult property = install_system_property_spoofer(config, true);
    property.jni_get = (jni_get_hooked == JNI_TRUE);
    property.jni_get_long = (jni_get_long_hooked == JNI_TRUE);

    const char *producer = want_system_server ? "system_server" : "phone";
    if (want_system_server) {
        SensorSpooferResult sensor;
        if (config.sensor_config_enabled) {
            sensor = install_sensor_spoofer(env, config, true);
        } else {
            log_info("system_hook: sensor disabled by config, skipping");
        }
        const StatusReport report =
            build_status_report(loaded, config, build, property, &sensor);
        if (!publish_spool_status(report, producer)) {
            log_warn("system_hook: could not publish the system_server status report");
        }
        log_info("system_hook: installed system_server native hooks");
    } else {
        const StatusReport report =
            build_status_report(loaded, config, build, property, nullptr);
        if (!publish_spool_status(report, producer)) {
            log_warn("system_hook: could not publish the phone status report");
        }
        log_info("system_hook: installed phone process native hooks");
    }

    g_installed = true;
    return JNI_TRUE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_asia_nana7mi_arirang_hook_nativebridge_NativeSystemBridge_nativeLookupProperty(
    JNIEnv *env,
    jclass,
    jstring key) {
    using namespace arirang;
    if (env == nullptr || key == nullptr) return nullptr;

    const std::string key_utf8 = read_jstring(env, key);
    if (key_utf8.empty()) return nullptr;

    std::string replacement;
    if (!lookup_property_override(key_utf8.c_str(), &replacement)) return nullptr;

    jstring result = new_jstring_utf8(env, replacement);
    if (result == nullptr && env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    return result;
}

extern "C" JNIEXPORT jobject JNICALL
Java_asia_nana7mi_arirang_hook_nativebridge_NativeSystemBridge_nativeLookupLongProperty(
    JNIEnv *env,
    jclass,
    jstring key) {
    using namespace arirang;
    if (env == nullptr || key == nullptr) return nullptr;

    const std::string key_utf8 = read_jstring(env, key);
    if (key_utf8.empty()) return nullptr;

    int64_t replacement = 0;
    if (!lookup_long_property_override(key_utf8.c_str(), &replacement)) return nullptr;

    return box_long(env, replacement);
}

extern "C" JNIEXPORT void JNICALL
Java_asia_nana7mi_arirang_hook_nativebridge_NativeSystemBridge_nativeSetThreadBypass(
    JNIEnv *,
    jclass,
    jboolean bypass) {
    arirang::set_property_spoof_thread_bypass(bypass == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_asia_nana7mi_arirang_hook_nativebridge_NativeSystemBridge_nativeUpdateTelephonyProperties(
    JNIEnv *env,
    jclass,
    jboolean enabled,
    jstring country_iso,
    jstring operator_numeric,
    jstring alpha) {
    using namespace arirang;
    const uid_t uid = getuid();
    if (uid != kSystemUid && uid != kPhoneUid) return;

    std::lock_guard<std::mutex> lock(g_install_mutex);
    if (!g_installed) return;

    const auto current = current_runtime_config();
    if (current == nullptr) return;

    Config next = *current;
    if (enabled == JNI_TRUE) {
        const std::string iso = read_jstring(env, country_iso);
        const std::string numeric = read_jstring(env, operator_numeric);
        const std::string op_alpha = read_jstring(env, alpha);
        next.gsm_sim_operator_iso_country = iso;
        next.gsm_operator_iso_country = iso;
        next.gsm_sim_operator_numeric = numeric;
        next.gsm_operator_numeric = numeric;
        next.gsm_sim_operator_alpha = op_alpha;
        next.gsm_operator_alpha = op_alpha;
    } else {
        next.gsm_sim_operator_iso_country.clear();
        next.gsm_operator_iso_country.clear();
        next.gsm_sim_operator_numeric.clear();
        next.gsm_operator_numeric.clear();
        next.gsm_sim_operator_alpha.clear();
        next.gsm_operator_alpha.clear();
    }

    if (next.gsm_sim_operator_iso_country == current->gsm_sim_operator_iso_country &&
        next.gsm_operator_iso_country == current->gsm_operator_iso_country &&
        next.gsm_sim_operator_numeric == current->gsm_sim_operator_numeric &&
        next.gsm_operator_numeric == current->gsm_operator_numeric &&
        next.gsm_sim_operator_alpha == current->gsm_sim_operator_alpha &&
        next.gsm_operator_alpha == current->gsm_operator_alpha) {
        return;
    }
    runtime_config_store().publish(next);
}

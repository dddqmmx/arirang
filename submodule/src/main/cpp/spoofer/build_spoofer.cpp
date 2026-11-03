#include "build_spoofer.hpp"

#include "jni_utils.hpp"

namespace arirang {
namespace {

bool set_static_string_field(JNIEnv *env, jclass clazz, const char *field_name,
                             const std::string &value) {
    jfieldID field = env->GetStaticFieldID(clazz, field_name, "Ljava/lang/String;");
    if (field == nullptr) {
        env->ExceptionClear();
        return false;
    }
    jstring java_value = new_jstring_utf8(env, value);
    if (java_value == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return false;
    }
    env->SetStaticObjectField(clazz, field, java_value);
    const bool ok = !env->ExceptionCheck();
    if (!ok) env->ExceptionClear();
    env->DeleteLocalRef(java_value);
    return ok;
}

bool set_static_long_field(JNIEnv *env, jclass clazz, const char *field_name, jlong value) {
    jfieldID field = env->GetStaticFieldID(clazz, field_name, "J");
    if (field == nullptr) {
        env->ExceptionClear();
        return false;
    }
    env->SetStaticLongField(clazz, field, value);
    const bool ok = !env->ExceptionCheck();
    if (!ok) env->ExceptionClear();
    return ok;
}

} // namespace

BuildSpoofResult spoof_build_fields(JNIEnv *env, const Config &config) {
    BuildSpoofResult result;
    result.enabled = config.enabled && config.device_info_enabled;
    if (env == nullptr || !result.enabled) return result;

    jclass build = env->FindClass("android/os/Build");
    if (build == nullptr) {
        env->ExceptionClear();
        result.expected = 15;
        return result;
    }

    const bool serial_requested =
        config.unique_identifier_enabled && !config.serial.empty();
    result.expected = serial_requested ? 16 : 15;

    const bool applied[] = {
        set_static_string_field(env, build, "BRAND", config.build_brand),
        set_static_string_field(env, build, "MANUFACTURER", config.build_manufacturer),
        set_static_string_field(env, build, "MODEL", config.build_model),
        set_static_string_field(env, build, "DEVICE", config.build_device),
        set_static_string_field(env, build, "PRODUCT", config.build_product),
        set_static_string_field(env, build, "BOARD", config.build_board),
        set_static_string_field(env, build, "HARDWARE", config.build_hardware),
        set_static_string_field(env, build, "DISPLAY", config.build_display),
        set_static_string_field(env, build, "HOST", config.build_host),
        set_static_string_field(env, build, "ID", config.build_id),
        set_static_string_field(env, build, "TAGS", config.build_tags),
        set_static_string_field(env, build, "TYPE", config.build_type),
        set_static_string_field(env, build, "USER", config.build_user),
        set_static_string_field(env, build, "FINGERPRINT", config.build_fingerprint),
        set_static_long_field(env, build, "TIME", config.build_time),
    };
    for (bool ok : applied) {
        if (ok) ++result.applied;
    }
    if (serial_requested) {
        if (set_static_string_field(env, build, "SERIAL", config.serial)) ++result.applied;
    }
    env->DeleteLocalRef(build);
    return result;
}

} // namespace arirang

#pragma once

#include <jni.h>

#include <string>

namespace arirang {

// Converts a UTF-8 std::string into a new Java string.
//
// Returns nullptr (with no pending exception) for invalid UTF-8, oversized
// input, or an allocation failure, so callers can fall back to the original
// value instead of propagating a half-converted result. Java strings are UTF-16,
// so a non-BMP code point becomes a surrogate pair.
jstring new_jstring_utf8(JNIEnv *env, const std::string &value);

} // namespace arirang

#include "harness.hpp"
#include "utils/path_utils.hpp"

#include <string>

using namespace arirang;

ARIRANG_TEST(path_basename_returns_the_last_component) {
    EXPECT_EQ(std::string(path_basename("/vendor/lib64/libwvaidl.so")),
              std::string("libwvaidl.so"));
    EXPECT_EQ(std::string(path_basename("libwvaidl.so")), std::string("libwvaidl.so"));
    EXPECT_EQ(std::string(path_basename("/")), std::string(""));
    EXPECT_EQ(std::string(path_basename("")), std::string(""));
    EXPECT_EQ(std::string(path_basename(nullptr)), std::string(""));
}

ARIRANG_TEST(path_matches_accepts_full_paths_basenames_and_aliases) {
    // /proc/linker sometimes keeps only the basename, so both forms must match.
    EXPECT_TRUE(path_matches("/vendor/lib64/libwvaidl.so", "/vendor/lib64/libwvaidl.so"));
    EXPECT_TRUE(path_matches("/vendor/lib64/libwvaidl.so", "libwvaidl.so"));
    EXPECT_TRUE(path_matches("libwvaidl.so", "/vendor/lib64/libwvaidl.so"));

    // Apex-mounted libraries resolve to a different full path with the same
    // basename; callers rely on the basename fallback for exactly that case.
    EXPECT_TRUE(path_matches("/apex/com.android.media/lib64/libwvaidl.so",
                             "/vendor/lib64/libwvaidl.so"));
}

ARIRANG_TEST(path_matches_rejects_different_libraries) {
    EXPECT_FALSE(path_matches("/vendor/lib64/libwvhidl.so", "libwvaidl.so"));
    EXPECT_FALSE(path_matches("/vendor/lib64/libwvaidl.so", "libwvaidl.so.1"));
    EXPECT_FALSE(path_matches("", "libwvaidl.so"));
    EXPECT_FALSE(path_matches("/vendor/lib64/libwvaidl.so", ""));
    EXPECT_FALSE(path_matches(nullptr, "libwvaidl.so"));
    EXPECT_FALSE(path_matches("/vendor/lib64/libwvaidl.so", nullptr));
}

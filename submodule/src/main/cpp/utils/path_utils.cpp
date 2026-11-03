#include "path_utils.hpp"

#include <cstring>

namespace arirang {

const char *path_basename(const char *path) {
    if (path == nullptr) return "";
    const char *slash = std::strrchr(path, '/');
    return slash == nullptr ? path : slash + 1;
}

bool path_matches(const char *full, const char *needle) {
    if (full == nullptr || needle == nullptr) return false;
    if (std::strcmp(full, needle) == 0) return true;
    return std::strcmp(path_basename(full), path_basename(needle)) == 0;
}

} // namespace arirang

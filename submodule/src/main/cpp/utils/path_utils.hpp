#pragma once

namespace arirang {

// File-name component of `path`, or "" when `path` is null. Returns a pointer
// into `path` itself (no copy, no allocation).
const char *path_basename(const char *path);

// Matches a full path (e.g. "/vendor/lib64/libwvaidl.so") against a needle
// that may be either a full path or a bare basename.
//
// Callers usually hold the full vendor path, but /proc/linker sometimes keeps
// only the basename, so an exact compare is tried first and a basename compare
// second.
bool path_matches(const char *full, const char *needle);

} // namespace arirang

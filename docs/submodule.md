# Native Submodule (`arirang-submodule`)

`arirang-submodule` is an optional native companion extension for Arirang (with opt-in Zygisk support only when Per-App Time Zone is explicitly enabled).

---

## Architectural Purpose

While the core of Arirang is an LSPosed module that intercepts framework operations inside `system_server` and provider processes, certain platform behaviors either:
1. Are queried via native libc/Bionic or C++ Binder interfaces inside system providers (`SensorService`, `SystemProperties`, Widevine DRM HAL) outside the reach of Java reflection, or
2. (Opt-in only) Do not cross an IPC boundary at all (`persist.sys.timezone` shared-memory property reads inside ordinary apps).

`arirang-submodule` bridges these gaps while keeping ordinary app processes completely untouched by default.

---

## Core Design Principles

### 1. Zero Ordinary-App Contact by Default
Arirang strictly adheres to the rule: **do not touch ordinary third-party application processes by default**.
- The packaged module zip contains **no** `zygisk/arm64-v8a.so`.
- System-provider native hooks (`SensorService`, `Build` fields, libc `SystemProperties`, and `execve` `getprop`) are built into a standalone non-Zygisk library `lib/libarirang_system_hook.so`, staged by `post-fs-data.sh` to `/data/misc/arirang/libarirang_system_hook.so`, and loaded **exclusively** by Arirang's LSPosed module inside `system_server` (UID 1000) and `com.android.phone` (UID 1001).
- As a result, when **Per-App Time Zone** is off (the default), Zygisk never loads any Arirang `.so` into ordinary apps — no `onLoad`, no `preAppSpecialize`, and no `DLCLOSE`.

### 2. Provider-Side Interception Over Client-Side Hooking
Whenever possible, interception is performed at the service provider:
- Telephony hooks live inside `com.android.phone` (which legitimately hosts telephony state).
- Sensor hooks live inside `system_server`'s `libsensor` / `SensorService`.
- Widevine DRM hooks live inside the vendor Widevine HAL (`libarirang_drm_hook.so`).
- Build and system property overrides are managed through `resetprop` and system-provider native hooks.

### 3. Opt-In Anonymous Copy-on-Write (CoW) for Per-App Time Zone
For in-process platform properties like `persist.sys.timezone` (which Android maps directly from `/dev/__properties__` without any system-service IPC):
- The timezone-only Zygisk library is shipped dormant at `lib/libarirang_zygisk_tz.so`.
- Only when the user enables **Per-App Time Zone** in **Advanced Settings** and reboots does `post-fs-data.sh` stage it into `$MODDIR/zygisk/arm64-v8a.so`. Turning the switch off and rebooting removes `$MODDIR/zygisk/arm64-v8a.so` again.
- **Boot-order note**: `ReZygisk` / `ZygiskNext` and Arirang execute their `post-fs-data.sh` scripts in an unspecified order. If the Zygisk daemon scans `$MODDIR/zygisk/` before Arirang's `post-fs-data.sh` stages or removes `arm64-v8a.so`, toggling **Per-App Time Zone** takes effect after one additional reboot.
- When enabled, instead of installing inline hooks or PLT trampolines in libc, the library replaces the property VMA with a private anonymous mapping (`MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED`) at the exact same virtual address, patches `prop_info` in-place, re-protects the page to `PROT_READ`, clears Java/ICU caches, and immediately requests `DLCLOSE_MODULE_LIBRARY`.
- This ensures all standard Bionic readers (`__system_property_get`, `__system_property_find`, `read_callback`) and libcore suppliers read the spoofed value while global shared memory remains untouched.

---

## Source Layout

The native sources are organised by *what a piece of code knows*, not by which
process it runs in. Each directory has a single responsibility, and the pure
parts are the ones with tests.

| Directory | Responsibility | Tested on host |
|---|---|---|
| `config/` | The config.json model, its parser, the companion wire protocol and response authorization | yes (`config_parser`, `companion_*`) |
| `core/` | Zygisk lifecycle glue: which kind of process this is, and the per-process config snapshot | yes (`process_role`) |
| `spoofer/` | The spoofing rules (`*_policy.*`) and the Android mechanisms that apply them (`*_spoofer`, `*_prop_cow`, `*_vtable_patch`) | yes (`property_policy`, `sensor_policy`, `timezone_policy`) |
| `hook/` | AArch64 instruction encoding (`aarch64`) plus the inline/vtable/symbol hooks built on it | yes (`aarch64`) |
| `utils/` | File, socket, maps, path and logging primitives shared by all of the above | yes (`io_utils`, `path_utils`, `proc_maps`, `hex_codec`) |
| `status/` | The runtime-status document: its pure vocabulary, aggregation policy and bounded serializer (`status_document`, `status_policy`), plus the atomic writer | yes (`status_document`, `status_policy`) |
| `drm/` | The separate `libarirang_drm_hook.so` injected into the Widevine HAL | no (needs a live HAL) |

### Policy vs. mechanism

Every user-visible rule -- which property maps to which build field, which
sensor a blacklist rule hides, which zone a package sees, how much rounding a
precision level means -- lives in a `*_policy` module. Those modules take plain
data (`Config`, `SensorView`) and return plain data. They never call JNI, never
read `/proc`, and never install a hook.

The mechanism files (`system_property_spoofer.cpp`, `sensor_rules.cpp`,
`timezone_prop_cow.cpp`, ...) do exactly two things: read the live Android
objects into that plain form, hand them to the policy, and write the result
back. This is why the rules can be unit-tested on any machine, and why a rule
change does not require a device to verify.

### Companion authorization

The companion socket is reachable by any process that can connect to it, and
the config it serves contains device identity values. Responses are therefore
tiered by peer uid (`config/companion_response.hpp`):

- root, `system_server`, `com.android.phone` and the module's own uid receive
  the config document unchanged;
- every other process receives a re-serialized, timezone-only view, derived
  from the parsed model rather than from the raw JSON, so identity fields are
  structurally unrepresentable in it.

A document the parser rejects is never forwarded to an untrusted peer: the
response is a zero-length frame, which the client reads as "no config" and
falls back to compiled-in defaults.

## Runtime status

Each layer reports what it actually installed — "working", "degraded", "failed",
"off" or "unknown" per feature — instead of relying on `config.json` existing as
a health signal.

- **Document.** One schema-versioned JSON object per producer, listing
  `(feature, component, state, detail)` entries and the `config.json` version the
  process loaded. No identity values, ever.
- **Where it goes.** The manager app's own process and root write
  `files/<dir>/status/` directly. `system_server` and `com.android.phone` cannot
  — the app's data directory is owned by the app and its SELinux level is not
  dominated by theirs — so they (and the DRM hook) publish into a root-owned
  tmpfs spool, `/dev/.arirang-status/<producer>/`, which the root relay in
  `service.sh` drains, and which the Xposed module in the same process forwards
  over the Binder connection it already holds. Xposed hooks in those two
  processes report directly via `IArirangService.reportRuntimeStatus`.
- **Freshness.** `boot` decides it: a document from another boot is discarded
  rather than treated as current.
- **Failure.** Every write is best-effort and silent. A layer that cannot report
  shows "unknown", which is never rendered as "working".

Nothing in the manager app reads these documents today: the status page that
rendered them was removed, and the reports stay on disk for whichever consumer
comes next. The full rationale, the SELinux rules and the channel table are in
[`submodule/doc/status_design.md`](../submodule/doc/status_design.md).

## Tests

The native rules are covered by a host-side suite that needs only a C++17
compiler and CMake -- no NDK, no device:

```bash
./gradlew :submodule:hostTests                       # build + run everything
./gradlew :submodule:hostTests -Parirang.testFilter=sensor_   # filter by name
```

`submodule/tests/CMakeLists.txt` lists the pure translation units explicitly.
If one of them ever starts depending on JNI or bionic headers, the host build
fails at that point instead of silently testing a stale copy.

`submodule/tests/harness.hpp` is a small self-contained assertion framework
(`ARIRANG_TEST`, `EXPECT_EQ`, `ASSERT_TRUE`, ...) rather than GoogleTest, so
the suite runs on a bare CI image. `:submodule:check` depends on `hostTests`,
and the release workflow runs it before packaging.

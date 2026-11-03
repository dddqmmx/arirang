# Native Submodule (`arirang-submodule`)

`arirang-submodule` is an optional Zygisk native companion extension for Arirang.

---

## Architectural Purpose

While the core of Arirang is an LSPosed module that intercepts framework operations inside `system_server` and provider processes, certain platform behaviors either:
1. Do not cross an IPC boundary (they resolve purely in-process inside the calling application), or
2. Are queried via native libc/Bionic interfaces before Java code runs or outside the reach of Java reflection.

`arirang-submodule` acts as the native layer bridging these gaps without violating Arirang's core philosophy.

---

## Core Design Principles

### 1. Minimal In-App Residency
Arirang strictly adheres to the rule: **do not keep resident code or ongoing hooks inside arbitrary third-party applications**.
- Ordinary applications only experience Zygisk execution during process birth (`postAppSpecialize`).
- Once necessary process-local state setup is completed, Zygisk calls `api->setOption(DLCLOSE_MODULE_LIBRARY)`.
- After specialize returns, `/proc/<pid>/maps` contains no Arirang `.so`, executable trampolines, or hooking framework artifacts.

### 2. Provider-Side Interception Over Client-Side Hooking
Whenever possible, interception is performed at the service provider:
- Telephony hooks live inside `com.android.phone` (which legitimately hosts telephony state).
- Sensor hooks live inside `system_server`'s `libsensor` / `SensorService`.
- Build and system property overrides are managed through `resetprop` or system-server hooks.

### 3. Anonymous Copy-on-Write (CoW) Memory Virtualization
For in-process platform properties like `persist.sys.timezone`:
- Android maps SELinux property context nodes (`/dev/__properties__/u:object_r:...`) with `MAP_SHARED, PROT_READ` across all processes.
- Instead of installing inline hooks or PLT trampolines in libc (which are easily detected via memory checksums or `/proc/self/mem` checks), `arirang-submodule` replaces the property VMA with a private anonymous mapping (`MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED`) at the exact same virtual address.
- It patches the `prop_info` structure's `value` and atomic `serial` top-byte length field in-place, then re-protects the page to `PROT_READ`.
- This ensures all standard Bionic readers (`__system_property_get`, `__system_property_find`, `read_callback`) and libcore suppliers seamlessly read the spoofed value while global shared memory remains untouched.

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

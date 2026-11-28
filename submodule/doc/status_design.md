# Runtime status: how the layers report what they installed

Arirang installs hooks in three places that cannot see each other: Xposed hooks
in `system_server` and `com.android.phone`, the Zygisk native module, and the
root-side shell (resetprop and the DRM injection). Until now each of them could
fail, degrade, or skip an install and the only trace was a log line — plus a
mirror file the app cannot read.

This layer gives every producer a way to say what it actually installed, and
gives a single directory to read it from. It also closes the loop on the config: a
document records which `config.json` the process loaded, so "did the native
layer read what I just saved" finally has an answer.

The manager reads these documents in the feature diagnostics screen, opened by
tapping the home status card. Hook installation evidence and an ordinary-app
selfcheck observation are shown independently. See [the client design](../../docs/runtime-diagnostics.md)
for the Activity result protocol and client-side comparison policy.

## The constraint that shapes everything

**`system_server` (uid 1000) and `com.android.phone` (uid 1001) cannot write the
manager app's private directory.** Two independent reasons:

- **DAC.** `/data/user_de/0/<app>` and its `files/` are `0771` owned by the app.
  A non-owner cannot create a file inside, nor open an app-owned `0600` file.
- **SELinux MLS.** App data carries a category level (`s0:c512,c768` on a
  multiuser device). `mlsconstrain` requires `l1 eq l2` for `file write` and
  `l1 dom l2` for `create`, with no exemption for `system_server` or `radio`. A
  process at `s0` does not dominate `s0:c…`, so adding
  `allow system_server app_data_file:file write` would *not* unlock the write.

Only two things can write the app's directory: the app itself, and root (the
`su` domain is `mlstrustedsubject`, which bypasses both checks). That is why
`utils/logging.cpp`'s `config.json.log` mirror is a poor signal — and why this
design does not repeat its shape for the privileged producers.

## Producers and channels

| Producer | Process | Writes to | Delivered by |
|---|---|---|---|
| `app` (native) | manager app | `files/<dir>/status/native-app.json` | direct: it *is* the app |
| `system_server` (native) | system_server | `/dev/.arirang-status/system_server/status.json` | spool → Xposed forward, and root relay |
| `phone` (native) | com.android.phone | `/dev/.arirang-status/phone/status.json` | same |
| `drm` (native .so) | Widevine HAL | `/dev/.arirang-status/drm/status.json` | root relay (service.sh worker) |
| `boot` (shell) | post-fs-data | `status/shell-boot.json` **and** `spool/boot/` | direct, `chown <app uid>` |
| `service` (shell) | service.sh worker | `status/shell-service.json` **and** `spool/service/` | direct |
| `app` (Xposed) | manager app | `status/xposed-app.json` | direct |
| `system_server` / `phone` (Xposed) | those processes | `status/xposed-<producer>.json` | `IArirangService.reportRuntimeStatus` over the Binder they already hold |

The spool is **root-owned tmpfs with one subdirectory per producer**, so each
writer needs write access to its own directory only and the relay reads them all.
It is a *sibling* of `/dev/.arirang`, never a child: nothing that can write the
spool can reach the verified `widevine_id`.

### Why not just give `system_server` write access

Because it does not work (MLS, above) and because widening `app_data_file` is
where OEM policy neverallows actually bite. The spool uses a type this module
defines (`arirang_status_file`), which no AOSP rule references.

### Why not the companion socket

`connectCompanion()` is only valid inside a `*Specialize` callback — holding the
`Api*` past it crashes the host (`core/runtime_config.hpp`). `system_server`'s
hooks are installed in the **post** phase, so the companion is structurally
unable to carry their results.

## The document

One JSON object per producer, schema-versioned:

```json
{
  "schema": 1,
  "layer": "native",
  "producer": "system_server",
  "boot": { "id": "b6f1c0a4-…", "source": "boot_id" },
  "process": { "pid": 1234, "uid": 1000, "name": "system_server", "role": "system_server" },
  "moduleVersion": "0.5.0-experimental",
  "generatedAt": 1761800000123,
  "config": { "source": "disk:de", "error": "none", "documentVersion": 1761799999000,
              "sections": { "deviceInfo": 1761799998000, "sim": 4 } },
  "components": [
    { "feature": "core", "component": "config_load", "state": "ok", "detail": "disk:de" },
    { "feature": "device_info", "component": "build_fields", "state": "ok", "detail": "15/15" },
    { "feature": "device_info", "component": "property_reads", "state": "degraded", "detail": "installed=5/6" }
  ]
}
```

Rules that both implementations hold to:

- **`state`** ∈ `ok | degraded | failed | skipped | unknown`, ordered
  `failed < degraded < skipped < unknown < ok`. Rolling a feature up is `min`
  over that order. The UI puts missing/unknown evidence ahead of skipped evidence,
  so an absent companion layer cannot be hidden by a skip. A component that was never attempted is `skipped`, never
  `ok`.
- **`(feature, component)` must be on the allowlist** (`status_policy.cpp`,
  mirrored by `StatusComponents` in the app). An unknown pair is dropped by the
  reader, so a typo in a producer cannot invent a row.
- **No identity values.** `detail` carries counts and booleans only; there is no
  field for `androidId`, `gaid`, `widevineDrmId`, `serial` or an IMEI, and a
  host test asserts the serializer cannot emit those key names.
- **Bounded**: 64 components, 200-byte details, 16 KiB per document. A document
  that would exceed the ceiling is trimmed, not refused — a status document that
  never lands is a status layer that silently lies.
- **A newer `schema` claims nothing**: the document still parses (its config
  block is useful), but every component reads `unknown`.

## Freshness

`boot` is the freshness key. A document describes one process start; a different
boot means it is not evidence about the device now.

`/proc/sys/kernel/random/boot_id` is preferred, but some OEM policies deny it to
`untrusted_app`, so every side also implements the same fallback:
`clock-<floor((wall_ms - elapsed_ms) / 60000)>`, with `boot.source` recorded so a
reader never compares two different derivations.

`config.documentVersion` is `config.json`'s own `version` field as the producer
read it. Comparing it with what the app last wrote answers "is this process still
serving the snapshot from before my last save".

## Report scope in v1

Only the processes that already hold a Binder connection report: `system_server`,
`com.android.phone`, and the manager app itself. `com.google.android.gms`,
`com.android.wifi` and `com.android.bluetooth` are injected but never bind today,
and adding a bind would mean starting the manager service from GMS or Bluetooth —
a real behaviour change with wakeups and background restrictions. Their
components are simply absent from the record.

Reporting uses only the connections the host already holds. Reports are queued
after dispatch, replayed on an existing Binder connection/reconnection, and
persisted separately by layer and producer. No status-page preference, config
rewrite, new bind, or work in a business hook callback is required. GMS, Wi-Fi,
and Bluetooth processes without existing IPC remain missing evidence.

Selfcheck is separate from this passive reporting: it is launched only by the
user pressing the diagnostics screen button, using Android Activity results.

## Failure behaviour

Every write is best-effort. A failed status write logs one warning and changes
nothing else — a hooked process must behave identically whether or not its status
file landed.

#!/system/bin/sh
# Arirang submodule - post-fs-data entry point.
# Runs in root mount namespace once /data is up, before zygote.
# All substantive work is delegated to focused library modules.
# Nothing in this script touches any third-party application process.

set -u
umask 077
PATH=/system/bin:/system/xbin:/vendor/bin
export PATH

SCRIPT_DIR="${0%/*}"
[ "$SCRIPT_DIR" != "$0" ] || SCRIPT_DIR="."
MODDIR=$(CDPATH= cd "$SCRIPT_DIR" 2>/dev/null && pwd -P) || {
    log -p e -t arirang_post_fs_data "cannot resolve module directory"
    exit 1
}

# Source library modules (order matters: common.sh goes first).
. "$MODDIR/lib/common.sh"
. "$MODDIR/lib/status.sh"
. "$MODDIR/lib/system_hook.sh"
. "$MODDIR/lib/staging.sh"
. "$MODDIR/lib/vendor_bind.sh"
. "$MODDIR/lib/widevine.sh"
. "$MODDIR/lib/resetprop.sh"

# The status spool has to exist before zygote forks, both so the privileged
# native producers can write into their own subdirectory and so the directory
# propagates into every process's mount namespace. A failure here only costs
# status reporting, so it must not abort the boot.
arirang_status_prepare_spool || :
arirang_status_begin || :

if ! arirang_common_init; then
    arirang_log e "arirang_post_fs_data" "runtime initialization failed"
    arirang_system_hook_cleanup || :
    arirang_zygisk_timezone_sync || :
    arirang_status_add core config_load failed "injector-invalid"
    arirang_status_publish boot shell-boot.json none no_source || :
    exit 1
fi

# The config is what every later phase depends on, so its resolution is the
# first thing the status document reports.
if [ -n "$ARIRANG_CONFIG_PATH" ]; then
    arirang_status_add core config_load ok "resolved"
else
    arirang_status_add core config_load degraded "not-found"
fi

# ----- phase 0: stage system-only native hook & sync optional Zygisk TZ ----
# Run before zygote starts so libarirang_system_hook.so is available to
# system_server / com.android.phone and $MODDIR/zygisk/arm64-v8a.so is only
# present when perAppTimeZoneEnabled is explicitly true.
SYSTEM_HOOK_STAGED=true
if ! arirang_system_hook_stage; then
    SYSTEM_HOOK_STAGED=false
    arirang_log e "arirang_post_fs_data" "system native hook staging failed"
fi
if ! arirang_zygisk_timezone_sync; then
    arirang_log e "arirang_post_fs_data" "optional Zygisk timezone sync failed"
fi

# ----- phase 1: stage hook .so into tmpfs ---------------------------------
if ! arirang_staging_setup; then
    arirang_log e "arirang_post_fs_data" "staging failed; exiting"
    arirang_status_add core runtime_config failed "staging"
    arirang_status_publish boot shell-boot.json disk none || :
    exit 1
fi
if [ "$SYSTEM_HOOK_STAGED" = true ]; then
    arirang_status_add core runtime_config ok "staged"
else
    arirang_status_add core runtime_config degraded "system-hook-stage"
fi

# ----- phase 2: bind-mount hook into a vendor-linker-visible path ----------
if arirang_vendor_bind; then
    arirang_status_add unique_identifier drm_stage ok "vendor-bind"
else
    arirang_log e "arirang_post_fs_data" "vendor bind phase failed"
    arirang_status_add unique_identifier drm_stage degraded "vendor-bind"
fi

# ----- phase 3: extract widevineDrmId for the DRM hook daemon --------------
if arirang_widevine_extract; then
    arirang_status_add unique_identifier drm_stage ok "widevine-id"
else
    arirang_log e "arirang_post_fs_data" "widevine staging phase failed"
    arirang_status_add unique_identifier drm_stage failed "widevine-id"
fi

# ----- phase 4: apply system property spoofing -----------------------------
if [ -n "$ARIRANG_CONFIG_PATH" ]; then
    if ! arirang_resetprop_apply; then
        arirang_log e "arirang_post_fs_data" "resetprop phase failed"
    fi
else
    arirang_status_add device_info property_reads skipped "no-config"
fi

arirang_status_publish boot shell-boot.json disk none || :
exit 0

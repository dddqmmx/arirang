# Arirang - staging for system-only native hook and opt-in Zygisk timezone library.
#
# System-provider native hooks (SensorService, Build fields, libc SystemProperties,
# execve getprop) are staged under /data/misc/arirang and loaded exclusively inside
# system_server (UID 1000) and com.android.phone (UID 1001) by NativeSystemBridge.
#
# The optional Zygisk library (lib/libarirang_zygisk_tz.so) is ONLY staged into
# $MODDIR/zygisk/arm64-v8a.so when `perAppTimeZoneEnabled` is explicitly `true` in
# config.json. By default (false or absent), any existing $MODDIR/zygisk/arm64-v8a.so
# is removed before zygote starts so Zygisk never loads any Arirang library into
# ordinary application processes.

ARIRANG_SYS_HOOK_DIR="/data/misc/arirang"

arirang_system_hook_prepare_dir() {
    local parent_dir="${ARIRANG_SYS_HOOK_DIR%/*}"
    if [ -z "$parent_dir" ] || [ ! -d "$parent_dir" ] || [ -L "$parent_dir" ]; then
        arirang_log e "arirang_post_fs_data" "unsafe parent for system hook dir: $ARIRANG_SYS_HOOK_DIR"
        return 1
    fi
    if [ -L "$ARIRANG_SYS_HOOK_DIR" ] ||
        { [ -e "$ARIRANG_SYS_HOOK_DIR" ] && [ ! -d "$ARIRANG_SYS_HOOK_DIR" ]; }; then
        arirang_log e "arirang_post_fs_data" "unsafe system hook dir: $ARIRANG_SYS_HOOK_DIR"
        return 1
    fi
    if [ ! -d "$ARIRANG_SYS_HOOK_DIR" ]; then
        mkdir "$ARIRANG_SYS_HOOK_DIR" || return 1
    fi
    chown 0:0 "$ARIRANG_SYS_HOOK_DIR" 2>/dev/null || return 1
    chmod 0755 "$ARIRANG_SYS_HOOK_DIR" || return 1
    chcon u:object_r:arirang_sys_hook_file:s0 "$ARIRANG_SYS_HOOK_DIR" 2>/dev/null || {
        arirang_log e "arirang_post_fs_data" "failed to label system hook directory"
        return 1
    }
    arirang_is_root_dir_with_mode "$ARIRANG_SYS_HOOK_DIR" 755 &&
        arirang_has_sys_hook_context "$ARIRANG_SYS_HOOK_DIR"
}

arirang_system_hook_cleanup() {
    local parent_dir="${ARIRANG_SYS_HOOK_DIR%/*}"
    [ -n "$parent_dir" ] && [ -d "$parent_dir" ] && [ ! -L "$parent_dir" ] || return 0
    if [ -L "$ARIRANG_SYS_HOOK_DIR" ]; then
        rm -f "$ARIRANG_SYS_HOOK_DIR" 2>/dev/null || :
        return 0
    fi
    if [ -d "$ARIRANG_SYS_HOOK_DIR" ]; then
        rm -f \
            "$ARIRANG_SYS_HOOK_DIR/libarirang_system_hook.so" \
            "$ARIRANG_SYS_HOOK_DIR/config.json" \
            "$ARIRANG_SYS_HOOK_DIR"/.libarirang_system_hook.so.* \
            "$ARIRANG_SYS_HOOK_DIR"/.config.json.* 2>/dev/null || :
        rmdir "$ARIRANG_SYS_HOOK_DIR" 2>/dev/null || :
    fi
    return 0
}

arirang_system_hook_sync_config() {
    local dst_cfg="$ARIRANG_SYS_HOOK_DIR/config.json"
    local tmp_cfg="$ARIRANG_SYS_HOOK_DIR/.config.json.$$"

    arirang_system_hook_prepare_dir || return 1

    # Stage a read-only copy of config.json for com.android.phone (radio domain
    # cannot cross app_data_file SELinux MLS boundaries) and as a system_server
    # fallback. Keep code (arirang_sys_hook_file) separate from data
    # (arirang_sys_data_file, no execute/map).
    if [ -n "${ARIRANG_CONFIG_PATH:-}" ] &&
        [ -f "$ARIRANG_CONFIG_PATH" ] &&
        [ ! -L "$ARIRANG_CONFIG_PATH" ]; then
        rm -f "$tmp_cfg" || return 1
        if ! cp "$ARIRANG_CONFIG_PATH" "$tmp_cfg"; then
            rm -f "$tmp_cfg"
            arirang_log w "arirang_post_fs_data" "failed to stage system hook config"
            return 1
        fi
        if ! chown 0:0 "$tmp_cfg" 2>/dev/null ||
            ! chmod 0644 "$tmp_cfg" ||
            ! chcon u:object_r:arirang_sys_data_file:s0 "$tmp_cfg" 2>/dev/null; then
            rm -f "$tmp_cfg"
            arirang_log w "arirang_post_fs_data" "failed to secure staged system hook config"
            return 1
        fi
        if ! mv -f "$tmp_cfg" "$dst_cfg"; then
            rm -f "$tmp_cfg"
            return 1
        fi
        if ! arirang_is_root_file_with_mode "$dst_cfg" 644 ||
            ! arirang_has_sys_data_context "$dst_cfg"; then
            rm -f "$dst_cfg"
            return 1
        fi
    else
        rm -f "$dst_cfg" 2>/dev/null || :
    fi
    return 0
}

arirang_system_hook_stage() {
    local src_lib="$MODDIR/lib/libarirang_system_hook.so"
    local dst_lib="$ARIRANG_SYS_HOOK_DIR/libarirang_system_hook.so"
    local tmp_lib="$ARIRANG_SYS_HOOK_DIR/.libarirang_system_hook.so.$$"

    arirang_system_hook_prepare_dir || return 1

    if ! arirang_is_root_regular_file "$src_lib"; then
        arirang_log e "arirang_post_fs_data" "system hook library failed ownership or file checks"
        return 1
    fi

    rm -f "$tmp_lib" || return 1
    if ! cp "$src_lib" "$tmp_lib"; then
        arirang_log e "arirang_post_fs_data" "failed to stage system hook library"
        return 1
    fi
    if ! chown 0:0 "$tmp_lib" 2>/dev/null ||
        ! chmod 0644 "$tmp_lib" ||
        ! chcon u:object_r:arirang_sys_hook_file:s0 "$tmp_lib" 2>/dev/null; then
        rm -f "$tmp_lib"
        arirang_log e "arirang_post_fs_data" "failed to secure staged system hook library"
        return 1
    fi
    if ! mv -f "$tmp_lib" "$dst_lib"; then
        rm -f "$tmp_lib"
        return 1
    fi
    if ! arirang_is_root_file_with_mode "$dst_lib" 644 ||
        ! arirang_has_sys_hook_context "$dst_lib"; then
        rm -f "$dst_lib"
        return 1
    fi

    arirang_system_hook_sync_config
}

arirang_zygisk_timezone_sync() {
    local enabled="false"
    local val=""
    local src_so="$MODDIR/lib/libarirang_zygisk_tz.so"
    local zygisk_dir="$MODDIR/zygisk"
    local dst_so="$zygisk_dir/arm64-v8a.so"
    local tmp_so="$zygisk_dir/.arm64-v8a.so.$$"

    if [ -n "${ARIRANG_CONFIG_PATH:-}" ]; then
        val=$(get_safe_config_val "perAppTimeZoneEnabled" 5 2>/dev/null) || val=""
        if [ "$val" = "true" ]; then
            enabled="true"
        fi
    fi

    if [ "$enabled" != "true" ]; then
        if [ -e "$dst_so" ] || [ -L "$dst_so" ]; then
            rm -f "$dst_so" 2>/dev/null || return 1
        fi
        if [ -d "$zygisk_dir" ] && [ ! -L "$zygisk_dir" ]; then
            rmdir "$zygisk_dir" 2>/dev/null || :
        fi
        arirang_log i "arirang_post_fs_data" "per-app time zone disabled; Zygisk library inactive"
        return 0
    fi

    if ! arirang_is_root_regular_file "$src_so"; then
        arirang_log e "arirang_post_fs_data" "optional Zygisk timezone library failed file checks"
        return 1
    fi
    if [ -L "$zygisk_dir" ] || { [ -e "$zygisk_dir" ] && [ ! -d "$zygisk_dir" ]; }; then
        arirang_log e "arirang_post_fs_data" "unsafe zygisk directory: $zygisk_dir"
        return 1
    fi
    if [ ! -d "$zygisk_dir" ]; then
        mkdir "$zygisk_dir" || return 1
    fi
    chown 0:0 "$zygisk_dir" 2>/dev/null || return 1
    chmod 0755 "$zygisk_dir" || return 1

    rm -f "$tmp_so" || return 1
    if ! cp "$src_so" "$tmp_so"; then
        arirang_log e "arirang_post_fs_data" "failed to stage optional Zygisk timezone library"
        return 1
    fi
    if ! chown 0:0 "$tmp_so" 2>/dev/null || ! chmod 0644 "$tmp_so"; then
        rm -f "$tmp_so"
        return 1
    fi
    if ! mv -f "$tmp_so" "$dst_so"; then
        rm -f "$tmp_so"
        return 1
    fi
    if ! arirang_is_root_file_with_mode "$dst_so" 644; then
        rm -f "$dst_so"
        return 1
    fi

    arirang_log i "arirang_post_fs_data" "per-app time zone enabled; Zygisk library staged"
    return 0
}

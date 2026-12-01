#!/system/bin/sh
# Arirang submodule - uninstall cleanup.
# Removes persistent /data/misc/arirang staging artifacts so NativeSystemBridge
# never loads a stale library or config snapshot after module removal.

set -u
umask 077
PATH=/system/bin:/system/xbin:/vendor/bin
export PATH

ARIRANG_SYS_HOOK_DIR="/data/misc/arirang"
parent_dir="${ARIRANG_SYS_HOOK_DIR%/*}"

if [ -d "$parent_dir" ] && [ ! -L "$parent_dir" ]; then
    if [ -L "$ARIRANG_SYS_HOOK_DIR" ]; then
        rm -f "$ARIRANG_SYS_HOOK_DIR" 2>/dev/null || :
    elif [ -d "$ARIRANG_SYS_HOOK_DIR" ]; then
        rm -f \
            "$ARIRANG_SYS_HOOK_DIR/libarirang_system_hook.so" \
            "$ARIRANG_SYS_HOOK_DIR/config.json" \
            "$ARIRANG_SYS_HOOK_DIR"/.libarirang_system_hook.so.* \
            "$ARIRANG_SYS_HOOK_DIR"/.config.json.* 2>/dev/null || :
        rmdir "$ARIRANG_SYS_HOOK_DIR" 2>/dev/null || :
    fi
fi
exit 0

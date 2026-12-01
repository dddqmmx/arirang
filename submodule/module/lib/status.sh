# Arirang - runtime-status reporting for the root-side producers.
#
# The shell is one of four status layers (native, xposed, shell, drm). It is the
# only producer that both writes the app's private directory and exists before
# zygote, so it is also the relay for the docs the privileged native producers
# and the DRM hook leave in the spool.
#
# Everything here is best-effort by contract: a status file that cannot be
# written must never change what the boot does. Callers therefore ignore the
# return value except where the value itself is the point.

ARIRANG_STATUS_PENDING=""

# Spool the privileged producers write into. Created here with one
# subdirectory per writer, so each of them needs write access to its own
# directory only (see sepolicy.rule); the relay reads them all.
ARIRANG_STATUS_SPOOL="/dev/.arirang-status"
# The producers that write into the spool. The shell scripts themselves publish
# under `boot` and `service`; those directories exist so the Xposed module in
# the same process can forward them, but the relay does not copy them back (the
# shell already writes the app directory directly).
ARIRANG_STATUS_SPOOL_PRODUCERS="system_server phone drm boot service"
ARIRANG_STATUS_RELAY_PRODUCERS="system_server phone drm"

# Resolves the app's status directory and its owner into ARIRANG_STATUS_APP_DIR
# and ARIRANG_STATUS_APP_UID. The directory sits beside config.json, so it
# inherits the same owner checks resolve_config_path already applies.
#
# Returns non-zero when the app directory is not reachable, which is a normal
# state on an unprovisioned device: every caller then just skips that copy.
ARIRANG_STATUS_APP_DIR=""
ARIRANG_STATUS_APP_UID=""

arirang_status_resolve_app_dir() {
    local config_path app_dir files_dir config_dir app_uid
    ARIRANG_STATUS_APP_DIR=""
    ARIRANG_STATUS_APP_UID=""
    if [ -z "${ARIRANG_CONFIG_PATH:-}" ] && command -v resolve_config_path >/dev/null 2>&1; then
        resolve_config_path || :
    fi
    config_path="${ARIRANG_CONFIG_PATH:-}"
    [ -n "$config_path" ] || return 1
    config_dir=${config_path%/*}
    [ "$config_dir" != "$config_path" ] || return 1
    app_dir=${config_dir%/*}
    files_dir=${app_dir%/*}
    app_uid=$(arirang_file_uid "$files_dir") || return 1
    case "$app_uid" in
        ''|*[!0-9]*) return 1 ;;
    esac
    [ "$app_uid" -ge 10000 ] || return 1
    ARIRANG_STATUS_APP_DIR="$config_dir/status"
    ARIRANG_STATUS_APP_UID="$app_uid"
    return 0
}

arirang_status_prepare_spool() {
    local producer dir
    local IFS="${ARIRANG_WORD_IFS:- 	
}"
    if [ -L "$ARIRANG_STATUS_SPOOL" ] ||
        { [ -e "$ARIRANG_STATUS_SPOOL" ] && [ ! -d "$ARIRANG_STATUS_SPOOL" ]; }; then
        arirang_log e "arirang_post_fs_data" "unsafe status spool path"
        return 1
    fi
    if [ ! -d "$ARIRANG_STATUS_SPOOL" ]; then
        mkdir "$ARIRANG_STATUS_SPOOL" || return 1
    fi
    chown 0:0 "$ARIRANG_STATUS_SPOOL" 2>/dev/null || :
    chmod 0755 "$ARIRANG_STATUS_SPOOL" || return 1
    chcon u:object_r:arirang_status_file:s0 "$ARIRANG_STATUS_SPOOL" 2>/dev/null || :

    # A subdirectory that cannot be prepared costs that one producer its status,
    # not the whole layer: a device whose mediadrm group differs should still
    # report what system_server and the shell managed to install.
    for producer in $ARIRANG_STATUS_SPOOL_PRODUCERS; do
        dir="$ARIRANG_STATUS_SPOOL/$producer"
        if [ -L "$dir" ] || { [ -e "$dir" ] && [ ! -d "$dir" ]; }; then
            arirang_log e "arirang_post_fs_data" "unsafe status spool subdirectory: $producer"
            continue
        fi
        if ! [ -d "$dir" ] && ! mkdir "$dir"; then
            arirang_log w "arirang_post_fs_data" "cannot create status spool dir: $producer"
            continue
        fi
        # Each directory is owned by the group its writer runs as, so DAC lets
        # that writer create its own file while nothing else can.
        case "$producer" in
            system_server) chown 0:1000 "$dir" 2>/dev/null || : ;;
            phone) chown 0:1001 "$dir" 2>/dev/null || : ;;
            drm) chown 0:mediadrm "$dir" 2>/dev/null || : ;;
            *) chown 0:0 "$dir" 2>/dev/null || : ;;
        esac
        chmod 0770 "$dir" 2>/dev/null || :
        chcon u:object_r:arirang_status_file:s0 "$dir" 2>/dev/null || :
    done
    return 0
}

# The client must be able to read AND atomically write its own Xposed documents.
# mkdir under the boot scripts' umask 077 otherwise leaves a root-owned 0700 dir.
arirang_status_prepare_app_dir() {
    arirang_status_resolve_app_dir || return 1
    [ ! -L "$ARIRANG_STATUS_APP_DIR" ] || return 1
    if [ ! -d "$ARIRANG_STATUS_APP_DIR" ]; then
        mkdir "$ARIRANG_STATUS_APP_DIR" 2>/dev/null || return 1
    fi
    chown "$ARIRANG_STATUS_APP_UID:$ARIRANG_STATUS_APP_UID" "$ARIRANG_STATUS_APP_DIR" || return 1
    chmod 0755 "$ARIRANG_STATUS_APP_DIR" || return 1
    restorecon "$ARIRANG_STATUS_APP_DIR" 2>/dev/null || :
    return 0
}

# --- document assembly -----------------------------------------------------

# Starts a document. Everything accumulated is dropped, so a producer that runs
# twice in one boot publishes only its latest view.
arirang_status_begin() {
    ARIRANG_STATUS_PENDING="$ARIRANG_STATUS_SPOOL/.pending.$$"
    : > "$ARIRANG_STATUS_PENDING"
}

arirang_status_state_is_known() {
    case "$1" in
        ok | degraded | failed | skipped | unknown) return 0 ;;
    esac
    return 1
}

arirang_status_identifier_is_safe() {
    local value="$1"
    [ -n "$value" ] && [ "${#value}" -le 64 ] || return 1
    case "$value" in
        *[!a-z0-9_]*) return 1 ;;
    esac
    return 0
}

# Escapes a detail string for JSON: rejects control characters outright (a
# multi-line value would break the one-line document), then escapes the two
# characters JSON requires, and caps the length. Values that fail the control
# check are dropped rather than rewritten -- the detail is diagnostics, never
# policy.
arirang_status_escape() {
    local value="$1"
    LC_ALL=C printf '%s' "$value" | grep -q '[[:cntrl:]]' && return 1
    [ "${#value}" -le 200 ] || return 1
    value=${value//\\/\\\\}
    value=${value//\"/\\\"}
    printf '%s' "$value"
}

# arirang_status_add <feature> <component> <state> [detail]
arirang_status_add() {
    local feature="$1" component="$2" state="$3" detail="${4:-}" escaped
    [ -n "$ARIRANG_STATUS_PENDING" ] || return 1
    arirang_status_identifier_is_safe "$feature" || return 1
    arirang_status_identifier_is_safe "$component" || return 1
    arirang_status_state_is_known "$state" || return 1
    if [ -n "$detail" ]; then
        escaped=$(arirang_status_escape "$detail") || return 1
    fi
    printf '%s\t%s\t%s\t%s\n' "$feature" "$component" "$state" "${escaped:-}" \
        >> "$ARIRANG_STATUS_PENDING"
}

# Which on-disk config the shell actually resolved, in the vocabulary the app
# reads. The shell only ever reads the file directly, so the answer is DE or CE.
arirang_status_disk_source() {
    case "${ARIRANG_CONFIG_PATH:-}" in
        /data/user_de/*) printf 'disk:de' ;;
        /data/user_de/0/*) printf 'disk:de' ;;
        /data/user/0/*) printf 'disk:ce' ;;
        '') printf 'none' ;;
        *) printf 'disk:de' ;;
    esac
}

arirang_status_read_boot_id() {
    local boot_id=""
    [ -r /proc/sys/kernel/random/boot_id ] &&
        boot_id=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null) || boot_id=""
    case "$boot_id" in
        ''|*[!A-Za-z0-9._-]*) boot_id="" ;;
    esac
    printf '%s' "$boot_id"
}

arirang_status_module_version() {
    local prop_file="${MODDIR:-}/module.prop" line version="" cr
    [ -n "${MODDIR:-}" ] && [ -f "$prop_file" ] && [ ! -L "$prop_file" ] || return 0
    cr=$(printf '\r')
    while IFS= read -r line || [ -n "$line" ]; do
        case "$line" in
            version=*)
                version=${line#version=}
                version=${version%"$cr"}
                break
                ;;
        esac
    done < "$prop_file"
    case "$version" in
        ''|*[!A-Za-z0-9._+-]*) return 0 ;;
    esac
    [ "${#version}" -le 64 ] || return 0
    printf '%s' "$version"
}

# Emits the document body (everything but the file name) into stdout.
arirang_status_render() {
    local layer="$1" producer="$2" source="$3" error="$4"
    local config_version section field value comma module_version
    local boot_id boot_source generated uptime_seconds boot_seconds count=0 feature component state detail

    boot_id=$(arirang_status_read_boot_id)
    module_version=$(arirang_status_module_version)
    generated=$(date +%s 2>/dev/null || printf '0')
    case "$generated" in
        ''|*[!0-9]*) generated=0 ;;
    esac
    boot_source=boot_id
    if [ -z "$boot_id" ]; then
        boot_source=clock
        read -r uptime_seconds _ < /proc/uptime 2>/dev/null || uptime_seconds="0"
        uptime_seconds=${uptime_seconds%%.*}
        case "$uptime_seconds" in ''|*[!0-9]*) uptime_seconds=0 ;; esac
        boot_seconds=$((generated - uptime_seconds))
        [ "$boot_seconds" -ge 0 ] || boot_seconds=0
        boot_id="clock-$((boot_seconds / 60))"
    fi
    case "$error" in
        ''|*[!a-z_]*) error="none" ;;
    esac
    case "$source" in
        disk:de | disk:ce | companion | defaults | none) ;;
        disk) source=$(arirang_status_disk_source) ;;
        *) source="none" ;;
    esac

    printf '{"schema":1,"layer":"%s","producer":"%s",' "$layer" "$producer"
    printf '"boot":{"id":"%s","source":"%s"},' "$boot_id" \
        "$boot_source"
    printf '"process":{"pid":%s,"uid":%s,"name":"shell","role":"%s"},' \
        "$$" "$(id -u 2>/dev/null || printf '0')" "$producer"
    [ -z "$module_version" ] || printf '"moduleVersion":"%s",' "$module_version"
    printf '"generatedAt":%s000,' "$generated"
    config_version=$(get_safe_config_val version 20 2>/dev/null) || config_version=0
    case "$config_version" in ''|*[!0-9]*) config_version=0 ;; esac
    printf '"config":{"source":"%s","error":"%s","documentVersion":%s,"sections":{' "$source" "$error" "$config_version"
    comma=""
    for section in global deviceInfo uniqueIdentifier sim wifi bluetooth location packageList sensor systemSetting; do
        field="${section}ConfigVersion"
        value=$(get_safe_config_val "$field" 20 2>/dev/null) || value=0
        case "$value" in ''|*[!0-9]*) value=0 ;; esac
        printf '%s"%s":%s' "$comma" "$section" "$value"
        comma=,
    done
    printf '}},"components":['


    if [ -f "$ARIRANG_STATUS_PENDING" ]; then
        while IFS='	' read -r feature component state detail; do
            [ -n "$feature" ] || continue
            [ "$count" -eq 0 ] || printf ','
            count=$((count + 1))
            printf '{"feature":"%s","component":"%s","state":"%s"' \
                "$feature" "$component" "$state"
            [ -z "$detail" ] || printf ',"detail":"%s"' "$detail"
            printf '}'
        done < "$ARIRANG_STATUS_PENDING"
    fi
    printf ']}\n'
}

# Writes the assembled document to <dir>/<file>, owned by <uid> when given.
arirang_status_place() {
    local dir="$1" file="$2" owner="$3" body="$4"
    local target="$dir/$file" temporary="$dir/.$file.$$"
    [ -d "$dir" ] && [ ! -L "$dir" ] || return 1
    printf '%s' "$body" > "$temporary" || {
        rm -f "$temporary"
        return 1
    }
    # The module scripts run with umask 077; the readers are the app (own uid),
    # system_server (uid 1000) and radio (uid 1001), so the file has to be
    # world-readable by mode. SELinux, not DAC, is what keeps it private.
    chmod 0644 "$temporary" || {
        rm -f "$temporary"
        return 1
    }
    if [ -n "$owner" ]; then
        chown "$owner" "$temporary" 2>/dev/null || :
        restorecon "$temporary" 2>/dev/null || :
    fi
    mv -f "$temporary" "$target" || {
        rm -f "$temporary"
        return 1
    }
    return 0
}

# Publishes the current accumulator as one producer's document.
#
# `file` is the destination file name inside the app's status directory. The
# spool copy is written too, so the Xposed module in the same process can
# forward it even when the app directory is not reachable from there.
arirang_status_publish() {
    local producer="$1" file="$2" source="${3:-disk}" error="${4:-none}"
    local body
    arirang_status_identifier_is_safe "$producer" || return 1
    [ -n "$ARIRANG_STATUS_PENDING" ] || return 1

    body=$(arirang_status_render "shell" "$producer" "$source" "$error" | tr -d '\n')

    arirang_status_place "$ARIRANG_STATUS_SPOOL/$producer" "status.json" "" "$body" ||
        arirang_log w "arirang_post_fs_data" "could not write the $producer spool status"

    if arirang_status_prepare_app_dir; then
        arirang_status_place "$ARIRANG_STATUS_APP_DIR" "$file" \
            "$ARIRANG_STATUS_APP_UID:$ARIRANG_STATUS_APP_UID" "$body" ||
            arirang_log w "arirang_post_fs_data" "could not write $file into the app directory"
    fi

    rm -f "$ARIRANG_STATUS_PENDING"
    ARIRANG_STATUS_PENDING=""
    return 0
}

# The app-side file name for a spool producer. The name carries the layer, so an
# operator can tell a native document from an Xposed one without parsing it, and
# it matches what the app's own sinks write.
arirang_status_app_file_for() {
    case "$1" in
        system_server) printf 'native-system_server.json' ;;
        phone) printf 'native-phone.json' ;;
        drm) printf 'drm-hook.json' ;;
        *) return 1 ;;
    esac
}

# Copies every spool document newer than its destination into the app's status
# directory, and hands the file to the app's uid. Called from service.sh's wait
# loop, which is the only long-lived root context in this module.
#
# Re-copying an unchanged document is harmless (the copy is atomic and the
# content identical), and it avoids depending on -nt, which not every Android
# shell implements the same way.
arirang_status_relay() {
    local producer spool_file target temporary
    local IFS="${ARIRANG_WORD_IFS:- 	
}"
    # Re-resolved rather than taken from the caller: the relay runs from the
    # service worker, which may see a different (post-unlock) path than
    # post-fs-data did.
    arirang_status_prepare_app_dir || return 0

    for producer in $ARIRANG_STATUS_RELAY_PRODUCERS; do
        spool_file="$ARIRANG_STATUS_SPOOL/$producer/status.json"
        target="$ARIRANG_STATUS_APP_DIR/$(arirang_status_app_file_for "$producer")" || continue
        temporary="$target.relay.$$"
        [ -f "$spool_file" ] && [ ! -L "$spool_file" ] || continue
        cp "$spool_file" "$temporary" 2>/dev/null || continue
        chown "$ARIRANG_STATUS_APP_UID:$ARIRANG_STATUS_APP_UID" "$temporary" 2>/dev/null || :
        chmod 0644 "$temporary" 2>/dev/null || :
        restorecon "$temporary" 2>/dev/null || :
        mv -f "$temporary" "$target" || rm -f "$temporary"
    done
    return 0
}

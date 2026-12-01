"""Host checks for the shell status path; privilege operations are explicitly stubbed."""
import json
import pathlib
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
COMMON = ROOT / 'module/lib/common.sh'
STATUS = ROOT / 'module/lib/status.sh'
RESETPROP = ROOT / 'module/lib/resetprop.sh'
SYSTEM_HOOK = ROOT / 'module/lib/system_hook.sh'


class ShellStatusTest(unittest.TestCase):
    def run_shell(self, script):
        with tempfile.TemporaryDirectory() as temporary:
            preamble = '''
source "$1"
source "$2"
arirang_file_uid() { printf '10001'; }
arirang_log() { :; }
chown() { printf '%s %s\\n' "$1" "$2" >> "$TASK_DIRECTORY/owners"; }
restorecon() { :; }
get_safe_config_val() { case "$1" in version) printf '123';; *ConfigVersion) printf '45';; esac; }
ARIRANG_CONFIG_PATH="$TASK_DIRECTORY/app/files/config-dir/config.json"
mkdir -p "${ARIRANG_CONFIG_PATH%/*}"
ARIRANG_STATUS_SPOOL="$TASK_DIRECTORY/spool"
mkdir -p "$ARIRANG_STATUS_SPOOL/boot" "$ARIRANG_STATUS_SPOOL/system_server"
'''
            return subprocess.run(['bash', '-eu', '-c', preamble + script, 'test', str(STATUS), str(RESETPROP)],
                                  env={'PATH': '/usr/bin:/bin', 'TASK_DIRECTORY': temporary},
                                  capture_output=True, text=True, check=True).stdout

    def test_root_umask_does_not_make_status_directory_unreadable(self):
        output = self.run_shell('''
umask 077
arirang_status_prepare_app_dir
stat -c '%a' "$ARIRANG_STATUS_APP_DIR"
cat "$TASK_DIRECTORY/owners"
''')
        self.assertEqual(output.splitlines()[0], '755')
        self.assertIn('10001:10001', output)

    def test_shell_document_roundtrip_versions_and_relay(self):
        output = self.run_shell('''
arirang_status_begin
arirang_status_add sim property_writes degraded 'resetprop=1/2'
arirang_status_publish boot shell-boot.json disk none
cat "$ARIRANG_STATUS_APP_DIR/shell-boot.json"
printf '\\n'
printf '{"schema":1,"layer":"native","producer":"system_server"}' > "$ARIRANG_STATUS_SPOOL/system_server/status.json"
arirang_status_relay
cat "$ARIRANG_STATUS_APP_DIR/native-system_server.json"
''')
        first, second = map(json.loads, output.splitlines())
        self.assertEqual(first['config']['documentVersion'], 123)
        self.assertEqual(first['config']['sections']['sim'], 45)
        self.assertEqual(first['components'][0]['state'], 'degraded')
        self.assertEqual(first['components'][0]['detail'], 'resetprop=1/2')
        self.assertTrue(first['boot']['id'])
        self.assertEqual(second['layer'], 'native')

    def test_partial_and_total_resetprop_failures_remain_distinct(self):
        output = self.run_shell('''
arirang_status_begin
partial() { ARIRANG_RESETPROP_ATTEMPTED=2; ARIRANG_RESETPROP_SUCCEEDED=1; return 1; }
failed() { ARIRANG_RESETPROP_ATTEMPTED=2; ARIRANG_RESETPROP_SUCCEEDED=0; return 1; }
arirang_resetprop_report_phase device_info property_reads partial || :
arirang_resetprop_report_phase sim property_writes failed || :
arirang_status_render shell boot disk none
''')
        components = json.loads(output)['components']
        self.assertEqual([row['state'] for row in components], ['degraded', 'failed'])
        self.assertEqual(components[0]['detail'], 'resetprop=1/2')

    def test_symlinked_app_status_directory_is_rejected(self):
        output = self.run_shell('''
mkdir "$TASK_DIRECTORY/other"
ln -s "$TASK_DIRECTORY/other" "${ARIRANG_CONFIG_PATH%/*}/status"
if arirang_status_prepare_app_dir; then exit 5; fi
printf 'rejected'
''')
        self.assertEqual(output, 'rejected')

    def test_relay_resolves_config_path_when_initially_empty(self):
        output = self.run_shell('''
RESOLVED_PATH="$ARIRANG_CONFIG_PATH"
ARIRANG_CONFIG_PATH=""
resolve_config_path() { ARIRANG_CONFIG_PATH="$RESOLVED_PATH"; return 0; }
mkdir -p "$ARIRANG_STATUS_SPOOL/drm"
printf '{"schema":1,"layer":"drm","producer":"drm"}' > "$ARIRANG_STATUS_SPOOL/drm/status.json"
arirang_status_relay
cat "$ARIRANG_STATUS_APP_DIR/drm-hook.json"
printf '\\n'
cat "$TASK_DIRECTORY/owners"
''')
        lines = output.splitlines()
        self.assertEqual(json.loads(lines[0])['layer'], 'drm')
        self.assertTrue(any(line.startswith('10001:10001 ') and 'drm-hook.json.relay.' in line for line in lines[1:]))

    def test_relay_succeeds_even_with_custom_caller_ifs(self):
        output = self.run_shell('''
mkdir -p "$ARIRANG_STATUS_SPOOL/phone" "$ARIRANG_STATUS_SPOOL/drm"
printf '{"schema":1,"layer":"native","producer":"system_server"}' > "$ARIRANG_STATUS_SPOOL/system_server/status.json"
printf '{"schema":1,"layer":"native","producer":"phone"}' > "$ARIRANG_STATUS_SPOOL/phone/status.json"
printf '{"schema":1,"layer":"drm","producer":"drm"}' > "$ARIRANG_STATUS_SPOOL/drm/status.json"
IFS=$(printf '\\036')
arirang_status_relay
ls "$ARIRANG_STATUS_APP_DIR" | sort
''')
        self.assertEqual(
            output.splitlines(),
            ['drm-hook.json', 'native-phone.json', 'native-system_server.json'],
        )

    def test_sepolicy_rule_has_no_backslash_line_continuations(self):
        sepolicy = (ROOT / 'module/sepolicy.rule').read_text(encoding='utf-8')
        for lineno, line in enumerate(sepolicy.splitlines(), start=1):
            stripped = line.strip()
            if not stripped or stripped.startswith('#'):
                continue
            self.assertFalse(
                stripped.endswith('\\'),
                f'sepolicy.rule:{lineno} uses backslash continuation unsupported by ksud',
            )

    def test_zygisk_timezone_sync_and_system_hook_stage(self):
        with tempfile.TemporaryDirectory() as temporary:
            script = '''
set -eu
MODDIR="$TASK_DIRECTORY/mod"
mkdir -p "$MODDIR/lib" "$TASK_DIRECTORY/misc" "$TASK_DIRECTORY/app"
printf 'sys-so' > "$MODDIR/lib/libarirang_system_hook.so"
printf 'tz-so' > "$MODDIR/lib/libarirang_zygisk_tz.so"
printf '{"perAppTimeZoneEnabled":false}' > "$TASK_DIRECTORY/app/config.json"
chmod 0644 "$MODDIR/lib/libarirang_system_hook.so" "$MODDIR/lib/libarirang_zygisk_tz.so" "$TASK_DIRECTORY/app/config.json"

source "$1"
source "$2"
ARIRANG_SYS_HOOK_DIR="$TASK_DIRECTORY/misc/arirang"
ARIRANG_CONFIG_PATH="$TASK_DIRECTORY/app/config.json"

arirang_log() { :; }
arirang_file_uid() { printf '0'; }
chown() { :; }
chcon() { printf '%s %s\\n' "$1" "$(stat -c '%i' "$2")" >> "$TASK_DIRECTORY/labels"; }
arirang_has_file_context() {
    grep -Fq "u:object_r:$2:s0 $(stat -c '%i' "$1")" "$TASK_DIRECTORY/labels" || return 1
}

# Stage system hook + config
arirang_system_hook_stage
[ -f "$ARIRANG_SYS_HOOK_DIR/libarirang_system_hook.so" ]
[ -f "$ARIRANG_SYS_HOOK_DIR/config.json" ]
[ "$(stat -c '%a' "$ARIRANG_SYS_HOOK_DIR")" = "755" ]
[ "$(stat -c '%a' "$ARIRANG_SYS_HOOK_DIR/libarirang_system_hook.so")" = "644" ]
[ "$(stat -c '%a' "$ARIRANG_SYS_HOOK_DIR/config.json")" = "644" ]

# Default OFF: even if a stale zygisk/arm64-v8a.so existed, sync must remove it
mkdir -p "$MODDIR/zygisk"
printf 'stale' > "$MODDIR/zygisk/arm64-v8a.so"
get_safe_config_val() { printf 'false'; }
arirang_zygisk_timezone_sync
[ ! -e "$MODDIR/zygisk/arm64-v8a.so" ]
[ ! -d "$MODDIR/zygisk" ]

# Opt-in ON: sync stages zygisk/arm64-v8a.so from lib/libarirang_zygisk_tz.so
get_safe_config_val() { printf 'true'; }
arirang_zygisk_timezone_sync
[ -f "$MODDIR/zygisk/arm64-v8a.so" ]
[ "$(cat "$MODDIR/zygisk/arm64-v8a.so")" = "tz-so" ]
[ "$(stat -c '%a' "$MODDIR/zygisk/arm64-v8a.so")" = "644" ]

# Turning back OFF removes zygisk/arm64-v8a.so again
get_safe_config_val() { printf 'false'; }
arirang_zygisk_timezone_sync
[ ! -e "$MODDIR/zygisk/arm64-v8a.so" ]
printf 'ok'
'''
            output = subprocess.run(
                ['bash', '-eu', '-c', script, 'test', str(COMMON), str(SYSTEM_HOOK)],
                env={'PATH': '/usr/bin:/bin', 'TASK_DIRECTORY': temporary},
                capture_output=True, text=True, check=True,
            ).stdout
            self.assertEqual(output, 'ok')

    def test_status_render_includes_module_version_from_module_prop(self):
        output = self.run_shell('''
MODDIR="$TASK_DIRECTORY/mod"
mkdir -p "$MODDIR"
cat > "$MODDIR/module.prop" <<'EOF'
id=arirang-submodule
name=Arirang Submodule
version=v2.4.1-beta
versionCode=241
EOF
arirang_status_begin
arirang_status_add sim property_writes ok 'resetprop=2/2'
arirang_status_render shell boot disk none
''')
        doc = json.loads(output)
        self.assertEqual(doc['moduleVersion'], 'v2.4.1-beta')

    def test_system_hook_sync_config_and_cleanup(self):
        with tempfile.TemporaryDirectory() as temporary:
            script = '''
set -eu
MODDIR="$TASK_DIRECTORY/mod"
mkdir -p "$MODDIR/lib" "$TASK_DIRECTORY/misc" "$TASK_DIRECTORY/app"
printf 'sys-so' > "$MODDIR/lib/libarirang_system_hook.so"
printf '{"version":1}' > "$TASK_DIRECTORY/app/config.json"
chmod 0644 "$MODDIR/lib/libarirang_system_hook.so" "$TASK_DIRECTORY/app/config.json"

source "$1"
source "$2"
ARIRANG_SYS_HOOK_DIR="$TASK_DIRECTORY/misc/arirang"
ARIRANG_CONFIG_PATH="$TASK_DIRECTORY/app/config.json"

arirang_log() { :; }
arirang_file_uid() { printf '0'; }
chown() { :; }
chcon() { printf '%s %s\\n' "$1" "$(stat -c '%i' "$2")" >> "$TASK_DIRECTORY/labels"; }
arirang_has_file_context() {
    grep -Fq "u:object_r:$2:s0 $(stat -c '%i' "$1")" "$TASK_DIRECTORY/labels" || return 1
}

arirang_system_hook_stage
[ "$(cat "$ARIRANG_SYS_HOOK_DIR/config.json")" = '{"version":1}' ]

# sync_config updates staged config.json in place
printf '{"version":2}' > "$TASK_DIRECTORY/app/config.json"
arirang_system_hook_sync_config
[ "$(cat "$ARIRANG_SYS_HOOK_DIR/config.json")" = '{"version":2}' ]
[ "$(stat -c '%a' "$ARIRANG_SYS_HOOK_DIR/config.json")" = "644" ]

# cleanup removes staged files, temp files, and empty directory
printf 'tmp' > "$ARIRANG_SYS_HOOK_DIR/.config.json.999"
arirang_system_hook_cleanup
[ ! -e "$ARIRANG_SYS_HOOK_DIR" ]
printf 'ok'
'''
            output = subprocess.run(
                ['bash', '-eu', '-c', script, 'test', str(COMMON), str(SYSTEM_HOOK)],
                env={'PATH': '/usr/bin:/bin', 'TASK_DIRECTORY': temporary},
                capture_output=True, text=True, check=True,
            ).stdout
            self.assertEqual(output, 'ok')

    def test_uninstall_script_syntax_and_cleanup_logic(self):
        uninstall = ROOT / 'module/uninstall.sh'
        subprocess.run(['sh', '-n', str(uninstall)], check=True)
        with tempfile.TemporaryDirectory() as temporary:
            temp_path = pathlib.Path(temporary)
            staged_dir = temp_path / 'misc/arirang'
            staged_dir.mkdir(parents=True)
            (staged_dir / 'libarirang_system_hook.so').write_text('so', encoding='utf-8')
            (staged_dir / 'config.json').write_text('{}', encoding='utf-8')
            (staged_dir / '.config.json.123').write_text('tmp', encoding='utf-8')

            rewritten = uninstall.read_text(encoding='utf-8').replace(
                '/data/misc/arirang',
                str(staged_dir),
            )
            rewritten = rewritten.replace('PATH=/system/bin:/system/xbin:/vendor/bin', 'PATH=/usr/bin:/bin')
            test_script = temp_path / 'uninstall_test.sh'
            test_script.write_text(rewritten, encoding='utf-8')

            subprocess.run(['sh', str(test_script)], check=True)
            self.assertFalse(staged_dir.exists())


if __name__ == '__main__':
    unittest.main()

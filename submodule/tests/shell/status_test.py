"""Host checks for the shell status path; privilege operations are explicitly stubbed."""
import json
import pathlib
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
STATUS = ROOT / 'module/lib/status.sh'
RESETPROP = ROOT / 'module/lib/resetprop.sh'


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


if __name__ == '__main__':
    unittest.main()

"""Exercise the ART gate with the Android SDK command protocol and a stalled boot channel."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


class AndroidArt(unittest.TestCase):
    def run_device(self, failure=""):
        with tempfile.TemporaryDirectory() as temp:
            work = Path(temp)
            sdk = work / "sdk"
            entry = Path(__file__).with_name("android-art.sh")
            for name, commands in {
                "cmdline-tools/latest/bin/sdkmanager": "exit 0",
                "cmdline-tools/latest/bin/avdmanager": "read -r answer; test \"$answer\" = no",
                "emulator/emulator": 'if [[ $1 = -list-avds ]]; then echo reflekt; else exec sleep 30; fi',
                "platform-tools/adb": r"""
echo "$*" >>"$RUNNER_TEMP/requests"
case "$*" in
    start-server|wait-for-device|push\ *) ;;
    "shell getprop sys.boot_completed")
        n=$(grep -c '^shell getprop sys.boot_completed$' "$RUNNER_TEMP/requests")
        if [[ $n -le 3 ]]; then
            case "$FAILURE" in
                stalled) printf '1\r\n'; exit 124 ;;
                booting) printf '0\r\n'; exit 0 ;;
            esac
        fi
        if [[ ! -e $RUNNER_TEMP/queried ]]; then
            touch "$RUNNER_TEMP/queried"
            exit 124
        fi
        printf '1\r\n' ;;
    "-s emulator-5554 reconnect") test "$ANDROID_SERIAL" = emulator-5554 ;;
    "shell getprop ro.build.version.sdk")
        if [[ $FAILURE = version ]]; then echo 36; else echo 26; fi ;;
    "shell dalvikvm "*)
        printf '%s\n' 'Application paths OK' 'Package queries OK' 'Linked registry OK'
        if [[ $FAILURE = program ]]; then exit 17; fi ;;
    *) exit 124 ;;
esac
""",
            }.items():
                command = sdk / name
                command.parent.mkdir(parents=True, exist_ok=True)
                command.write_text("#!/usr/bin/env bash\nset -eu\n" + commands)
                command.chmod(0o755)
            result = subprocess.run(
                ["bash", str(entry), "26"], timeout=15, capture_output=True, text=True,
                env=dict(os.environ, RUNNER_TEMP=temp, ANDROID_HOME=str(sdk), FAILURE=failure),
            )
            return result.returncode, (work / "requests").read_text().splitlines()

    def test_new_channel_for_each_boot_poll(self):
        code, commands = self.run_device()
        self.assertEqual((code, commands.count("shell getprop sys.boot_completed")), (0, 2), commands)
        self.assertFalse(any("reconnect" in command for command in commands))

    def test_only_stalled_channels_reconnect_the_selected_emulator(self):
        poll = "shell getprop sys.boot_completed"
        for state in ("booting", "stalled"):
            with self.subTest(state=state):
                code, commands = self.run_device(state)
                self.assertEqual(code, 0, commands)
                expected = [poll] * 5
                if state == "stalled":
                    expected.insert(2, "-s emulator-5554 reconnect")
                self.assertEqual(commands[2:commands.index("shell getprop ro.build.version.sdk")], expected)
                self.assertEqual(sum(cmd.startswith("shell dalvikvm ") for cmd in commands), 1)

    def test_no_retry_of_wrong_device_or_failed_program(self):
        for failure, expected, launches in (("version", 1, 0), ("program", 17, 1)):
            with self.subTest(failure=failure):
                code, commands = self.run_device(failure)
                self.assertEqual((code, sum(cmd.startswith("shell dalvikvm ") for cmd in commands)),
                                 (expected, launches), commands)

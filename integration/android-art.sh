#!/usr/bin/env bash
# Run only on a fresh Linux CI host with a dedicated emulator and no physical devices.
set -euo pipefail
cd "$(dirname "$0")/.."
api=${1:-26}
case "${2:-closed}" in
    closed|dex-pair) ;;
    *) exit 2 ;;
esac
case "$api" in
    26|36) ;;
    *) echo "Usage: $0 [26|36] [closed|dex-pair]" >&2; exit 2 ;;
esac
sdk=${ANDROID_HOME:?}
work=${RUNNER_TEMP:?}
image="system-images;android-$api;default;x86_64"
port=5554
# A comparison runs both system images sequentially on one runner.
if [[ ${2:-closed} = dex-pair ]]; then
    work="$work/art-$api"
    if [[ $api = 36 ]]; then port=5556; fi
fi
export ANDROID_SERIAL=emulator-$port
# The command line tools and emulator can choose different default user directories on CI.
export ANDROID_USER_HOME="$work/reflekt-android"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"
adb="$sdk/platform-tools/adb"
"$sdk/cmdline-tools/latest/bin/sdkmanager" "emulator" "platform-tools" "$image"
echo no | "$sdk/cmdline-tools/latest/bin/avdmanager" create avd --name reflekt --package "$image"
"$sdk/emulator/emulator" -list-avds | grep -Fx reflekt
"$adb" start-server
"$sdk/emulator/emulator" -avd reflekt -port "$port" -no-window -no-snapshot -no-boot-anim -no-audio \
    -gpu swiftshader_indirect -cores 2 -memory 2048 >"$work/reflekt-emulator.log" 2>&1 &
emulator=$!
trap 'kill "$emulator" 2>/dev/null || true' EXIT
trap 'tail -80 "$work/reflekt-emulator.log" >&2' ERR
timeout 240 "$adb" wait-for-device
# A responsive device may still be booting. Reconnect only the selected emulator after
# consecutive transport failures, inside the same deadline and before running any DEX.
# shellcheck disable=SC2016 # The inner shell receives the adb path as its first argument.
timeout 180 bash -o pipefail -c '
    failures=0
    while true; do
        if state=$(timeout -k 1 5 "$1" shell getprop sys.boot_completed | tr -d "\r"); then
            if [[ $state = 1 ]]; then exit 0; fi
            failures=0
        else
            echo "Boot poll for $ANDROID_SERIAL failed with status $?" >&2
            failures=$((failures + 1))
            if ((failures == 2)); then
                timeout -k 1 5 "$1" -s "$ANDROID_SERIAL" reconnect || echo "Reconnect failed with status $?" >&2
            fi
        fi
        sleep 1
    done
' wait-for-boot "$adb"
"$adb" shell getprop ro.build.version.sdk | tr -d '\r' | grep -Fx "$api"
if [[ "${2:-closed}" = dex-pair ]]; then
    python3 integration/dex_pair.py android
    exit 0
fi
"$adb" push build/closed/app.zip /data/local/tmp/reflekt.jar
"$adb" shell dalvikvm -cp /data/local/tmp/reflekt.jar ReflektBootstrap 2>&1 | tr -d '\r' | tee "$work/runtime.log"
grep -Fx "Application paths OK" "$work/runtime.log"
grep -Fx "Package queries OK" "$work/runtime.log"
grep -Fx "Linked registry OK" "$work/runtime.log"

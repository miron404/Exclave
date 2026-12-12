#!/usr/bin/env bash
# The emulator runner assumes platforms;android-N exists. API 37 has
# minor-versioned SDK platforms; the emulator only needs a system image.
set -euo pipefail
api="${1:?API level}"
test "$api" = 37
work="${RUNNER_TEMP:?}/exclave-signature-migration"
mkdir -p "$work"
sdkmanager="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
avdmanager="$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager"
adb="$ANDROID_HOME/platform-tools/adb"
emulator="$ANDROID_HOME/emulator/emulator"
# Include preview channels in discovery but always verify the booted SDK.
"$sdkmanager" --list --channel=3 > "$work/sdk-packages.txt"
python3 - "$work/sdk-packages.txt" "$api" > "$work/image-candidates.txt" <<'PY'
import re, sys
api = sys.argv[2]
images = set()
for line in open(sys.argv[1]):
    package = line.split("|", 1)[0].strip()
    if re.fullmatch(r"system-images;android-" + api + r"(?:[.][0-9]+)*;(?:default|google_apis|google_apis_playstore);x86_64", package):
        images.add(package)
def priority(package):
    _, platform, target, _ = package.split(";")
    ver = tuple(map(int, platform.removeprefix("android-").split(".")))
    return ({"default": 2, "google_apis": 1, "google_apis_playstore": 0}[target], ver)
for package in sorted(images, key=priority, reverse=True):
    print(package)
PY
cat "$work/image-candidates.txt"
if [[ ! -s "$work/image-candidates.txt" ]]; then
    echo "No numeric API 37 x86_64 emulator image is available from the Android SDK repository." >&2
    grep -F 'system-images;' "$work/sdk-packages.txt" | tail -60 || true
    exit 1
fi
# Do not install a compile platform: the required platform is already present
# from the Gradle build. No lower API may substitute for this migration test.
"$sdkmanager" --install emulator platform-tools --channel=0
image=""
while IFS= read -r candidate; do
    echo "Trying system image: $candidate"
    if "$sdkmanager" --install "$candidate" --channel=3; then
        image="$candidate"
        break
    fi
done < "$work/image-candidates.txt"
test -n "$image"
printf 'no\n' | "$avdmanager" create avd --force -n exclave-migration-37 --package "$image"
"$adb" start-server
export ANDROID_SERIAL=emulator-5554
"$emulator" -avd exclave-migration-37 -port 5554 -no-window -no-audio -no-boot-anim \
    -no-snapshot -wipe-data -gpu swiftshader_indirect -memory 4096 \
    > "$work/emulator-37.txt" 2>&1 &
emu_pid=$!
cleanup() {
    "$adb" logcat -d -t 2000 > "$work/logcat-37.txt" 2>&1 || true
    "$adb" emu kill || true
    kill "$emu_pid" 2>/dev/null || true
}
trap cleanup EXIT
booted=false
for attempt in $(seq 1 180); do
    if ! kill -0 "$emu_pid" 2>/dev/null; then
        tail -100 "$work/emulator-37.txt" >&2
        exit 1
    fi
    if [[ "$("$adb" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)" == 1 ]]; then
        booted=true
        break
    fi
    sleep 5
done
if [[ "$booted" != true ]]; then
    tail -100 "$work/emulator-37.txt" >&2
    exit 1
fi
actual=$("$adb" shell getprop ro.build.version.sdk | tr -d '\r')
echo "Booted SDK: $actual"
test "$actual" = "$api"
"$adb" shell input keyevent 82
for setting in window_animation_scale transition_animation_scale animator_duration_scale; do
    "$adb" shell settings put global "$setting" 0
done
bash bin/test-signature-upgrade.sh install 2>&1 | tee "$work/package-manager-37.txt"

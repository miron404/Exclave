#!/usr/bin/env bash
# The release app may shrink a shared dependency which AGP excluded from
# androidTest. Restore it in the TEST APK only, never modify either app APK.
set -euo pipefail
work="${RUNNER_TEMP:?}/exclave-signature-migration"
tools="${ANDROID_HOME:?}/build-tools/37.0.0"
apk="$work/test-unsigned.apk"
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/androidx.tracing/tracing"
if [[ ! -d "$cache" ]]; then
    echo "Missing cached AndroidX tracing dependency" >&2
    exit 1
fi
mkdir -p "$work/tracing-dex"
mapfile -t aars < <(find "$cache" -type f -name '*.aar' | sort -Vr)
test "${#aars[@]}" -gt 0
echo "Test-only dependency: ${aars[0]}"
unzip -p "${aars[0]}" classes.jar > "$work/tracing.jar"
jar tf "$work/tracing.jar" > "$work/tracing-classes.txt"
grep -Fx 'androidx/tracing/Trace.class' "$work/tracing-classes.txt"
sdk=""
while IFS= read -r candidate; do
    if jar tf "$candidate" | grep -Fx 'android/content/Intent.class' > /dev/null; then
        sdk="$candidate"
        break
    fi
done < <(find "$ANDROID_HOME/platforms" -maxdepth 2 -type f -path '*/android-37*/android.jar' | sort -Vr)
test -n "$sdk"
"$tools/d8" --min-api 24 --lib "$sdk" --output "$work/tracing-dex" "$work/tracing.jar"
# Append a new dex only if the actual class is not defined in the test APK.
# dexdump checks definitions, rather than a mere referenced descriptor.
python3 - "$apk" "$work/tracing-dex/classes.dex" "$tools/dexdump" <<'PY'
import os, re, subprocess, sys, tempfile, zipfile
apk, extra, dexdump = sys.argv[1:]
with zipfile.ZipFile(apk) as z, tempfile.TemporaryDirectory() as tmp:
    names = [n for n in z.namelist() if re.fullmatch(r"classes(?:[0-9]+)?[.]dex", n)]
    assert names
    for name in names:
        z.extract(name, tmp)
        dump = subprocess.check_output([dexdump, os.path.join(tmp, name)], text=True, errors="replace")
        if re.search(r"Class descriptor\s*:\s*'Landroidx/tracing/Trace;'", dump):
            print("Trace already defined in test APK; no repair needed")
            sys.exit(0)
    next_id = max(int(re.search(r"[0-9]+", n).group()) if re.search(r"[0-9]+", n) else 1 for n in names) + 1
with zipfile.ZipFile(apk, "a", compression=zipfile.ZIP_STORED) as z:
    z.write(extra, f"classes{next_id}.dex")
print("Restored Trace in test APK only")
PY
"$tools/zipalign" -f -P 16 4 "$apk" "$work/test-aligned.apk"
mv "$work/test-aligned.apk" "$apk"
# The subsequent apksigner step replaces all previous signatures.

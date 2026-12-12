#!/usr/bin/env bash
# Run only on a disposable Android emulator. All signing keys are ephemeral.
set -euo pipefail
mode="${1:?prepare or install}"
work="${RUNNER_TEMP:?}/exclave-signature-migration"
tools="${ANDROID_HOME:?}/build-tools/37.0.0"
sign="$tools/apksigner"
pkg=com.github.miron404.exclave
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
cls=io.nekohasekai.sagernet.SignatureUpgradeTest

if [[ "$mode" == prepare ]]; then
    mkdir -p "$work"
    old="$work/old-unsigned.apk"
    new="$work/new-unsigned.apk"
    testapk="$work/test-unsigned.apk"
    # The x86_64 inputs may be debug-signed; apksigner replaces every signature.
    test -f "$old"; test -f "$new"; test -f "$testapk"
    "$sign" sign --help > "$work/sign-help.txt"
    grep -q -- '--hybrid-signer-role' "$work/sign-help.txt"

    for key in old classical foreign pqc; do
        if [[ "$key" == pqc ]]; then
            algo=(-keyalg ML-DSA-65)
        else
            algo=(-keyalg RSA -keysize 3072)
        fi
        keytool -genkeypair "${algo[@]}" -storetype PKCS12 -keystore "$work/$key.p12" \
            -alias test -storepass testonly -keypass testonly -dname "CN=Exclave CI $key" -validity 365 -noprompt
    done
    for key in classical pqc; do
        "$sign" rotate --out "$work/$key.lineage" \
            --old-signer --ks "$work/old.p12" --ks-pass pass:testonly \
            --set-installed-data true --set-shared-uid false --set-permission false --set-rollback false --set-auth true \
            --new-signer --ks "$work/$key.p12" --ks-pass pass:testonly
        "$sign" lineage --in "$work/$key.lineage" --print-certs -v
    done
    classical_sign() {
        "$sign" sign --ks "$work/old.p12" --ks-pass pass:testonly \
            --v4-signing-enabled false --in "$1" --out "$2"
    }
    hybrid_sign() {
        "$sign" sign --v4-signing-enabled false --hybrid-min-sdk-version 37 \
            --ks "$work/old.p12" --ks-pass pass:testonly \
            --next-signer --ks "$work/classical.p12" --ks-pass pass:testonly \
            --hybrid-signer-role classical --signer-lineage "$work/classical.lineage" \
            --next-signer --ks "$work/pqc.p12" --ks-pass pass:testonly \
            --hybrid-signer-role pqc --signer-lineage "$work/pqc.lineage" \
            --in "$1" --out "$2"
        "$sign" verify --verbose --print-certs "$2" | tee "$2.verify.txt"
        grep -Ei 'v3\.2.*true' "$2.verify.txt"
    }
    classical_sign "$old" "$work/old-rsa.apk"
    classical_sign "$testapk" "$work/test-rsa.apk"
    hybrid_sign "$old" "$work/old-hybrid.apk"
    hybrid_sign "$new" "$work/new-hybrid.apk"
    hybrid_sign "$testapk" "$work/test-hybrid.apk"

    # A separate APK sends the broadcasts as an ordinary, differently signed UID.
    # The app compiles against API 37 with minorApiLevel 2; the SDK
    # installation may therefore have android-37.2 rather than android-37.
    # Require a real platform jar with the framework classes we compile against.
    sdk=""
    while IFS= read -r candidate; do
        if jar tf "$candidate" | grep -Fx 'android/content/Intent.class' > /dev/null; then
            sdk="$candidate"
            break
        fi
    done < <(find "$ANDROID_HOME/platforms" -maxdepth 2 -type f -path '*/android-37*/android.jar' | sort -Vr)
    if [[ -z "$sdk" ]]; then
        echo "No usable API 37 platform android.jar found" >&2
        find "$ANDROID_HOME/platforms" -maxdepth 2 -name android.jar -print >&2
        exit 1
    fi
    echo "Foreign sender compile SDK: $sdk"
    mkdir -p "$work/classes" "$work/dex"
    javac -source 8 -target 8 -cp "$sdk" -d "$work/classes" bin/migration-fixture/Sender.java
    "$tools/d8" --min-api 24 --lib "$sdk" --output "$work/dex" \
        "$work/classes/org/exclave/migration/foreign/Sender.class"
    "$tools/aapt2" link -I "$sdk" --manifest bin/migration-fixture/AndroidManifest.xml \
        -o "$work/foreign-raw.apk"
    (cd "$work/dex" && zip -q "$work/foreign-raw.apk" classes.dex)
    "$tools/zipalign" -f 4 "$work/foreign-raw.apk" "$work/foreign-aligned.apk"
    "$sign" sign --ks "$work/foreign.p12" --ks-pass pass:testonly \
        --v4-signing-enabled false --in "$work/foreign-aligned.apk" --out "$work/foreign.apk"
elif [[ "$mode" == install ]]; then
    sdk=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
    test "$sdk" == 37 || test "$sdk" == 27
    echo "Testing PackageManager update on API $sdk"
    run_test() {
        adb shell am instrument -w -r -e class "$cls#$1" "$runner" | tee "$work/$sdk-$1.txt"
        grep -F 'OK (1 test)' "$work/$sdk-$1.txt"
    }
    adb install -g "$work/old-rsa.apk"
    adb install -t -g "$work/test-rsa.apk"
    run_test seed
    adb uninstall "$pkg.test"
    if [[ "$sdk" == 37 ]]; then
        # Negative control: same payload, old declarations, correct hybrid lineage.
        if adb install -r "$work/old-hybrid.apk" > "$work/negative-control.txt" 2>&1; then
            cat "$work/negative-control.txt"
            echo 'Expected duplicate permission rejection did not occur'
            exit 1
        fi
        cat "$work/negative-control.txt"
        grep -F INSTALL_FAILED_DUPLICATE_PERMISSION "$work/negative-control.txt"
    fi
    # No uninstall or clear of the actual app is permitted between these steps.
    adb install -r -g "$work/new-hybrid.apk"
    adb shell dumpsys package "$pkg" > "$work/$sdk-package-after.txt"
    grep -E 'versionCode=2193([[:space:]]|$)' "$work/$sdk-package-after.txt"
    adb install -t -g "$work/test-hybrid.apk"
    adb install -g "$work/foreign.apk"
    run_test verifyState
    run_test foreignReceiverAndOwnBroadcast
    adb shell appops set "$pkg" ACTIVATE_VPN allow
    run_test vpnControlSmoke
else
    echo "Invalid mode: $mode" >&2
    exit 2
fi

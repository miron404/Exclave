#!/usr/bin/env python3
"""Fail closed if the migration APK declares an old permission or loses protection."""
import re
import sys
import xml.etree.ElementTree as ET
import zipfile

apk, manifest_path = sys.argv[1:]
root = ET.parse(manifest_path).getroot()
android = "{http://schemas.android.com/apk/res/android}"
pkg = "com.github.miron404.exclave"
assert root.get("package") == pkg, "unexpected package name"
assert root.get(android + "versionCode") == "2194", "unexpected ARM64 versionCode"
assert not root.get("split"), "expected a standalone APK"
sdk = root.find("uses-sdk")
assert sdk is not None and int(sdk.get(android + "minSdkVersion")) == 24
assert root.find("application").get(android + "debuggable") != "true"
declared = {p.get(android + "name"): p.get(android + "protectionLevel")
            for p in root.findall("permission")}
requested = {p.get(android + "name") for p in root.findall("uses-permission")}
for suffix in (".SERVICE", ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"):
    assert pkg + suffix not in declared, f"old permission declared: {suffix}"
    assert pkg + suffix not in requested, f"old permission requested: {suffix}"
    assert declared.get(pkg + suffix + "_V2") in ("signature", "0x00000002", "0x2", "2")
    assert pkg + suffix + "_V2" in requested
print("Manifest verified: package=" + pkg + ", versionCode=" + root.get(android + "versionCode")
      + ", minSdk=" + sdk.get(android + "minSdkVersion"), flush=True)
print("Declared permissions:", declared, flush=True)
with zipfile.ZipFile(apk) as z:
    names = z.namelist()
    abis = {n.split("/")[1] for n in names if n.startswith("lib/") and n.endswith(".so")}
    assert abis == {"arm64-v8a"}, f"unexpected native ABIs: {abis}"
    assert not any(re.match(r"META-INF/[^/]+\.(RSA|DSA|EC|SF)$", n, re.I) for n in names)
    dex = [z.read(n) for n in names if re.fullmatch(r"classes\d*\.dex", n)]
    assert dex, "no DEX"
    for suffix in (b".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION", pkg.encode() + b".SERVICE"):
        assert not any(re.search(re.escape(suffix) + rb"(?!_V2)", d) for d in dex), f"old literal: {suffix!r}"
    assert any(b".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION_V2" in d for d in dex), "migrated AndroidX fallback literal missing after R8"
    assert any(b".SERVICE_V2" in d for d in dex), "migrated service permission literal missing after R8"
# Detect an APK signing block immediately preceding the central directory.
with open(apk, "rb") as f, zipfile.ZipFile(apk) as z:
    f.seek(z.start_dir - 16)
    assert f.read(16) != b"APK Sig Block 42", "APK contains a signing block"
print("Verified: package, versionCode 2194, minSdk 24, ARM64-only, unsigned, new signature permissions and DEX literals")

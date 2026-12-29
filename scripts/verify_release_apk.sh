#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "Usage: $0 <path-to-apk>" >&2
  exit 2
fi

APK_PATH="$1"
if [[ ! -f "$APK_PATH" ]]; then
  echo "ERROR: APK not found: $APK_PATH" >&2
  exit 1
fi

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MANIFEST="$REPO_ROOT/android/app/src/main/AndroidManifest.xml"
NSC="$REPO_ROOT/android/app/src/main/res/xml/network_security_config.xml"

echo "Verifying APK: $APK_PATH"
sha256sum "$APK_PATH"

python3 - "$APK_PATH" "$MANIFEST" "$NSC" <<'PY'
import re
import sys
import zipfile
from pathlib import Path

apk_path = Path(sys.argv[1])
manifest_path = Path(sys.argv[2])
nsc_path = Path(sys.argv[3])

allowed_so = {
    "libproot.so",
    "libproot-loader.so",
    "libtalloc.so",
    "libandroid-shmem.so",
    "libandroidx.graphics.path.so",
}
forbidden_substrings = (
    "oauth_creds",
    ".pem",
    ".jks",
    "keystore.properties",
)
max_entry_bytes = 10 * 1024 * 1024
max_dex_bytes = 60 * 1024 * 1024

errors = []
lib_entries = []

with zipfile.ZipFile(apk_path, "r") as zf:
    for info in zf.infolist():
        name = info.filename
        lower = name.lower()
        basename = name.rsplit("/", 1)[-1]

        if basename == "agy" or basename.startswith("agy."):
            errors.append(f"Forbidden bundled agy binary entry: {name}")
        for tok in forbidden_substrings:
            if tok in lower:
                errors.append(f"Forbidden secret/key entry: {name}")
        if lower.endswith(".key") and not lower.endswith(".kotlin_module"):
            errors.append(f"Forbidden .key entry: {name}")
        if lower.endswith(".dex"):
            if info.file_size > max_dex_bytes:
                errors.append(f"DEX entry exceeds 60 MiB ({info.file_size} bytes): {name}")
        elif info.file_size > max_entry_bytes:
            errors.append(f"Entry exceeds 10 MiB ({info.file_size} bytes): {name}")

        m = re.match(r"^lib/([^/]+)/(.+)$", name)
        if m:
            lib_entries.append((m.group(1), m.group(2), info.file_size))
            if m.group(2) not in allowed_so:
                errors.append(f"Unexpected native library in APK: {name}")

manifest = manifest_path.read_text(encoding="utf-8")
if 'android:allowBackup="false"' not in manifest:
    errors.append('AndroidManifest.xml missing android:allowBackup="false"')
if 'android:usesCleartextTraffic="false"' not in manifest:
    errors.append('AndroidManifest.xml missing android:usesCleartextTraffic="false"')

nsc = nsc_path.read_text(encoding="utf-8")
if 'cleartextTrafficPermitted="true"' in nsc:
    if "127.0.0.1" not in nsc or "localhost" not in nsc:
        errors.append("network_security_config.xml allows cleartext outside localhost/127.0.0.1")
    if 'base-config cleartextTrafficPermitted="true"' in nsc:
        errors.append("network_security_config.xml permits cleartext in base-config")

print(f"Native libs found ({len(lib_entries)}):")
for abi, lib, size in sorted(lib_entries):
    print(f"  - lib/{abi}/{lib} ({size} bytes)")

if errors:
    print("VERIFICATION FAILED:", file=sys.stderr)
    for err in errors:
        print(f"  * {err}", file=sys.stderr)
    sys.exit(1)

print("PASS: No bundled agy/secrets, only expected proot native libs, backup/cleartext policies verified.")
PY

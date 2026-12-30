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

for tool in python3 sha256sum; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "ERROR: Required tool '$tool' not found in PATH." >&2
    exit 1
  fi
done

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MANIFEST="$REPO_ROOT/android/app/src/main/AndroidManifest.xml"
NSC="$REPO_ROOT/android/app/src/main/res/xml/network_security_config.xml"

echo "Verifying APK: $APK_PATH"
sha256sum "$APK_PATH"

python3 - "$APK_PATH" "$MANIFEST" "$NSC" <<'PY'
import os
import re
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

apk_path = Path(sys.argv[1])
manifest_path = Path(sys.argv[2])
nsc_path = Path(sys.argv[3])

required_abis = ("arm64-v8a", "x86_64")
required_proot_so = (
    "libproot.so",
    "libproot-loader.so",
    "libtalloc.so",
    "libandroid-shmem.so",
)
allowed_so = set(required_proot_so) | {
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
found_libs_by_abi: dict[str, dict[str, int]] = {}
has_compiled_manifest = False

with zipfile.ZipFile(apk_path, "r") as zf:
    for info in zf.infolist():
        name = info.filename
        lower = name.lower()
        basename = name.rsplit("/", 1)[-1]

        if name == "AndroidManifest.xml" and info.file_size > 0:
            has_compiled_manifest = True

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
            abi, lib_name = m.group(1), m.group(2)
            lib_entries.append((abi, lib_name, info.file_size))
            found_libs_by_abi.setdefault(abi, {})[lib_name] = info.file_size
            if lib_name not in allowed_so:
                errors.append(f"Unexpected native library in APK: {name}")

if not has_compiled_manifest:
    errors.append("APK is missing compiled AndroidManifest.xml")

for abi in required_abis:
    abi_libs = found_libs_by_abi.get(abi, {})
    for req_lib in required_proot_so:
        size = abi_libs.get(req_lib)
        if size is None:
            errors.append(f"Missing required native library in APK: lib/{abi}/{req_lib}")
        elif size <= 0:
            errors.append(f"Empty required native library in APK: lib/{abi}/{req_lib}")

unexpected_abis = sorted(set(found_libs_by_abi.keys()) - set(required_abis))
if unexpected_abis:
    errors.append(f"Unexpected native ABI directories in APK: {', '.join(unexpected_abis)}")

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
try:
    manifest_tree = ET.parse(manifest_path)
    app_el = manifest_tree.getroot().find("application")
    if app_el is None:
        errors.append("AndroidManifest.xml missing <application> element")
    else:
        if app_el.attrib.get(f"{ANDROID_NS}allowBackup") != "false":
            errors.append('AndroidManifest.xml <application> missing android:allowBackup="false"')
        if app_el.attrib.get(f"{ANDROID_NS}usesCleartextTraffic") != "false":
            errors.append('AndroidManifest.xml <application> missing android:usesCleartextTraffic="false"')
except ET.ParseError as exc:
    errors.append(f"Failed to parse AndroidManifest.xml: {exc}")

try:
    nsc_tree = ET.parse(nsc_path)
    nsc_root = nsc_tree.getroot()
    base_cfg = nsc_root.find("base-config")
    if base_cfg is not None and base_cfg.attrib.get("cleartextTrafficPermitted") == "true":
        errors.append("network_security_config.xml permits cleartext in <base-config>")

    allowed_cleartext_hosts = {"127.0.0.1", "localhost"}
    for domain_cfg in nsc_root.findall("domain-config"):
        if domain_cfg.attrib.get("cleartextTrafficPermitted") == "true":
            domains = [
                (d.text or "").strip().lower()
                for d in domain_cfg.findall("domain")
            ]
            if not domains:
                errors.append("network_security_config.xml has cleartext domain-config with no <domain>")
            for dom in domains:
                if dom not in allowed_cleartext_hosts:
                    errors.append(
                        f"network_security_config.xml allows cleartext for non-loopback domain: {dom}"
                    )
except ET.ParseError as exc:
    errors.append(f"Failed to parse network_security_config.xml: {exc}")

def find_aapt2() -> str | None:
    on_path = shutil.which("aapt2")
    if on_path:
        return on_path
    android_home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not android_home:
        return None
    build_tools = Path(android_home) / "build-tools"
    if not build_tools.is_dir():
        return None
    for candidate in sorted(build_tools.glob("*/aapt2"), reverse=True):
        if candidate.is_file() and os.access(candidate, os.X_OK):
            return str(candidate)
    return None

aapt2_bin = find_aapt2()
if aapt2_bin is not None:
    proc = subprocess.run(
        [aapt2_bin, "dump", "xmltree", str(apk_path), "--file", "AndroidManifest.xml"],
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        errors.append(f"aapt2 dump xmltree failed on {apk_path}: {proc.stderr.strip()}")
    else:
        xml_dump = proc.stdout
        if not re.search(r":allowBackup[^=]*=\s*(?:false|\(type 0x12\)0x0\b)", xml_dump):
            errors.append("Compiled APK AndroidManifest.xml does not enforce allowBackup=false")
        if not re.search(r":usesCleartextTraffic[^=]*=\s*(?:false|\(type 0x12\)0x0\b)", xml_dump):
            errors.append("Compiled APK AndroidManifest.xml does not enforce usesCleartextTraffic=false")

print(f"Native libs found ({len(lib_entries)}):")
for abi, lib, size in sorted(lib_entries):
    print(f"  - lib/{abi}/{lib} ({size} bytes)")

if errors:
    print("VERIFICATION FAILED:", file=sys.stderr)
    for err in errors:
        print(f"  * {err}", file=sys.stderr)
    sys.exit(1)

aapt_note = f" + compiled manifest verified via {Path(aapt2_bin).name}" if aapt2_bin else ""
print(
    f"PASS: No bundled agy/secrets, required arm64-v8a & x86_64 proot libs present, "
    f"backup/cleartext policies verified{aapt_note}."
)
PY

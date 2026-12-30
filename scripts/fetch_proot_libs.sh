#!/usr/bin/env bash
# Fetch official Termux proot + libtalloc + libandroid-shmem .deb packages
# for arm64-v8a (aarch64) and x86_64, verify extracted .so SHA-256 pins,
# install into android/app/src/main/jniLibs/<abi>/, and inspect DT_NEEDED.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JNI_LIBS="$REPO_ROOT/android/app/src/main/jniLibs"

PROOT_VER="5.1.107.106"
TALLOC_VER="2.6.0"
SHMEM_VER="0.7"
BASE_URL="https://packages.termux.dev/apt/termux-main/pool/main"

VERIFY_LOCAL_ONLY=0
ALLOW_UNPINNED="${ALLOW_UNPINNED_CHECKSUMS:-0}"
for arg in "$@"; do
    case "$arg" in
        --verify-local)
            VERIFY_LOCAL_ONLY=1
            ;;
        --allow-unpinned)
            ALLOW_UNPINNED=1
            ;;
        -h|--help)
            cat <<'EOF'
Usage: scripts/fetch_proot_libs.sh [--verify-local] [--allow-unpinned]

Options:
  --verify-local    Verify committed android/app/src/main/jniLibs/<abi>/*.so against
                    pinned SHA-256 checksums without downloading from Termux.
  --allow-unpinned  Bypass pinned SHA-256 mismatch failure (only when intentionally
                    bumping PROOT_VER / TALLOC_VER / SHMEM_VER to compute new pins).
EOF
            exit 0
            ;;
        *)
            echo "ERROR: Unknown argument: $arg" >&2
            exit 2
            ;;
    esac
done

REQUIRED_TOOLS=(find sha256sum readelf)
if [ "$VERIFY_LOCAL_ONLY" -eq 0 ]; then
    REQUIRED_TOOLS+=(curl ar tar mktemp)
fi
for tool in "${REQUIRED_TOOLS[@]}"; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        echo "ERROR: Required tool '$tool' not found in PATH." >&2
        exit 1
    fi
done

declare -A EXPECTED_SO_SHA256=(
    ["arm64-v8a/libproot.so"]="9b86174a3ea405278f7f1d136456f29d4f9213c82f0069591a33d2fbda6824e7"
    ["arm64-v8a/libproot-loader.so"]="ef18c93524913172a5858f62945233c31a63e729ff21635a797a2703dba003a2"
    ["arm64-v8a/libtalloc.so"]="71983028b0c38e5e3efe635a3c249724d6af73dfee7c40731430b397599e6cb5"
    ["arm64-v8a/libandroid-shmem.so"]="84475798e07c8174dbbfaec70a827fdb02f19ffa69a589380c13e7507fd0e731"
    ["x86_64/libproot.so"]="2c3cdc9e713ac778cedbfaa2f0157160380409f89e12077ffac8981f2fcbf1dc"
    ["x86_64/libproot-loader.so"]="2f92d6a01a93fb96021711d8b5ba478fabc781d78ca96fedf978d30b572cf3ef"
    ["x86_64/libtalloc.so"]="55a7bca674cb1dc0ed5630d777684fab7a66831ad4550af5d11ddce242c4ff42"
    ["x86_64/libandroid-shmem.so"]="092926060298acd3778e6239033d7aef1280dcb59aebe021a3719612e6a3465f"
)

verify_pinned_so() {
    local android_abi="$1"
    local so_name="$2"
    local file_path="$3"
    local key="$android_abi/$so_name"
    local expected="${EXPECTED_SO_SHA256[$key]:-}"
    local actual
    actual="$(sha256sum "$file_path" | { read -r sum _; printf '%s' "$sum"; })"

    if [ -z "$expected" ]; then
        if [ "$ALLOW_UNPINNED" -eq 1 ]; then
            echo "   [UNPINNED] $key sha256=$actual"
            return 0
        fi
        echo "ERROR: No pinned SHA-256 configured for $key (got $actual)." >&2
        exit 1
    fi

    if [ "$actual" != "$expected" ]; then
        if [ "$ALLOW_UNPINNED" -eq 1 ]; then
            echo "   [PIN OVERRIDE] $key expected=$expected actual=$actual"
            return 0
        fi
        echo "ERROR: SHA-256 mismatch for $key" >&2
        echo "  expected: $expected" >&2
        echo "  actual:   $actual" >&2
        echo "  If Termux rotated or bumped packages, inspect the binary and re-run with --allow-unpinned to update pins." >&2
        exit 1
    fi
    echo "   [OK] $key sha256=$actual"
}

# Safe first-match lookup without pipe-to-head SIGPIPE under set -o pipefail.
find_first_match() {
    local search_root="$1"
    shift
    local match=""
    IFS= read -r -d '' match < <(find "$search_root" "$@" -print0 | sort -z) || true
    printf '%s' "$match"
}

extract_deb_data_tar() {
    local deb="$1"
    local work_dir="$2"
    mkdir -p "$work_dir"
    (cd "$work_dir" && ar x "$deb")
    local data_tar
    data_tar="$(find_first_match "$work_dir" -maxdepth 1 -name 'data.tar.*')"
    if [ -z "$data_tar" ]; then
        echo "ERROR: No data.tar.* found in $deb" >&2
        exit 1
    fi
    local files_dir="$work_dir/files"
    mkdir -p "$files_dir"
    tar -xf "$data_tar" -C "$files_dir"
    printf '%s' "$files_dir"
}

verify_local_abi() {
    local android_abi="$1"
    local out_dir="$JNI_LIBS/$android_abi"
    echo "==> Verifying local jniLibs for $android_abi..."
    for so_name in libproot.so libproot-loader.so libtalloc.so libandroid-shmem.so; do
        local path="$out_dir/$so_name"
        if [ ! -f "$path" ]; then
            echo "ERROR: Missing native library: $path" >&2
            exit 1
        fi
        verify_pinned_so "$android_abi" "$so_name" "$path"
    done
}

if [ "$VERIFY_LOCAL_ONLY" -eq 1 ]; then
    verify_local_abi arm64-v8a
    verify_local_abi x86_64
    echo "==> Local jniLibs SHA-256 verification passed."
    exit 0
fi

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

fetch_and_install_abi() {
    local termux_arch="$1"
    local android_abi="$2"
    local out_dir="$JNI_LIBS/$android_abi"
    local staged_dir="$TMP_DIR/staged-$android_abi"
    mkdir -p "$out_dir" "$staged_dir"

    local proot_deb="$TMP_DIR/proot_${PROOT_VER}_${termux_arch}.deb"
    local talloc_deb="$TMP_DIR/libtalloc_${TALLOC_VER}_${termux_arch}.deb"
    local shmem_deb="$TMP_DIR/libandroid-shmem_${SHMEM_VER}_${termux_arch}.deb"

    echo "==> Downloading Termux packages for $termux_arch ($android_abi)..."
    curl -fsSL -o "$proot_deb" "$BASE_URL/p/proot/proot_${PROOT_VER}_${termux_arch}.deb"
    curl -fsSL -o "$talloc_deb" "$BASE_URL/libt/libtalloc/libtalloc_${TALLOC_VER}_${termux_arch}.deb"
    curl -fsSL -o "$shmem_deb" "$BASE_URL/liba/libandroid-shmem/libandroid-shmem_${SHMEM_VER}_${termux_arch}.deb"

    local proot_files
    proot_files="$(extract_deb_data_tar "$proot_deb" "$TMP_DIR/proot-${termux_arch}")"
    local proot_bin loader_bin
    proot_bin="$(find_first_match "$proot_files" -type f -path '*/bin/proot')"
    loader_bin="$(find_first_match "$proot_files" -type f -path '*/libexec/proot/loader')"
    if [ -z "$proot_bin" ] || [ -z "$loader_bin" ]; then
        echo "ERROR: Missing proot or loader in $proot_deb" >&2
        find "$proot_files" -type f >&2
        exit 1
    fi
    cp "$proot_bin" "$staged_dir/libproot.so"
    cp "$loader_bin" "$staged_dir/libproot-loader.so"

    local talloc_files talloc_so
    talloc_files="$(extract_deb_data_tar "$talloc_deb" "$TMP_DIR/talloc-${termux_arch}")"
    talloc_so="$(find_first_match "$talloc_files" -type f -name 'libtalloc.so.*')"
    if [ -z "$talloc_so" ]; then
        echo "ERROR: Missing libtalloc.so.* in $talloc_deb" >&2
        find "$talloc_files" >&2
        exit 1
    fi
    echo "   talloc real file: $(basename "$talloc_so")"
    cp "$talloc_so" "$staged_dir/libtalloc.so"

    local shmem_files shmem_so
    shmem_files="$(extract_deb_data_tar "$shmem_deb" "$TMP_DIR/shmem-${termux_arch}")"
    shmem_so="$(find_first_match "$shmem_files" -type f -name 'libandroid-shmem.so*')"
    if [ -z "$shmem_so" ]; then
        echo "ERROR: Missing libandroid-shmem.so* in $shmem_deb" >&2
        find "$shmem_files" >&2
        exit 1
    fi
    echo "   shmem real file: $(basename "$shmem_so")"
    cp "$shmem_so" "$staged_dir/libandroid-shmem.so"

    echo "==> Verifying SHA-256 checksums for $android_abi..."
    for so_name in libproot.so libproot-loader.so libtalloc.so libandroid-shmem.so; do
        chmod 0755 "$staged_dir/$so_name"
        verify_pinned_so "$android_abi" "$so_name" "$staged_dir/$so_name"
    done

    for so_name in libproot.so libproot-loader.so libtalloc.so libandroid-shmem.so; do
        cp "$staged_dir/$so_name" "$out_dir/$so_name"
        chmod 0755 "$out_dir/$so_name"
    done

    echo "==> DT_NEEDED for $android_abi/libproot.so:"
    readelf -d "$out_dir/libproot.so" | grep NEEDED || true
    echo "==> DT_NEEDED for $android_abi/libtalloc.so:"
    readelf -d "$out_dir/libtalloc.so" | grep NEEDED || true
    echo "==> DT_NEEDED for $android_abi/libandroid-shmem.so:"
    readelf -d "$out_dir/libandroid-shmem.so" | grep NEEDED || true
    echo "==> Contents of $out_dir:"
    ls -lh "$out_dir"
}

fetch_and_install_abi aarch64 arm64-v8a
fetch_and_install_abi x86_64 x86_64
echo "==> Done."

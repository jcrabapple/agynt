#!/usr/bin/env bash
# Fetch official Termux proot + libtalloc (+ libandroid-shmem if needed) .deb
# packages for arm64-v8a (aarch64) and x86_64, extract the binaries into
# android/app/src/main/jniLibs/<abi>/, and inspect DT_NEEDED entries.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JNI_LIBS="$REPO_ROOT/android/app/src/main/jniLibs"

PROOT_VER="5.1.107.106"
TALLOC_VER="2.6.0"
SHMEM_VER="0.7"

BASE_URL="https://packages.termux.dev/apt/termux-main/pool/main"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

extract_deb_file() {
    local deb="$1"
    local inner_path="$2"
    local out_path="$3"
    local work="$TMP_DIR/extract-$(basename "$deb" .deb)"
    mkdir -p "$work"
    (cd "$work" && ar x "$deb")
    local data_tar
    data_tar="$(find "$work" -maxdepth 1 -name 'data.tar.*' | head -n1)"
    if [ -z "$data_tar" ]; then
        echo "ERROR: No data.tar.* found in $deb" >&2
        exit 1
    fi
    tar -xf "$data_tar" -C "$work" "$inner_path"
    cp "$work/$inner_path" "$out_path"
    chmod 0755 "$out_path"
}

fetch_and_install_abi() {
    local termux_arch="$1"
    local android_abi="$2"
    local out_dir="$JNI_LIBS/$android_abi"
    mkdir -p "$out_dir"

    local proot_deb="$TMP_DIR/proot_${PROOT_VER}_${termux_arch}.deb"
    local talloc_deb="$TMP_DIR/libtalloc_${TALLOC_VER}_${termux_arch}.deb"
    local shmem_deb="$TMP_DIR/libandroid-shmem_${SHMEM_VER}_${termux_arch}.deb"

    echo "==> Downloading Termux packages for $termux_arch ($android_abi)..."
    curl -fsSL -o "$proot_deb" "$BASE_URL/p/proot/proot_${PROOT_VER}_${termux_arch}.deb"
    curl -fsSL -o "$talloc_deb" "$BASE_URL/libt/libtalloc/libtalloc_${TALLOC_VER}_${termux_arch}.deb"
    curl -fsSL -o "$shmem_deb" "$BASE_URL/liba/libandroid-shmem/libandroid-shmem_${SHMEM_VER}_${termux_arch}.deb"

    local proot_work="$TMP_DIR/proot-${termux_arch}"
    mkdir -p "$proot_work"
    (cd "$proot_work" && ar x "$proot_deb")
    local proot_data
    proot_data="$(find "$proot_work" -maxdepth 1 -name 'data.tar.*' | head -n1)"
    local proot_files="$proot_work/files"
    mkdir -p "$proot_files"
    tar -xf "$proot_data" -C "$proot_files"

    local proot_bin
    proot_bin="$(find "$proot_files" -type f -path '*/bin/proot' | head -n1)"
    local loader_bin
    loader_bin="$(find "$proot_files" -type f -path '*/libexec/proot/loader' | head -n1)"
    if [ -z "$proot_bin" ] || [ -z "$loader_bin" ]; then
        echo "ERROR: Missing proot or loader in $proot_deb" >&2
        find "$proot_files" -type f >&2
        exit 1
    fi
    cp "$proot_bin" "$out_dir/libproot.so"
    cp "$loader_bin" "$out_dir/libproot-loader.so"
    chmod 0755 "$out_dir/libproot.so" "$out_dir/libproot-loader.so"

    local talloc_work="$TMP_DIR/talloc-${termux_arch}"
    mkdir -p "$talloc_work"
    (cd "$talloc_work" && ar x "$talloc_deb")
    local talloc_data
    talloc_data="$(find "$talloc_work" -maxdepth 1 -name 'data.tar.*' | head -n1)"
    local talloc_files="$talloc_work/files"
    mkdir -p "$talloc_files"
    tar -xf "$talloc_data" -C "$talloc_files"
    local talloc_so
    talloc_so="$(find "$talloc_files" -type f -name 'libtalloc.so.*' | head -n1)"
    if [ -z "$talloc_so" ]; then
        echo "ERROR: Missing libtalloc.so.* in $talloc_deb" >&2
        find "$talloc_files" >&2
        exit 1
    fi
    echo "   talloc real file: $(basename "$talloc_so")"
    cp "$talloc_so" "$out_dir/libtalloc.so"
    chmod 0755 "$out_dir/libtalloc.so"

    local shmem_work="$TMP_DIR/shmem-${termux_arch}"
    mkdir -p "$shmem_work"
    (cd "$shmem_work" && ar x "$shmem_deb")
    local shmem_data
    shmem_data="$(find "$shmem_work" -maxdepth 1 -name 'data.tar.*' | head -n1)"
    local shmem_files="$shmem_work/files"
    mkdir -p "$shmem_files"
    tar -xf "$shmem_data" -C "$shmem_files"
    local shmem_so
    shmem_so="$(find "$shmem_files" -type f -name 'libandroid-shmem.so*' | head -n1)"
    if [ -n "$shmem_so" ]; then
        echo "   shmem real file: $(basename "$shmem_so")"
        cp "$shmem_so" "$out_dir/libandroid-shmem.so"
        chmod 0755 "$out_dir/libandroid-shmem.so"
    fi

    echo "==> DT_NEEDED for $android_abi/libproot.so:"
    readelf -d "$out_dir/libproot.so" | grep NEEDED || true
    echo "==> DT_NEEDED for $android_abi/libtalloc.so:"
    readelf -d "$out_dir/libtalloc.so" | grep NEEDED || true
    if [ -f "$out_dir/libandroid-shmem.so" ]; then
        echo "==> DT_NEEDED for $android_abi/libandroid-shmem.so:"
        readelf -d "$out_dir/libandroid-shmem.so" | grep NEEDED || true
    fi
    echo "==> Contents of $out_dir:"
    ls -lh "$out_dir"
    echo "==> SHA256:"
    sha256sum "$out_dir"/*
}

fetch_and_install_abi aarch64 arm64-v8a
fetch_and_install_abi x86_64 x86_64
echo "==> Done."

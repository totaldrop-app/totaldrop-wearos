#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The TotalDrop Contributors
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Isolated Wear OS build recipe for arm64-v8a (aarch64-linux-android, API 34+, 16 KB ELF).

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MODULE_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
RUST_TARGET="aarch64-linux-android"
ANDROID_ABI="arm64-v8a"
API_LEVEL="${ANDROID_API_LEVEL:-34}"

RUST_ONLY=0
BUILD_BUNDLE=0
for arg in "$@"; do
    case "$arg" in
        --rust-only) RUST_ONLY=1 ;;
        --bundle) BUILD_BUNDLE=1 ;;
        *)
            echo "Unknown argument: $arg" >&2
            exit 2
            ;;
    esac
done

resolve_ndk() {
    for candidate in "${ANDROID_NDK_HOME:-}" "${ANDROID_NDK_LATEST_HOME:-}" "${ANDROID_NDK_ROOT:-}"; do
        if [[ -n "${candidate}" && -d "${candidate}" ]]; then
            printf '%s\n' "${candidate}"
            return 0
        fi
    done
    local sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
    if [[ -n "${sdk}" && -d "${sdk}/ndk" ]]; then
        local latest
        latest="$(find "${sdk}/ndk" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)"
        if [[ -n "${latest}" ]]; then
            printf '%s\n' "${latest}"
            return 0
        fi
    fi
    echo "Error: ANDROID_NDK_HOME (or ANDROID_SDK_ROOT/ndk/<version>) is not set." >&2
    exit 1
}

NDK_DIR="$(resolve_ndk)"
case "$(uname -s)-$(uname -m)" in
    Linux-x86_64) HOST_TAG="linux-x86_64" ;;
    Darwin-arm64|Darwin-x86_64) HOST_TAG="darwin-x86_64" ;;
    *)
        echo "Unsupported NDK host platform: $(uname -s)-$(uname -m)" >&2
        exit 1
        ;;
esac

TOOLCHAIN_BIN="${NDK_DIR}/toolchains/llvm/prebuilt/${HOST_TAG}/bin"
CLANG_BIN="${TOOLCHAIN_BIN}/aarch64-linux-android${API_LEVEL}-clang"
CLANGXX_BIN="${TOOLCHAIN_BIN}/aarch64-linux-android${API_LEVEL}-clang++"
AR_BIN="${TOOLCHAIN_BIN}/llvm-ar"
RANLIB_BIN="${TOOLCHAIN_BIN}/llvm-ranlib"
READELF_BIN="${TOOLCHAIN_BIN}/llvm-readelf"

[[ -x "${CLANG_BIN}" ]] || { echo "Error: missing NDK Clang wrapper ${CLANG_BIN}" >&2; exit 1; }

WORK_DIR="${SCRIPT_DIR}/work"
OUT_DIR="${SCRIPT_DIR}/out"
JNI_OUT="${OUT_DIR}/jniLibs/${ANDROID_ABI}"
mkdir -p "${WORK_DIR}/libgcc_workaround" "${JNI_OUT}"
printf 'INPUT(-lunwind)\n' > "${WORK_DIR}/libgcc_workaround/libgcc.a"

export PATH="${TOOLCHAIN_BIN}:${PATH}"
export CC_aarch64_linux_android="${CLANG_BIN}"
export CXX_aarch64_linux_android="${CLANGXX_BIN}"
export AR_aarch64_linux_android="${AR_BIN}"
export RANLIB_aarch64_linux_android="${RANLIB_BIN}"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="${CLANG_BIN}"
export CARGO_ENCODED_RUSTFLAGS="-L$(printf '\x1f')${WORK_DIR}/libgcc_workaround$(printf '\x1f')-C$(printf '\x1f')link-arg=-Wl,--hash-style=both$(printf '\x1f')-C$(printf '\x1f')link-arg=-Wl,-z,max-page-size=16384$(printf '\x1f')-C$(printf '\x1f')link-arg=-Wl,-z,common-page-size=16384$(printf '\x1f')-C$(printf '\x1f')link-arg=-Wl,--build-id=sha1"

echo "==> [wearos/arm64-v8a] Building audited Rust JNI bridge (${RUST_TARGET}) with 16 KB ELF alignment..."
(
    cd "${MODULE_ROOT}"
    RUSTUP_TOOLCHAIN=stable cargo build \
        --locked \
        --release \
        -p totaldrop-wear-jni \
        --target "${RUST_TARGET}" \
        --config "${SCRIPT_DIR}/cargo-config.toml"
)

BUILT_SO="${MODULE_ROOT}/target/${RUST_TARGET}/release/libtotaldrop_wear_jni.so"
cp -f "${BUILT_SO}" "${JNI_OUT}/libtotaldrop_wear_jni.so"

if [[ -x "${READELF_BIN}" ]]; then
    echo "==> [wearos/arm64-v8a] Verifying 16 KB ELF PT_LOAD alignment..."
    LOAD_ALIGNS="$("${READELF_BIN}" -lW "${JNI_OUT}/libtotaldrop_wear_jni.so" | awk '$1 == "LOAD" { print $NF }')"
    [[ -n "${LOAD_ALIGNS}" ]] || { echo "Error: no PT_LOAD segments found!" >&2; exit 1; }
    for align in ${LOAD_ALIGNS}; do
        bytes=$((align))
        if (( bytes < 16384 || bytes % 16384 != 0 )); then
            echo "Error: PT_LOAD alignment ${align} (${bytes} B) < 16 KB!" >&2
            exit 1
        fi
    done
fi

mkdir -p "${MODULE_ROOT}/ui-wear-os/src/main/jniLibs/${ANDROID_ABI}"
cp -f "${JNI_OUT}/libtotaldrop_wear_jni.so" "${MODULE_ROOT}/ui-wear-os/src/main/jniLibs/${ANDROID_ABI}/libtotaldrop_wear_jni.so"

if [[ "${RUST_ONLY}" -eq 0 ]] && command -v gradle >/dev/null 2>&1; then
    (
        cd "${MODULE_ROOT}/ui-wear-os"
        gradle --no-daemon assembleRelease -PtargetAbi="${ANDROID_ABI}"
        find build/outputs/apk/release -name "*${ANDROID_ABI}*.apk" -exec \
            cp -f {} "${OUT_DIR}/TotalDrop-wearos-${ANDROID_ABI}.apk" \;
        if [[ "${BUILD_BUNDLE}" -eq 1 ]]; then
            gradle --no-daemon bundleRelease
            cp -f build/outputs/bundle/release/ui-wear-os-release.aab \
                "${OUT_DIR}/TotalDrop-wearos-play-universal.aab"
        fi
    )
fi

(
    cd "${OUT_DIR}"
    find . -maxdepth 3 -type f \( -name '*.so' -o -name '*.apk' -o -name '*.aab' \) -print0 \
        | sort -z \
        | xargs -0 sha256sum > SHA256SUMS
)
echo "==> [wearos/arm64-v8a] Build complete. Artifacts and SHA256SUMS written to ${OUT_DIR}"

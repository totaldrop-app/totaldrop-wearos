#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The TotalDrop Contributors
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Isolated Wear OS build recipe for armeabi-v7a (armv7-linux-androideabi, API 34+, NEON).

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MODULE_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
RUST_TARGET="armv7-linux-androideabi"
ANDROID_ABI="armeabi-v7a"
API_LEVEL="${ANDROID_API_LEVEL:-34}"

RUST_ONLY=0
for arg in "$@"; do
    case "$arg" in
        --rust-only) RUST_ONLY=1 ;;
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
CLANG_BIN="${TOOLCHAIN_BIN}/armv7a-linux-androideabi${API_LEVEL}-clang"
CLANGXX_BIN="${TOOLCHAIN_BIN}/armv7a-linux-androideabi${API_LEVEL}-clang++"
AR_BIN="${TOOLCHAIN_BIN}/llvm-ar"
RANLIB_BIN="${TOOLCHAIN_BIN}/llvm-ranlib"

[[ -x "${CLANG_BIN}" ]] || { echo "Error: missing NDK Clang wrapper ${CLANG_BIN}" >&2; exit 1; }

WORK_DIR="${SCRIPT_DIR}/work"
OUT_DIR="${SCRIPT_DIR}/out"
JNI_OUT="${OUT_DIR}/jniLibs/${ANDROID_ABI}"
mkdir -p "${WORK_DIR}/libgcc_workaround" "${JNI_OUT}"
printf 'INPUT(-lunwind)\n' > "${WORK_DIR}/libgcc_workaround/libgcc.a"

export PATH="${TOOLCHAIN_BIN}:${PATH}"
export CC_armv7_linux_androideabi="${CLANG_BIN}"
export CXX_armv7_linux_androideabi="${CLANGXX_BIN}"
export AR_armv7_linux_androideabi="${AR_BIN}"
export RANLIB_armv7_linux_androideabi="${RANLIB_BIN}"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="${CLANG_BIN}"
export CARGO_ENCODED_RUSTFLAGS="-L$(printf '\x1f')${WORK_DIR}/libgcc_workaround$(printf '\x1f')-C$(printf '\x1f')link-arg=-Wl,--hash-style=both$(printf '\x1f')-C$(printf '\x1f')link-arg=-Wl,--build-id=sha1$(printf '\x1f')-C$(printf '\x1f')target-feature=+v7,+thumb-mode,+neon"

echo "==> [wearos/armeabi-v7a] Building audited Rust JNI bridge (${RUST_TARGET})..."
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

mkdir -p "${MODULE_ROOT}/ui-wear-os/src/main/jniLibs/${ANDROID_ABI}"
cp -f "${JNI_OUT}/libtotaldrop_wear_jni.so" "${MODULE_ROOT}/ui-wear-os/src/main/jniLibs/${ANDROID_ABI}/libtotaldrop_wear_jni.so"

if [[ "${RUST_ONLY}" -eq 0 ]] && command -v gradle >/dev/null 2>&1; then
    (
        cd "${MODULE_ROOT}/ui-wear-os"
        gradle --no-daemon assembleRelease -PtargetAbi="${ANDROID_ABI}"
        find build/outputs/apk/release -name "*${ANDROID_ABI}*.apk" -exec \
            cp -f {} "${OUT_DIR}/TotalDrop-wearos-${ANDROID_ABI}.apk" \;
    )
fi

(
    cd "${OUT_DIR}"
    find . -maxdepth 3 -type f \( -name '*.so' -o -name '*.apk' \) -print0 \
        | sort -z \
        | xargs -0 sha256sum > SHA256SUMS
)
echo "==> [wearos/armeabi-v7a] Build complete. Artifacts and SHA256SUMS written to ${OUT_DIR}"

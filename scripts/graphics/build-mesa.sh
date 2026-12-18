#!/usr/bin/env bash
# Adapted from whitebelyash/mesa-unified@1f46bee912 (build-android/build.sh + build_arm64.sh)
# and JulioFerrero/pocket-foundry (runtime/mesa/build-mesa.sh).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
MESA_SRC="${1:?usage: build-mesa.sh <mesa-src-dir> <out-dir>}"
OUT_DIR="$(mkdir -p "${2:?usage: build-mesa.sh <mesa-src-dir> <out-dir>}" && cd "$2" && pwd)"
PATCH_DIR="$REPO_ROOT/patches/mesa"

: "${ANDROID_NDK_HOME:?ANDROID_NDK_HOME must be set}"
export TARGET_TRIPLE=aarch64-linux-android29
export MESON_CPU_FAMILY=aarch64
export MESON_CPU=armv8
export MATRIX_ARCH=arm64
if command -v ccache >/dev/null 2>&1; then
    export CCACHE_ENTRY="'ccache', "
else
    export CCACHE_ENTRY=""
fi

echo "Will use NDK at ${ANDROID_NDK_HOME}"
echo "Arch: ${MATRIX_ARCH} (${TARGET_TRIPLE})"

cd "$MESA_SRC"
if [ ! -f .fa_patches_applied ]; then
    for p in "$PATCH_DIR"/*.patch; do
        echo "Applying $(basename "$p")"
        patch -p1 --forward --fuzz=0 --batch < "$p"
    done
    touch .fa_patches_applied
fi

WORK_DIR="$MESA_SRC/build-android-work"
PREFIX_DIR="${TMPDIR:-/tmp}/zink-${MATRIX_ARCH}"
rm -rf "$WORK_DIR" "$PREFIX_DIR"
mkdir -p "$WORK_DIR"
envsubst < "$SCRIPT_DIR/mesa-android.crossfile" > "$WORK_DIR/build-crossfile"

echo "Begin building Mesa"
meson setup "$WORK_DIR/build" "$MESA_SRC" \
    --prefix="$PREFIX_DIR" \
    --libdir=lib \
    --cross-file "$WORK_DIR/build-crossfile" \
    -Dplatforms=android \
    -Dbuildtype=release \
    -Db_ndebug=true \
    -Dstrip=true \
    -Dplatform-sdk-version=29 \
    -Dandroid-stub=true \
    -Dxlib-lease=disabled \
    -Degl=enabled \
    -Dgbm=disabled \
    -Dglx=disabled \
    -Dgles1=disabled \
    -Dgles2=disabled \
    -Dopengl=true \
    -Degl-lib-suffix=_mesa \
    -Dandroid-libbacktrace=disabled \
    -Dvulkan-drivers= \
    -Dfreedreno-kmds=kgsl \
    -Dgallium-drivers=zink,freedreno \
    -Dllvm=disabled \
    -Dgallium-va=disabled \
    -Dgallium-rusticl=false \
    -Dteflon=false \
    -Dvulkan-layers= \
    -Dtools= \
    -Dbuild-tests=false \
    -Dhtml-docs=disabled \
    -Dvalgrind=disabled \
    -Dlibunwind=disabled \
    -Dlmsensors=disabled \
    -Dspirv-tools=disabled \
    -Dallow-fallback-for=libdrm \
    -Dlibdrm:default_library=static

ninja -C "$WORK_DIR/build" install

cp -L "$PREFIX_DIR/lib/libEGL_mesa.so" "$OUT_DIR/libEGL_mesa.so"
cp -L "$PREFIX_DIR/lib/libgallium_dri.so" "$OUT_DIR/libgallium_dri.so"
ls -la "$OUT_DIR/libEGL_mesa.so" "$OUT_DIR/libgallium_dri.so"

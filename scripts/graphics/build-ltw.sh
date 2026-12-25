#!/usr/bin/env bash
# Adapted from JulioFerrero/pocket-foundry-drivers (build/ltw/build.sh),
# invoking MojoLauncher/LTW's unmodified ltw/src/main/tinywrapper/CMakeLists.txt via Android NDK.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
LTW_SRC="${1:?usage: build-ltw.sh <ltw-src-dir> <out-dir>}"
OUT_DIR="$(mkdir -p "${2:?usage: build-ltw.sh <ltw-src-dir> <out-dir>}" && cd "$2" && pwd)"
PATCH_DIR="$REPO_ROOT/patches/ltw"

: "${ANDROID_NDK_HOME:?ANDROID_NDK_HOME must be set}"
STRIP="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"

patches="shader-source-pieces bool-vector-from-one-bool bc-read-back index-trees-only-for-outputs discard-new-storage vector-comparisons sampler-lod-bias mali-no-timer-query"
cd "$LTW_SRC"
if [ ! -f .fa_patches_applied ]; then
    for p in $patches; do
        echo "Applying ltw-${p}.patch"
        patch -p1 --forward --fuzz=0 --batch < "$PATCH_DIR/ltw-${p}.patch"
    done
    touch .fa_patches_applied
fi

CCACHE_ARGS=()
if command -v ccache >/dev/null 2>&1; then
    CCACHE_ARGS=(-DCMAKE_C_COMPILER_LAUNCHER=ccache -DCMAKE_CXX_COMPILER_LAUNCHER=ccache)
fi

cd "$LTW_SRC/ltw/src/main/tinywrapper"
rm -rf build
cmake -S . -B build -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a \
    -DANDROID_PLATFORM=android-29 \
    -DCMAKE_C_FLAGS="-DHAVE_TIMESPEC_GET" \
    -DCMAKE_CXX_FLAGS="-DHAVE_TIMESPEC_GET" \
    -DANDROID_STL=c++_static \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_SHARED_LINKER_FLAGS="-Wl,-z,max-page-size=16384" \
    "${CCACHE_ARGS[@]}"

ninja -C build
cp build/libltw.so "$OUT_DIR/libltw.so"
"$STRIP" --strip-unneeded "$OUT_DIR/libltw.so"
ls -la "$OUT_DIR/libltw.so"

#!/usr/bin/env bash
# Adapted from JulioFerrero/pocket-foundry (runtime/hybris/build-hybris.sh lines 62-77),
# using KhronosGroup/Vulkan-ExtensionLayer's upstream version map and Mesa's Vulkan headers.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
LAYER_SRC="${1:?usage: build-timeline.sh <vel-src-dir> <mesa-src-dir> <out-dir>}"
MESA_SRC="${2:?usage: build-timeline.sh <vel-src-dir> <mesa-src-dir> <out-dir>}"
OUT_DIR="$(mkdir -p "${3:?usage: build-timeline.sh <vel-src-dir> <mesa-src-dir> <out-dir>}" && cd "$3" && pwd)"
PATCH_DIR="$REPO_ROOT/patches/timeline"

: "${ANDROID_NDK_HOME:?ANDROID_NDK_HOME must be set}"
BIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
CC="$BIN/aarch64-linux-android29-clang"
CXX="$BIN/aarch64-linux-android29-clang++"
STRIP="$BIN/llvm-strip"

cd "$LAYER_SRC"
if [ ! -f .fa_patches_applied ]; then
    for p in "$PATCH_DIR"/*.patch; do
        echo "Applying $(basename "$p")"
        patch -p1 --forward --fuzz=0 --batch < "$p"
    done
    touch .fa_patches_applied
fi

cd "$LAYER_SRC/layers"
flags="-O2 -fPIC -DNDEBUG -I. -I../utils -I$MESA_SRC/include"
"$CC" $flags -c timeline_semaphore.c -o timeline_semaphore.o
"$CXX" $flags -fno-exceptions -c hash_table.cpp -o hash_table.o
layer="libVkLayer_khronos_timeline_semaphore.so"
"$CXX" -shared -o "$OUT_DIR/$layer" timeline_semaphore.o hash_table.o \
    -static-libstdc++ \
    -Wl,--version-script=libVkLayer_khronos_timeline_semaphore.map \
    -Wl,-z,max-page-size=16384 \
    -Wl,-soname,"$layer" \
    -llog
"$STRIP" --strip-unneeded "$OUT_DIR/$layer"
ls -la "$OUT_DIR/$layer"

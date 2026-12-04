#!/bin/sh
# Build the two small libraries that are part of Limbo itself (not upstream):
#
#   libvulkan_hal_shim.so  ICD entry points in front of an imported HAL driver
#   libgpu_probe.so        queries a driver's Vulkan version / extensions
#
# Both share shim/driver_loader.c, which preloads the platform libraries a HAL
# driver links against (libcutils.so, libhardware.so).
#
#   NDK_ROOT=/path/to/ndk ./build-shim.sh
set -eu

JNI_ROOT=$(cd "$(dirname "$0")" && pwd)
OUT="$JNI_ROOT/../libs/arm64-v8a"

if [ -n "${NDK_ROOT:-}" ]; then
    NDK=$NDK_ROOT
else
    NDK=$("$JNI_ROOT/build-qemu.sh" --print-ndk 2>/dev/null | tail -n 1)
fi
[ -n "$NDK" ] && [ -d "$NDK" ] || { echo "error: NDK not found; set NDK_ROOT" >&2; exit 1; }

case "$(uname -s)" in
    Darwin) NDK_HOST=darwin-x86_64 ;;
    *)      NDK_HOST=linux-x86_64 ;;
esac
CC="$NDK/toolchains/llvm/prebuilt/$NDK_HOST/bin/aarch64-linux-android29-clang"
[ -x "$CC" ] || { echo "error: compiler not found: $CC" >&2; exit 1; }

mkdir -p "$OUT"

"$CC" -shared -fPIC -O2 -Wall -Wextra -Wno-unused-parameter \
    -o "$OUT/libvulkan_hal_shim.so" \
    "$JNI_ROOT/shim/vulkan_hal_shim.c" "$JNI_ROOT/shim/driver_loader.c" \
    -ldl -llog

"$CC" -shared -fPIC -O2 -Wall -Wextra \
    -o "$OUT/libgpu_probe.so" \
    "$JNI_ROOT/shim/driver_probe.c" "$JNI_ROOT/shim/driver_loader.c" \
    -ldl -llog

echo "shims rebuilt in $OUT"

#!/bin/sh
# ---------------------------------------------------------------------------
# Build the Vulkan / D3D translation stack that ships in the APK:
#
#   ./build-renderer.sh dxvk     libdxvk_d3d9.so, libdxvk_d3d11.so, libdxvk_dxgi.so
#   ./build-renderer.sh mesa     libdrm.so + libvulkan_freedreno.so (Turnip)
#   ./build-renderer.sh loader   libvulkan_limbo.so (bundled Khronos loader)
#   ./build-renderer.sh lavapipe libvulkan_lvp.so (software Vulkan, llvmpipe)
#   ./build-renderer.sh all      dxvk + mesa + loader (not lavapipe)
#
# Requirements: NDK r28 (or NDK_ROOT), meson, ninja, cmake, patchelf, curl.
# Upstream sources are fetched into downloads/src/ (git-ignored) and patched
# only through patches/; nothing under those trees is edited by hand.
#
# The GitHub mirror is configurable:
#   GITHUB_MIRROR=https://gh-proxy.com ./build-renderer.sh all
# Set GITHUB_MIRROR= to download from github.com directly.
# ---------------------------------------------------------------------------
set -eu

JNI_ROOT=$(cd "$(dirname "$0")" && pwd)
SRC_PARENT="$JNI_ROOT/downloads"
SRC="$SRC_PARENT/src"
DL="$SRC_PARENT"
PATCHES="$JNI_ROOT/patches"
OUT="$JNI_ROOT/../libs/arm64-v8a"

API=29
GITHUB_MIRROR=${GITHUB_MIRROR-https://gh-proxy.com}

DXVK_VERSION=3.2.0
DXVK_TAG=v3.2
MESA_VERSION=26.2.5
LIBDRM_VERSION=2.4.124
VK_VERSION=1.4.321
LLVM_VERSION=18.1.8

DXVK_URL="https://github.com/doitsujin/dxvk/archive/refs/tags/v${DXVK_VERSION}.tar.gz"
MESA_URL="https://archive.mesa3d.org/mesa-${MESA_VERSION}.tar.xz"
LIBDRM_URL="https://dri.freedesktop.org/libdrm/libdrm-${LIBDRM_VERSION}.tar.xz"
VK_HEADERS_URL="https://github.com/KhronosGroup/Vulkan-Headers/archive/refs/tags/v${VK_VERSION}.tar.gz"
VK_LOADER_URL="https://github.com/KhronosGroup/Vulkan-Loader/archive/refs/tags/v${VK_VERSION}.tar.gz"
LLVM_URL="https://github.com/llvm/llvm-project/releases/download/llvmorg-${LLVM_VERSION}/llvm-${LLVM_VERSION}.src.tar.xz"

# Modules of the top-level cmake/ directory.  The release tarball only ships
# llvm/, so these are missing and CMake refuses to configure without them.
LLVM_CMAKE_MODULES="
CMakePolicy.cmake
EnableLanguageNolink.cmake
ExtendPath.cmake
FindGRPC.cmake
FindPrefixFromConfig.cmake
GNUInstallPackageDir.cmake
GetClangResourceDir.cmake
HandleCompilerRT.cmake
HandleOutOfTreeLLVM.cmake
LLVMCheckCompilerLinkerFlag.cmake
SetPlatformToolchainTools.cmake
SortSubset.cmake
"

say()  { printf '%s\n' "$*"; }
die()  { printf 'error: %s\n' "$*" >&2; exit 1; }

usage() {
    cat <<'EOF'
Build the Vulkan / D3D translation stack that ships in the APK:

  ./build-renderer.sh dxvk     libdxvk_d3d9.so, libdxvk_d3d11.so, libdxvk_dxgi.so
  ./build-renderer.sh mesa     libdrm.so + libvulkan_freedreno.so (Turnip)
  ./build-renderer.sh loader   libvulkan_limbo.so (bundled Khronos loader)
  ./build-renderer.sh lavapipe libvulkan_lvp.so (software Vulkan, llvmpipe)
  ./build-renderer.sh all      dxvk + mesa + loader (not lavapipe)

Requirements: NDK r28 (or NDK_ROOT), meson, ninja, cmake, patchelf, curl.
Upstream sources are fetched into downloads/src/ (git-ignored) and patched
only through patches/; nothing under those trees is edited by hand.

The GitHub mirror is configurable and defaults to https://gh-proxy.com:
  GITHUB_MIRROR=https://gh-proxy.com ./build-renderer.sh all
  GITHUB_MIRROR= ./build-renderer.sh all          # github.com directly
EOF
    exit 0
}

resolve_ndk() {
    if [ -n "${NDK_ROOT:-}" ]; then
        printf '%s\n' "$NDK_ROOT"
        return
    fi
    "$JNI_ROOT/build-qemu.sh" --print-ndk 2>/dev/null | tail -n 1
}

NDK=$(resolve_ndk)
[ -n "$NDK" ] && [ -d "$NDK" ] || die "NDK not found; set NDK_ROOT"
case "$(uname -s)" in
    Darwin) NDK_HOST=darwin-x86_64 ;;
    *)      NDK_HOST=linux-x86_64 ;;
esac
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$NDK_HOST"
CC="$TOOLCHAIN/bin/aarch64-linux-android${API}-clang"
CXX="$TOOLCHAIN/bin/aarch64-linux-android${API}-clang++"
[ -x "$CC" ] || die "compiler not found: $CC"

for tool in meson ninja cmake patchelf curl tar; do
    command -v "$tool" >/dev/null 2>&1 || die "missing tool: $tool"
done

mkdir -p "$SRC" "$OUT"

# ---------------------------------------------------------------------------
# Sources
# ---------------------------------------------------------------------------

mirror_url() {
    case "$1" in
        https://github.com/*)
            if [ -n "$GITHUB_MIRROR" ]; then
                printf '%s/%s\n' "$GITHUB_MIRROR" "$1"
            else
                printf '%s\n' "$1"
            fi
            ;;
        *) printf '%s\n' "$1" ;;
    esac
}

fetch() {
    url=$1
    file=$2
    [ -f "$DL/$file" ] && return 0
    url=$(mirror_url "$url")
    say "downloading $file"
    # Large archives (Mesa is ~68 MB) are resumed rather than restarted, and
    # the timeout is per attempt, not for the whole download.
    if ! curl -fL -sS --retry 3 --connect-timeout 20 --max-time 3600 -C - \
            -o "$DL/$file.part" "$url"; then
        rm -f "$DL/$file.part"
        die "could not download $file
  put it at: $DL/$file
  upstream:  $url"
    fi
    mv "$DL/$file.part" "$DL/$file"
}

extract() {
    archive=$1
    dest=$2
    [ -d "$dest" ] && return 0
    [ -f "$DL/$archive" ] || die "missing $DL/$archive"
    say "extracting $archive -> ${dest##*/}"
    tmp=$(mktemp -d)
    tar -xf "$DL/$archive" -C "$tmp"
    top=$(ls -1 "$tmp" | head -1)
    [ -n "$top" ] || die "empty archive: $archive"
    mv "$tmp/$top" "$dest"
    rmdir "$tmp"
}

apply_patch() {
    tree=$1
    file=$2
    [ -f "$file" ] || die "missing patch: $file"
    if patch -p1 -d "$tree" --dry-run -f -s < "$file" >/dev/null 2>&1; then
        say "applying ${file##*/}"
        patch -p1 -d "$tree" -s < "$file"
    elif patch -p1 -R -d "$tree" --dry-run -f -s < "$file" >/dev/null 2>&1; then
        say "${file##*/} already applied"
    else
        die "${file##*/} does not apply to $tree"
    fi
}

# ---------------------------------------------------------------------------
# Cross files
# ---------------------------------------------------------------------------

write_cross_simple() {
    out=$1
    cat > "$out" <<EOF
[binaries]
c = '$CC'
cpp = '$CXX'
ar = '$TOOLCHAIN/bin/llvm-ar'
strip = '$TOOLCHAIN/bin/llvm-strip'
pkg-config = '/usr/bin/pkg-config'

[properties]
needs_exe_wrapper = true

[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'aarch64'
endian = 'little'
EOF
}

write_cross_mesa() {
    out=$1
    pcdir=$2
    cat > "$out" <<EOF
[binaries]
c = '$CC'
cpp = '$CXX'
ar = '$TOOLCHAIN/bin/llvm-ar'
strip = '$TOOLCHAIN/bin/llvm-strip'
pkg-config = ['env', 'PKG_CONFIG_LIBDIR=$pcdir', '/usr/bin/pkg-config']

[properties]
needs_exe_wrapper = true
pkg_config_libdir = '$pcdir'

[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'aarch64'
endian = 'little'
EOF
}

write_cross_dxvk() {
    out=$1
    pcdir=$2
    cat > "$out" <<EOF
[binaries]
c = '$CC'
cpp = '$CXX'
ar = '$TOOLCHAIN/bin/llvm-ar'
strip = '$TOOLCHAIN/bin/llvm-strip'
pkg-config = ['env', 'PKG_CONFIG_LIBDIR=$pcdir', '/usr/bin/pkg-config']

[properties]
needs_exe_wrapper = true
pkg_config_libdir = '$pcdir'

[host_machine]
system = 'linux'
cpu_family = 'aarch64'
cpu = 'aarch64'
endian = 'little'
EOF
}

# ---------------------------------------------------------------------------
# DXVK (d3d9 / d3d11 / dxgi, dxvk-native)
# ---------------------------------------------------------------------------

build_dxvk() {
    tree="${DXVK_SRC:-$SRC/dxvk-$DXVK_VERSION}"
    if [ ! -d "$tree/.git" ]; then
        say "cloning DXVK $DXVK_VERSION (with submodules)"
        # Submodules are absolute github.com URLs, so rewrite them through the
        # mirror as well; otherwise a clone inside the mirror would still pull
        # the submodules directly from GitHub.
        if [ -n "$GITHUB_MIRROR" ]; then
            git -c "url.$GITHUB_MIRROR/https://github.com/.insteadOf=https://github.com/" \
                clone --depth 1 --branch "$DXVK_TAG" \
                --recurse-submodules --shallow-submodules \
                "$(mirror_url https://github.com/doitsujin/dxvk.git)" "$tree"
        else
            git clone --depth 1 --branch "$DXVK_TAG" \
                --recurse-submodules --shallow-submodules \
                https://github.com/doitsujin/dxvk.git "$tree"
        fi
    fi
    apply_patch "$tree" "$PATCHES/dxvk-3.2.0-android.patch"

    pcdir="$SRC/dxvk-pc"
    mkdir -p "$pcdir"
    cat > "$pcdir/sdl2.pc" <<EOF
prefix=$JNI_ROOT/SDL2
includedir=\${prefix}/include

Name: sdl2
Description: Simple DirectMedia Layer (headers only; loaded at runtime)
Version: 2.32.0
Cflags: -I\${includedir}
EOF

    write_cross_dxvk "$SRC/cross-dxvk.txt" "$pcdir"
    build="$tree/build-android"
    if [ ! -f "$build/build.ninja" ]; then
        rm -rf "$build"
        say "configuring DXVK $DXVK_VERSION"
        ( cd "$tree" && meson setup build-android \
            --cross-file "$SRC/cross-dxvk.txt" \
            --buildtype release --strip \
            -Dnative_sdl2=enabled -Dnative_glfw=disabled \
            -Dnative_sdl3=disabled -Dnative_xcb=disabled \
            -Dnative_wayland=disabled \
            -Denable_d3d8=false -Denable_d3d10=false \
            --force-fallback-for=libdisplay-info )
    fi
    say "building DXVK"
    ninja -C "$build"

    cp -L "$build/src/dxgi/libdxvk_dxgi.so" "$OUT/libdxvk_dxgi.so"
    cp -L "$build/src/d3d9/libdxvk_d3d9.so" "$OUT/libdxvk_d3d9.so"
    cp -L "$build/src/d3d11/libdxvk_d3d11.so" "$OUT/libdxvk_d3d11.so"

    # libdxvk_d3d11.so is linked against the versioned dxgi soname, but the
    # APK carries only the unversioned file.  Rewrite the NEEDED entry.
    if readelf -d "$OUT/libdxvk_d3d11.so" | grep -q 'libdxvk_dxgi.so.0'; then
        patchelf --replace-needed libdxvk_dxgi.so.0 libdxvk_dxgi.so \
            "$OUT/libdxvk_d3d11.so"
    fi
    say "DXVK done: $OUT/libdxvk_d3d9.so, libdxvk_d3d11.so, libdxvk_dxgi.so"
}

# ---------------------------------------------------------------------------
# libdrm + Mesa Turnip
# ---------------------------------------------------------------------------

build_libdrm() {
    tree="$SRC/libdrm-$LIBDRM_VERSION"
    fetch "$LIBDRM_URL" "libdrm-$LIBDRM_VERSION.tar.xz"
    extract "libdrm-$LIBDRM_VERSION.tar.xz" "$tree"

    write_cross_simple "$SRC/cross-libdrm.txt"
    build="$tree/build-android"
    if [ ! -f "$build/build.ninja" ]; then
        rm -rf "$build"
        say "configuring libdrm $LIBDRM_VERSION"
        ( cd "$tree" && meson setup build-android \
            --cross-file "$SRC/cross-libdrm.txt" \
            --buildtype release \
            --prefix "$SRC/libdrm-install" \
            -Dfreedreno=enabled -Dintel=disabled -Dradeon=disabled \
            -Damdgpu=disabled -Dnouveau=disabled -Dvmwgfx=disabled \
            -Dudev=false \
            -Dtests=false -Dman-pages=disabled -Dvalgrind=disabled )
    fi
    say "building libdrm"
    ninja -C "$build"
    ninja -C "$build" install
    cp -L "$SRC/libdrm-install/lib/libdrm.so" "$OUT/libdrm.so"
    "$TOOLCHAIN/bin/llvm-strip" --strip-unneeded "$OUT/libdrm.so"
    say "libdrm done: $OUT/libdrm.so"
}

build_mesa() {
    tree="$SRC/mesa-$MESA_VERSION"
    fetch "$MESA_URL" "mesa-$MESA_VERSION.tar.xz"
    extract "mesa-$MESA_VERSION.tar.xz" "$tree"
    apply_patch "$tree" "$PATCHES/mesa-26.2.5-turnip-android.patch"

    pcdir="$SRC/mesa-pc"
    mkdir -p "$pcdir"
    cat > "$pcdir/zlib.pc" <<EOF
prefix=$TOOLCHAIN/sysroot/usr
libdir=\${prefix}/lib/aarch64-linux-android/$API
includedir=\${prefix}/include

Name: zlib
Description: zlib in the NDK sysroot
Version: 1.3.1
Libs: -L\${libdir} -lz
Cflags: -I\${includedir}
EOF
    write_cross_mesa "$SRC/cross-mesa.txt" "$SRC/libdrm-install/lib/pkgconfig:$pcdir"
    build="$tree/build-android"
    if [ ! -f "$build/build.ninja" ]; then
        rm -rf "$build"
        say "configuring Mesa $MESA_VERSION (Turnip)"
        ( cd "$tree" && \
            meson setup build-android \
            --cross-file "$SRC/cross-mesa.txt" \
            --buildtype release \
            --wrap-mode=nodownload \
            -Dplatforms=android -Dandroid-stub=true -Dplatform-sdk-version="$API" \
            -Dvulkan-drivers=freedreno -Dgallium-drivers= \
            -Dglx=disabled -Degl=disabled -Dgles1=disabled -Dgles2=disabled \
            -Dopengl=false -Dgbm=disabled -Dllvm=disabled \
            -Dbuild-tests=false -Dvideo-codecs= -Dzstd=disabled \
            -Dspirv-tools=disabled -Dzlib=enabled -Dshader-cache=enabled \
            -Dfreedreno-kmds=kgsl,msm -Dandroid-strict=false )
    fi
    say "building Mesa Turnip"
    ninja -C "$build" src/freedreno/vulkan/libvulkan_freedreno.so
    cp -L "$build/src/freedreno/vulkan/libvulkan_freedreno.so" \
        "$OUT/libvulkan_freedreno.so"
    "$TOOLCHAIN/bin/llvm-strip" --strip-unneeded "$OUT/libvulkan_freedreno.so"

    # Turnip is C++ and links against the NDK's shared C++ runtime.
    cxx_rt="$TOOLCHAIN/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so"
    [ -f "$cxx_rt" ] && cp -L "$cxx_rt" "$OUT/libc++_shared.so"

    say "Turnip done: $OUT/libvulkan_freedreno.so"
}

# ---------------------------------------------------------------------------
# LLVM + lavapipe (software Vulkan, the "software rendering" switch)
#
# lavapipe is Mesa's CPU Vulkan driver; it needs LLVM's code generator, so a
# host-buildable copy of LLVM for AArch64 is built first.  The result is a
# self-contained libvulkan_lvp.so: LLVM is linked statically so the APK does
# not need to carry a 50 MB libLLVM.so.
# ---------------------------------------------------------------------------

write_cross_mesa_lvp() {
    out=$1
    pcdir=$2
    llvm_config=$3
    cat > "$out" <<EOF
[binaries]
c = '$CC'
cpp = '$CXX'
ar = '$TOOLCHAIN/bin/llvm-ar'
strip = '$TOOLCHAIN/bin/llvm-strip'
llvm-config = '$llvm_config'
pkg-config = ['env', 'PKG_CONFIG_LIBDIR=$pcdir', '/usr/bin/pkg-config']

[properties]
needs_exe_wrapper = true
pkg_config_libdir = '$pcdir'

[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'aarch64'
endian = 'little'
EOF
}

# Mesa asks llvm-config for --version/--components/--cppflags/--shared-mode/
# --libs/--libfiles.  The real llvm-config in the cross build is an arm64
# binary, so it cannot answer on the build host; this script reads the CMake
# export instead.
write_llvm_config() {
    out=$1
    build=$2
    src=$3
    mkdir -p "$(dirname "$out")"
    cat > "$out" <<'PYEOF'
#!/usr/bin/python3
import os
import sys

BUILD = "@BUILD@"
SOURCE = "@SOURCE@"
LIBDIR = os.path.join(BUILD, "lib")


def archives():
    return sorted(os.path.join(LIBDIR, name)
                  for name in os.listdir(LIBDIR)
                  if name.startswith("libLLVM") and name.endswith(".a"))


def components():
    names = {os.path.basename(path)[7:-2].lower() for path in archives()}
    names.update({"engine", "native", "all-targets", "all", "llvm"})
    return sorted(names)


out = []
want_libs = want_libfiles = want_components = want_flags = False
static = False
for arg in sys.argv[1:]:
    if arg == "--version":
        out.append("@VERSION@")
    elif arg == "--prefix":
        out.append(BUILD)
    elif arg == "--includedir":
        out.append(os.path.join(BUILD, "include"))
    elif arg == "--libdir":
        out.append(LIBDIR)
    elif arg == "--has-rtti":
        out.append("NO")
    elif arg == "--shared-mode":
        out.append("shared")
    elif arg in ("--cppflags", "--cxxflags"):
        want_flags = True
    elif arg == "--ldflags":
        out.append("-L" + LIBDIR)
    elif arg == "--libs":
        want_libs = True
    elif arg == "--libfiles":
        want_libfiles = True
    elif arg == "--components":
        want_components = True
    elif arg == "--link-static":
        static = True

if want_components:
    out.extend(components())
if want_flags:
    out.append("-I" + os.path.join(BUILD, "include"))
    out.append("-I" + os.path.join(SOURCE, "include"))
    out.extend(["-D__STDC_CONSTANT_MACROS", "-D__STDC_FORMAT_MACROS",
                "-D__STDC_LIMIT_MACROS"])
if want_libfiles or want_libs:
    if static:
        # Meson wraps the whole link line in --start-group already.
        out.extend(archives())
    else:
        out.append("-L" + LIBDIR)
        out.append("-lLLVM-18")

print("\n".join(out))
PYEOF
    sed -i -e "s|@BUILD@|$build|" -e "s|@SOURCE@|$src|" \
        -e "s|@VERSION@|$LLVM_VERSION|" "$out"
    chmod +x "$out"
}

build_llvm() {
    tree="$SRC/llvm-$LLVM_VERSION"
    fetch "$LLVM_URL" "llvm-$LLVM_VERSION.src.tar.xz"
    extract "llvm-$LLVM_VERSION.src.tar.xz" "$tree"

    moddir="$tree/cmake/modules"
    mkdir -p "$moddir"
    for module in $LLVM_CMAKE_MODULES; do
        [ -f "$moddir/$module" ] && continue
        url=$(mirror_url "https://raw.githubusercontent.com/llvm/llvm-project/llvmorg-$LLVM_VERSION/cmake/Modules/$module")
        curl -fsSL -o "$moddir/$module" "$url" || \
            die "could not download LLVM cmake module $module"
    done

    # The cross build needs a tablegen that runs on the build host.
    tablegen=""
    for candidate in llvm-tblgen llvm-tblgen-18 llvm-tblgen-19 llvm-tblgen-17; do
        if command -v "$candidate" >/dev/null 2>&1; then
            tablegen=$(command -v "$candidate")
            break
        fi
    done
    [ -n "$tablegen" ] || die "llvm-tblgen not found (install llvm-18 or newer)"

    build="$tree/build-android"
    if [ ! -f "$build/build.ninja" ]; then
        rm -rf "$build"
        say "configuring LLVM $LLVM_VERSION (AArch64 only, no tools)"
        cmake -S "$tree" -B "$build" -G Ninja \
            -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
            -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-"$API" \
            -DCMAKE_BUILD_TYPE=Release \
            -DLLVM_TARGETS_TO_BUILD=AArch64 \
            -DLLVM_ENABLE_PROJECTS= \
            -DLLVM_BUILD_LLVM_DYLIB=ON -DLLVM_LINK_LLVM_DYLIB=ON \
            -DLLVM_BUILD_TOOLS=OFF \
            -DLLVM_ENABLE_RTTI=OFF -DLLVM_ENABLE_ASSERTIONS=OFF \
            -DLLVM_INCLUDE_TESTS=OFF -DLLVM_INCLUDE_EXAMPLES=OFF \
            -DLLVM_INCLUDE_BENCHMARKS=OFF -DLLVM_INCLUDE_DOCS=OFF \
            -DLLVM_ENABLE_TERMINFO=OFF -DLLVM_ENABLE_ZLIB=OFF \
            -DLLVM_ENABLE_ZSTD=OFF -DLLVM_ENABLE_LIBXML2=OFF \
            -DLLVM_TABLEGEN="$tablegen"
    fi
    say "building LLVM (this takes a while)"
    ninja -C "$build" LLVM

    ln -sf libLLVM.so "$build/lib/libLLVM-18.so"
    write_llvm_config "$SRC/llvm-bin/llvm-config" "$build" "$tree"
    say "LLVM done: $build/lib/libLLVM.so"
}

build_lavapipe() {
    build_llvm

    tree="$SRC/mesa-$MESA_VERSION"
    if [ ! -d "$tree" ]; then
        fetch "$MESA_URL" "mesa-$MESA_VERSION.tar.xz"
        extract "mesa-$MESA_VERSION.tar.xz" "$tree"
        apply_patch "$tree" "$PATCHES/mesa-26.2.5-turnip-android.patch"
    fi
    apply_patch "$tree" "$PATCHES/mesa-26.2.5-lavapipe-android.patch"

    write_cross_mesa_lvp "$SRC/cross-mesa-lvp.txt" \
        "$SRC/libdrm-install/lib/pkgconfig" "$SRC/llvm-bin/llvm-config"

    build="$tree/build-android-lvp-static"
    if [ ! -f "$build/build.ninja" ]; then
        rm -rf "$build"
        say "configuring Mesa $MESA_VERSION (lavapipe)"
        ( cd "$tree" && PATH="$SRC/llvm-bin:$PATH" \
            meson setup build-android-lvp-static \
            --cross-file "$SRC/cross-mesa-lvp.txt" \
            --buildtype release \
            -Dcpp_rtti=false \
            -Dplatforms=android -Dandroid-stub=true -Dplatform-sdk-version="$API" \
            -Dvulkan-drivers=swrast -Dgallium-drivers= \
            -Dllvm=enabled -Dshared-llvm=disabled \
            -Dglx=disabled -Degl=disabled -Dgles1=disabled -Dgles2=disabled \
            -Dopengl=false -Dgbm=disabled \
            -Dbuild-tests=false -Dvideo-codecs= -Dzstd=disabled -Dzlib=disabled \
            -Dshader-cache=disabled -Dspirv-tools=disabled \
            -Dandroid-strict=false )
    fi
    say "building Mesa lavapipe (LLVM is linked in, this takes a while)"
    ninja -C "$build" src/gallium/targets/lavapipe/libvulkan_lvp.so

    cp -L "$build/src/gallium/targets/lavapipe/libvulkan_lvp.so" \
        "$OUT/libvulkan_lvp.so"
    "$TOOLCHAIN/bin/llvm-strip" --strip-unneeded "$OUT/libvulkan_lvp.so"
    say "lavapipe done: $OUT/libvulkan_lvp.so"
}

# ---------------------------------------------------------------------------
# Vulkan-Headers + Vulkan-Loader
# ---------------------------------------------------------------------------

build_loader() {
    headers="$SRC/Vulkan-Headers-$VK_VERSION"
    fetch "$VK_HEADERS_URL" "Vulkan-Headers-$VK_VERSION.tar.gz"
    extract "Vulkan-Headers-$VK_VERSION.tar.gz" "$headers"
    if [ ! -f "$SRC/vkheaders-install/include/vulkan/vulkan.h" ]; then
        say "installing Vulkan-Headers $VK_VERSION"
        cmake -S "$headers" -B "$headers/build-host" \
            -G Ninja \
            -DCMAKE_INSTALL_PREFIX="$SRC/vkheaders-install" \
            -DVULKAN_HEADERS_ENABLE_TESTS=OFF \
            -DVULKAN_HEADERS_ENABLE_MODULE=OFF >/dev/null
        cmake --install "$headers/build-host" >/dev/null
    fi

    tree="$SRC/Vulkan-Loader-$VK_VERSION"
    fetch "$VK_LOADER_URL" "Vulkan-Loader-$VK_VERSION.tar.gz"
    extract "Vulkan-Loader-$VK_VERSION.tar.gz" "$tree"
    apply_patch "$tree" "$PATCHES/vulkan-loader-1.4.321-android.patch"

    build="$tree/build-android"
    if [ ! -d "$build" ]; then
        say "configuring Vulkan-Loader $VK_VERSION"
        cmake -S "$tree" -B "$build" -G Ninja \
            -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
            -DANDROID_ABI=arm64-v8a \
            -DANDROID_PLATFORM=android-"$API" \
            -DCMAKE_BUILD_TYPE=Release \
            -DBUILD_TESTS=OFF \
            -DBUILD_WSI_XCB_SUPPORT=OFF \
            -DBUILD_WSI_XLIB_SUPPORT=OFF \
            -DBUILD_WSI_WAYLAND_SUPPORT=OFF \
            -DVULKAN_HEADERS_INSTALL_DIR="$SRC/vkheaders-install"
    fi
    say "building Vulkan-Loader"
    cmake --build "$build" --parallel

    cp -L "$build/loader/libvulkan.so" "$OUT/libvulkan_limbo.so"
    # The bundle must not be mistaken for the platform loader.
    patchelf --set-soname libvulkan_limbo.so "$OUT/libvulkan_limbo.so"
    say "loader done: $OUT/libvulkan_limbo.so"
}

# ---------------------------------------------------------------------------

case "${1:-all}" in
    dxvk)     build_dxvk ;;
    mesa)     build_libdrm; build_mesa ;;
    loader)   build_loader ;;
    lavapipe) build_libdrm; build_lavapipe ;;
    all)      build_dxvk; build_libdrm; build_mesa; build_loader ;;
    -h|--help|help) usage ;;
    *)        usage ;;
esac

say ""
say "outputs in $OUT:"
ls -la "$OUT"/libdxvk_d3d9.so "$OUT"/libdxvk_d3d11.so \
    "$OUT"/libdxvk_dxgi.so "$OUT"/libvulkan_freedreno.so \
    "$OUT"/libdrm.so "$OUT"/libvulkan_limbo.so \
    "$OUT"/libvulkan_lvp.so 2>/dev/null || true

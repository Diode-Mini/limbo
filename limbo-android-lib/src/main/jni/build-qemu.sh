#!/bin/sh
# ---------------------------------------------------------------------------
# Reproducible build of the QEMU binaries that Limbo Arc ships:
#
#   libqemu-system-x86_64.so      <- QEMU 11.1.3   (default backend)
#   libqemu291-system-x86_64.so   <- QEMU 2.9.1    (legacy backend, "2.9.1")
#   libqemuimg.so                 <- QEMU 11.1.3   (qemu-img, tools only, PIE)
#
# All three are plain upstream tarballs plus the patch files kept in patches/.
# Nothing is edited by hand: if a patch does not apply, this script fails
# instead of silently building a tree nobody can reproduce.
#
# Usage
#   ./build-qemu.sh 11.1.3            fetch if needed, patch, configure, build
#   ./build-qemu.sh 2.9.1             same, for the legacy backend
#   ./build-qemu.sh qemu-img          build the disk-image tool only
#   ./build-qemu.sh 11.1.3 --fetch    only materialise + patch the source tree
#   ./build-qemu.sh 11.1.3 --clean    remove the build directory
#   ./build-qemu.sh qemu-img --clean  same, for the qemu-img objdir
#   ./build-qemu.sh --toolchain       only (re)generate .toolchain/ wrappers
#
# Prerequisites
#   * Android NDK r27+, plus a host pkg-config
#   * QEMU 11.1.3: the dependency prefix must exist -> "make deps" in this dir
#   * QEMU 2.9.1 : libcompat-limbo.so must exist   -> "make ndk" in this dir
#   * QEMU 2.9.1 : python2.7 for scripts/qapi
#
# Toolchain location: NDK_ROOT / PYTHON2 are taken from the environment when
# set, otherwise they are discovered (see "Toolchain discovery" below), so a
# plain checkout builds on any machine without editing this file.
# ---------------------------------------------------------------------------
set -eu

JNI_ROOT=$(cd "$(dirname "$0")" && pwd)
ROOT_DIR=$(cd "$JNI_ROOT/../../../.." && pwd)    # repository root
MAIN_DIR=$(cd "$JNI_ROOT/.." && pwd)             # limbo-android-lib/src/main
LIBS_DIR="$MAIN_DIR/libs/arm64-v8a"
DOWNLOADS="$JNI_ROOT/downloads"
PATCHES="$JNI_ROOT/patches"
DEPS_PREFIX="$JNI_ROOT/deps-prefix"
TOOLCHAIN="$JNI_ROOT/.toolchain/bin"
LOCAL_PROPS="$ROOT_DIR/local.properties"

NDK_ROOT=${NDK_ROOT:-}
API=${API:-29}
PYTHON2=${PYTHON2:-}
JOBS=${JOBS:-$(nproc 2>/dev/null || sysctl -n hw.ncpu 2>/dev/null || echo 4)}

SRC_1113="$JNI_ROOT/qemu"
SRC_291="$JNI_ROOT/downloads/qemu-2.9.1"
BUILD_291="$SRC_291/build291"
BUILD_IMG="$SRC_1113/build-img"

say() { printf '%s\n' "$*"; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }

# ---------------------------------------------------------------------------
# Toolchain discovery
#
# Nothing in this script may point at one particular machine: the repository is
# published under the GPL, and a build script that only works on the author's
# box does not let anyone rebuild the published binary.
#
# Order of preference, for both the NDK and python2:
#   1. the environment (NDK_ROOT, ANDROID_NDK_HOME, ANDROID_NDK_ROOT, PYTHON2)
#   2. local.properties -- git-ignored, and already where Android Studio records
#      the SDK/NDK of this checkout
#   3. the usual SDK installation directories
# ---------------------------------------------------------------------------
prop() {
    [ -f "$LOCAL_PROPS" ] || return 0
    sed -n "s/^[[:space:]]*$1[[:space:]]*=[[:space:]]*//p" "$LOCAL_PROPS" | tail -1
}

# Print the NDK to use, or nothing. An explicit setting wins; otherwise every
# ndk/ directory under the known SDK roots is considered and the last one in
# lexical order is taken (NDK version dirs are "major.minor.build", so lexical
# order is version order for every NDK that exists today).
find_ndk() {
    for c in "${NDK_ROOT:-}" "${ANDROID_NDK_HOME:-}" "${ANDROID_NDK_ROOT:-}" \
             "$(prop ndk.dir)"; do
        if [ -n "$c" ] && [ -d "$c/toolchains/llvm/prebuilt" ]; then
            printf '%s\n' "$c"
            return 0
        fi
    done
    for sdk in "$(prop sdk.dir)" "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" \
               "$HOME/Android/Sdk" "$HOME/Library/Android/sdk" \
               /opt/android-sdk /usr/local/lib/android/sdk; do
        [ -n "$sdk" ] || continue
        for d in "$sdk"/ndk/*; do
            [ -d "$d/toolchains/llvm/prebuilt" ] && printf '%s\n' "$d"
        done
    done | sort | tail -1
}

# Print a python2 interpreter, or nothing.
find_python2() {
    for c in "$PYTHON2" "$(command -v python2.7 || true)" \
             "$(command -v python2 || true)" \
             /usr/bin/python2.7 /usr/local/bin/python2.7 \
             /opt/homebrew/bin/python2.7; do
        [ -n "$c" ] && [ -x "$c" ] && { printf '%s\n' "$c"; return 0; }
    done
    return 1
}

# The NDK's prebuilt toolchain is per-host; the NDK directory name for macOS is
# still darwin-x86_64 (it is a universal binary).
ndk_host_tag() {
    case $(uname -s) in
        Darwin) printf 'darwin-x86_64\n' ;;
        Linux)  printf 'linux-x86_64\n' ;;
        *)      ls "$NDK_ROOT/toolchains/llvm/prebuilt" 2>/dev/null | head -1 ;;
    esac
}

ensure_ndk() {
    if [ -z "$NDK_ROOT" ] || [ ! -d "$NDK_ROOT/toolchains/llvm/prebuilt" ]; then
        NDK_ROOT=$(find_ndk) || true
    fi
    [ -n "$NDK_ROOT" ] || die "no Android NDK found.
  Install one, or point at it explicitly:
    export NDK_ROOT=\$HOME/Android/Sdk/ndk/28.2.13676358
  Looked in: \$NDK_ROOT, \$ANDROID_NDK_HOME, local.properties (ndk.dir/sdk.dir),
  \$ANDROID_HOME/ndk, \$ANDROID_SDK_ROOT/ndk, ~/Android/Sdk/ndk."
    NDK_BIN="$NDK_ROOT/toolchains/llvm/prebuilt/$(ndk_host_tag)/bin"
    [ -x "$NDK_BIN/clang" ] || die "NDK at $NDK_ROOT has no clang under $NDK_BIN"
}

# ---------------------------------------------------------------------------
# The NDK only ships <triple><api>-clang, while QEMU's autotools/meson probes
# look for the classic <triple>-gcc family. Generate the wrappers here instead
# of relying on a hand-made directory outside the repository.
# ---------------------------------------------------------------------------
make_toolchain() {
    ensure_ndk
    mkdir -p "$TOOLCHAIN"
    for t in gcc g++ cpp; do
        case $t in
            g++) cc="$NDK_BIN/clang++" ;;
            cpp) cc="$NDK_BIN/clang++" ;;
            *)   cc="$NDK_BIN/clang" ;;
        esac
        printf '#!/bin/sh\nexec %s --target=aarch64-linux-android%s "$@"\n' \
            "$cc" "$API" > "$TOOLCHAIN/aarch64-linux-android-$t"
    done
    # QEMU is linked with full LTO over the whole tree -- every object, no
    # exceptions.  ThinLTO and "except this subsystem" both cost speed, and the
    # shipped binary is fast or it is pointless.
    #
    # The bill for that is memory: the aarch64-softmmu link peaks around 7 GB,
    # so it needs the 8 GiB this container has *to itself*.  A Gradle daemon
    # left running (2 x ~1.2 GB) is enough to get the linker OOM-killed, which
    # looks exactly like "full LTO does not fit" but is not.  Build QEMU with
    # no other JVM around.

    # cpp is the preprocessor only
    printf '#!/bin/sh\nexec %s --target=aarch64-linux-android%s -E "$@"\n' \
        "$NDK_BIN/clang" "$API" > "$TOOLCHAIN/aarch64-linux-android-cpp"
    for t in ar nm objcopy ranlib strip; do
        printf '#!/bin/sh\nexec %s "$@"\n' "$NDK_BIN/llvm-$t" \
            > "$TOOLCHAIN/aarch64-linux-android-$t"
    done
    printf '#!/bin/sh\nexec %s "$@"\n' "$NDK_BIN/ld.lld" \
        > "$TOOLCHAIN/aarch64-linux-android-ld"
    cat > "$TOOLCHAIN/aarch64-linux-android-pkg-config" <<EOF
#!/bin/sh
export PKG_CONFIG_LIBDIR=$DEPS_PREFIX/lib/pkgconfig
export PKG_CONFIG_PATH=
export PKG_CONFIG_SYSROOT_DIR=
exec /usr/bin/pkg-config "\$@"
EOF
    chmod +x "$TOOLCHAIN"/*
}

fetch_tarball() {
    url=$1; out=$2; sum=$3
    mkdir -p "$DOWNLOADS"
    if [ ! -f "$out" ]; then
        say "downloading $url"
        curl -fL --retry 3 -o "$out.part" "$url" || die "download failed: $url"
        mv "$out.part" "$out"
    fi
    if [ -n "$sum" ]; then
        got=$(sha256sum "$out" | cut -d' ' -f1)
        [ "$got" = "$sum" ] || die "checksum mismatch for $out (got $got)"
    fi
}

# ---------------------------------------------------------------------------
# QEMU 11.1.3
# ---------------------------------------------------------------------------
fetch_1113() {
    [ -d "$SRC_1113" ] && return 0
    fetch_tarball "https://download.qemu.org/qemu-11.1.3.tar.xz" \
        "$DOWNLOADS/qemu-11.1.3.tar.xz" ""
    say "extracting qemu-11.1.3"
    tar -C "$JNI_ROOT" -xf "$DOWNLOADS/qemu-11.1.3.tar.xz"
    rm -rf "$SRC_1113"
    mv "$JNI_ROOT/qemu-11.1.3" "$SRC_1113"
    say "applying patches/qemu-11.1.3-limbo-arc.patch"
    ( cd "$SRC_1113" && patch -p1 --no-backup-if-mismatch \
        < "$PATCHES/qemu-11.1.3-limbo-arc.patch" )
    # Henge: an ARM64-on-ARM64 accelerator that replaces TCG's interpreter/JIT
    # loop with its own engine (see the UI switch "Enable Henge").  Applied on
    # top of the Limbo patch because that is the tree order they were created
    # and tested against; the hunks apply with offsets, which is expected.
    for p in "$PATCHES"/henge-000*.patch; do
        say "applying patches/$(basename "$p")"
        ( cd "$SRC_1113" && patch -p1 --no-backup-if-mismatch < "$p" ) || \
            die "henge patch failed: $(basename "$p")"
    done
    # VMVGA: the qemus/qemu-vmvga SVGA-II device (full 2D FIFO, SVGA3D behind
    # libvulkan + dxvk-native at runtime).  Applied last because it adds files
    # and touches system/vl.c (default_vga) on top of the Limbo layout.
    say "applying patches/qemu-11.1.3-vmvga.patch"
    ( cd "$SRC_1113" && patch -p1 --no-backup-if-mismatch \
        < "$PATCHES/qemu-11.1.3-vmvga.patch" ) || \
        die "vmvga patch failed"
    # Everything that landed after the two base patches: the LDSP display
    # backend, the guest instruction throughput counters (MIPS subtitle) and
    # the VMVGA fixes made since the device was first imported.  Applied last
    # so it always sees the same tree the working sources were diffed against.
    say "applying patches/qemu-11.1.3-limbo-arc-6.0.4.patch"
    ( cd "$SRC_1113" && patch -p1 --no-backup-if-mismatch \
        < "$PATCHES/qemu-11.1.3-limbo-arc-6.0.4.patch" ) || \
        die "limbo-arc 6.0.4 patch failed"
}

build_1113() {
    [ -d "$DEPS_PREFIX/lib/pkgconfig" ] || \
        die "deps-prefix missing, run \"make deps\" in $JNI_ROOT first"
    fetch_1113
    make_toolchain
    say "configuring qemu-11.1.3 (out-of-tree objdir: qemu/build)"
    # -O3/-mtune and full LTO are part of the shipped binary, keep them in sync
    # with QEMU_CONFIGURE_FLAGS in the Makefile.  debug=false only drops DWARF.
    ( cd "$SRC_1113" && env \
        -u CC -u CXX -u CPP -u AR -u AS -u LD -u NM -u RANLIB -u STRIP \
        -u OBJCOPY -u CFLAGS -u CPPFLAGS -u LDFLAGS -u CXXFLAGS \
        PKG_CONFIG_PATH="$DEPS_PREFIX/lib/pkgconfig" \
        PKG_CONFIG_LIBDIR="$DEPS_PREFIX/lib/pkgconfig" \
        ./configure \
            --cross-prefix="$TOOLCHAIN/aarch64-linux-android-" \
            --target-list=x86_64-softmmu,aarch64-softmmu \
            --enable-henge \
            --cpu=aarch64 \
            --disable-pie \
            --enable-sdl \
            --audio-drv-list=sdl \
            --enable-slirp \
            --enable-opengl \
            --disable-curses \
            --disable-tools \
            --disable-docs \
            --disable-werror \
            --disable-vhost-user \
            --disable-vhost-vdpa \
            --disable-vhost-net \
            --disable-vhost-user-blk-server \
            --disable-vduse-blk-export \
            --disable-plugins \
            --disable-dbus-display \
            --disable-guest-agent \
            --extra-cflags="-fPIC -DSDL_MAIN_HANDLED -fno-semantic-interposition -O3 -mtune=cortex-a76 -fno-plt -fomit-frame-pointer" \
            --extra-ldflags="-shared -Wl,-Bsymbolic-functions" )
    ( cd "$SRC_1113/build" && ./pyvenv/bin/meson configure . -Db_lto=true -Ddebug=false )
    say "building qemu-system-aarch64 + qemu-system-x86_64"
    ninja -C "$SRC_1113/build" -j "$JOBS" qemu-system-aarch64 qemu-system-x86_64
    install_lib "$SRC_1113/build/qemu-system-aarch64" "libqemu-system-aarch64.so"
    install_lib "$SRC_1113/build/qemu-system-x86_64" "libqemu-system-x86_64.so"
    # The Henge engine is a separate shared object next to the emulator: it is
    # linked with -whole-archive out of accel/henge so the accelerator core is
    # one full-LTO module of its own.
    install_lib "$SRC_1113/build/accel/henge/libqemu-henge.so" "libqemu-henge.so"
}

# ---------------------------------------------------------------------------
# QEMU 2.9.1 (legacy backend)
# ---------------------------------------------------------------------------
fetch_291() {
    if [ -d "$SRC_291" ]; then return 0; fi
    fetch_tarball "https://download.qemu.org/qemu-2.9.1.tar.xz" \
        "$DOWNLOADS/qemu-2.9.1.tar.xz" ""
    say "extracting qemu-2.9.1"
    mkdir -p "$DOWNLOADS"
    tar -C "$DOWNLOADS" -xf "$DOWNLOADS/qemu-2.9.1.tar.xz"
    say "applying patches/qemu-2.9.1.patch (upstream Limbo port)"
    ( cd "$SRC_291" && patch -p1 --no-backup-if-mismatch \
        < "$PATCHES/qemu-2.9.1.patch" )
    say "applying patches/qemu-2.9.1-limbo-arc.patch"
    ( cd "$SRC_291" && patch -p1 --no-backup-if-mismatch \
        < "$PATCHES/qemu-2.9.1-limbo-arc.patch" )
}

build_291() {
    [ -f "$LIBS_DIR/libcompat-limbo.so" ] || \
        die "libcompat-limbo.so missing, run \"make ndk\" in $JNI_ROOT first"
    [ -n "$PYTHON2" ] || PYTHON2=$(find_python2) || true
    [ -n "$PYTHON2" ] || die "python2.7 not found (QEMU 2.9.1's scripts/qapi needs it).
  Install it, or point at it: export PYTHON2=/path/to/python2.7"
    [ -x "$PYTHON2" ] || die "PYTHON2=$PYTHON2 is not executable"
    fetch_291
    make_toolchain
    say "configuring qemu-2.9.1 (out-of-tree objdir: build291)"
    mkdir -p "$BUILD_291"
    ( cd "$BUILD_291" && ../configure \
        --python="$PYTHON2" \
        --cross-prefix="$TOOLCHAIN/aarch64-linux-android-" \
        --target-list=x86_64-softmmu \
        --cpu=aarch64 \
        --disable-pie \
        --enable-sdl \
        --with-sdlabi=2.0 \
        --audio-drv-list=sdl \
        --with-system-pixman \
        --disable-bluez \
        --disable-libssh2 \
        --disable-curses \
        --disable-tools \
        --disable-docs \
        --disable-werror \
        --disable-gtk \
        --disable-vte \
        --disable-opengl \
        --extra-cflags="-fPIC -DSDL_MAIN_HANDLED -O3" \
        --extra-ldflags="-shared -L$LIBS_DIR -lcompat-limbo" )
    say "building qemu-system-x86_64 (2.9.1)"
    make -C "$BUILD_291" -j "$JOBS" qemu-system-x86_64
    install_lib "$BUILD_291/x86_64-softmmu/qemu-system-x86_64" \
        "libqemu291-system-x86_64.so"
}

# ---------------------------------------------------------------------------
# qemu-img (packaged as libqemuimg.so and exec'd as a real process)
#
# A separate objdir is required because the system build uses
# --disable-tools (no tool targets exist there) and links with -shared, which
# would turn the tool into a shared library instead of an executable. This
# one is tools-only and PIE: Android refuses to exec a non-PIE binary.
# ---------------------------------------------------------------------------
build_img() {
    [ -d "$DEPS_PREFIX/lib/pkgconfig" ] || \
        die "deps-prefix missing, run \"make deps\" in $JNI_ROOT first"
    fetch_1113
    make_toolchain
    mkdir -p "$BUILD_IMG"
    say "configuring qemu-img (out-of-tree objdir: qemu/build-img)"
    ( cd "$BUILD_IMG" && env \
        -u CC -u CXX -u CPP -u AR -u AS -u LD -u NM -u RANLIB -u STRIP \
        -u OBJCOPY -u CFLAGS -u CPPFLAGS -u LDFLAGS -u CXXFLAGS \
        PKG_CONFIG_PATH="$DEPS_PREFIX/lib/pkgconfig" \
        PKG_CONFIG_LIBDIR="$DEPS_PREFIX/lib/pkgconfig" \
        ../configure \
            --cross-prefix="$TOOLCHAIN/aarch64-linux-android-" \
            --cpu=aarch64 \
            --disable-system \
            --enable-tools \
            --enable-pie \
            --disable-sdl \
            --disable-gtk \
            --disable-vte \
            --disable-opengl \
            --disable-curses \
            --disable-slirp \
            --disable-docs \
            --disable-werror \
            --disable-vhost-user \
            --disable-vhost-vdpa \
            --disable-vhost-net \
            --disable-vhost-user-blk-server \
            --disable-vduse-blk-export \
            --disable-plugins \
            --disable-dbus-display \
            --disable-guest-agent \
            --extra-cflags="-fPIC -DSDL_MAIN_HANDLED -fno-semantic-interposition -O3 -mtune=cortex-a76 -fno-plt -fomit-frame-pointer" )
    say "building qemu-img"
    ninja -C "$BUILD_IMG" -j "$JOBS" qemu-img
    install_lib "$BUILD_IMG/qemu-img" "libqemuimg.so"
}

# ---------------------------------------------------------------------------
install_lib() {
    src=$1; name=$2
    [ -f "$src" ] || die "build product not found: $src"
    ensure_ndk
    mkdir -p "$LIBS_DIR"
    cp -f "$src" "$LIBS_DIR/$name"
    "$NDK_BIN/llvm-strip" --strip-unneeded "$LIBS_DIR/$name"
    say "installed $LIBS_DIR/$name ($(wc -c < "$LIBS_DIR/$name") bytes)"
}

# ---------------------------------------------------------------------------
case ${1:-} in
    --print-ndk)
        # Used by the Makefile so "make" and this script resolve the NDK the
        # same way. Prints nothing when none was found.
        find_ndk || true
        exit 0 ;;
    --print-ndk-bin)
        NDK_ROOT=$(find_ndk) || exit 0
        printf '%s\n' "$NDK_ROOT/toolchains/llvm/prebuilt/$(ndk_host_tag)/bin"
        exit 0 ;;
    --toolchain)
        make_toolchain
        say "generated $TOOLCHAIN" ;;
    11.1.3)
        case ${2:-} in
            --fetch) fetch_1113 ;;
            --clean) rm -rf "$SRC_1113/build"; say "removed $SRC_1113/build" ;;
            *) build_1113 ;;
        esac ;;
    2.9.1)
        case ${2:-} in
            --fetch) fetch_291 ;;
            --clean) rm -rf "$BUILD_291"; say "removed $BUILD_291" ;;
            *) build_291 ;;
        esac ;;
    qemu-img)
        case ${2:-} in
            --clean) rm -rf "$BUILD_IMG"; say "removed $BUILD_IMG" ;;
            *) build_img ;;
        esac ;;
    *)
        sed -n '2,26p' "$0" | sed 's/^# \{0,1\}//'
        exit 1 ;;
esac

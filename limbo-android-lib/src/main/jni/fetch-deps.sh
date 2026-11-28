#!/bin/sh
# ---------------------------------------------------------------------------
# Materialise the third-party source trees that "make deps" and "make ndk"
# build from.
#
#   downloads/<archive>   upstream release archive (downloaded when absent)
#   <tree>/               extracted source (created here)
#
# The extracted trees are git-ignored on purpose: they are large, generated
# from the archives, and nothing in them is edited by hand. This script is what
# turns a fresh clone into a tree that "make deps" can build, so it must not
# depend on anything already being present.
#
# Only glib, pixman, libffi and SDL2 are handled here. pcre2, libslirp,
# libepoxy, zlib and their build directories are tracked in git (a historical
# accident of this repository), so a checkout already has them.
# ---------------------------------------------------------------------------
set -eu

JNI_ROOT=$(cd "$(dirname "$0")" && pwd)
DOWNLOADS="$JNI_ROOT/downloads"

say() { printf '%s\n' "$*"; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }

fetch() {
    file=$1; url=$2
    [ -f "$DOWNLOADS/$file" ] && return 0
    mkdir -p "$DOWNLOADS"
    say "downloading $file"
    if ! curl -fL -sS --retry 3 --connect-timeout 20 --max-time 600 \
            -o "$DOWNLOADS/$file.part" "$url"; then
        rm -f "$DOWNLOADS/$file.part"
        die "could not download $file
  Get it by hand and put it at:
    $DOWNLOADS/$file
  Upstream location:
    $url"
    fi
    mv "$DOWNLOADS/$file.part" "$DOWNLOADS/$file"
}

extract() {
    file=$1; dest=$2
    if [ -d "$JNI_ROOT/$dest" ]; then
        return 0
    fi
    [ -f "$DOWNLOADS/$file" ] || die "missing $DOWNLOADS/$file"
    say "extracting $file -> $dest"
    tmp=$(mktemp -d)
    tar -C "$tmp" -xf "$DOWNLOADS/$file"
    top=$(ls -1 "$tmp" | head -1)
    [ -n "$top" ] || die "empty archive: $file"
    mv "$tmp/$top" "$JNI_ROOT/$dest"
    rmdir "$tmp"
}

# glib and pixman are what QEMU links against; libffi and SDL2 are built by
# "make deps" and "make ndk" respectively.
fetch   glib-2.90.1.tar.xz   https://download.gnome.org/sources/glib/2.90/glib-2.90.1.tar.xz
extract glib-2.90.1.tar.xz   glib

fetch   pixman-0.46.4.tar.gz https://www.cairographics.org/releases/pixman-0.46.4.tar.gz
extract pixman-0.46.4.tar.gz pixman

fetch   libffi-3.5.2.tar.gz  https://github.com/libffi/libffi/releases/download/v3.5.2/libffi-3.5.2.tar.gz
extract libffi-3.5.2.tar.gz  libffi

fetch   SDL2-2.32.10.tar.gz  https://www.libsdl.org/release/SDL2-2.32.10.tar.gz
extract SDL2-2.32.10.tar.gz  SDL2

say "dependency sources are in place"

# Publishing Limbo

Limbo is free software under the **GNU GPL, version 2 or later**. Every APK this
project publishes therefore has to come with the complete source code of
everything inside it — including the QEMU shared objects, which are GPLv2 as
well. This file records what is in the package, where each piece comes from, and
how to rebuild it from those sources.

## What ships in the APK

| Component | Path in APK | License | Source |
|---|---|---|---|
| Limbo app + library (Java, XML, JNI glue) | `classes*.dex`, `res/` | GPL-2.0-or-later | this repository |
| QEMU 11.1.3 (default backend) | `lib/arm64-v8a/libqemu-system-x86_64.so` | GPL-2.0 / GPL-2.0+ per file | upstream `qemu-11.1.3.tar.xz` + `limbo-android-lib/src/main/jni/patches/qemu-11.1.3-limbo-arc.patch` |
| qemu-img 11.1.3 (disk image creation) | `lib/arm64-v8a/libqemuimg.so` | GPL-2.0 / GPL-2.0+ per file | same tarball and patch as above, built tools-only (`./build-qemu.sh qemu-img`) |
| QEMU 2.9.1 (legacy backend) | `lib/arm64-v8a/libqemu291-system-x86_64.so` | GPL-2.0 / GPL-2.0+ per file | upstream `qemu-2.9.1.tar.xz` + `patches/qemu-2.9.1.patch` + `patches/qemu-2.9.1-limbo-arc.patch` |
| SDL2 2.32.10 | `libSDL2.so`, `libcompat-SDL2-*.so` | zlib | upstream `SDL2-2.32.10.tar.gz` |
| glib / gobject / gio 2.90.1 | `libglib-2.0.so`, `libgobject-2.0.so`, `libgio-2.0.so`, `libgmodule-2.0.so`, `libgthread-2.0.so` | LGPL-2.1-or-later | upstream `glib-2.90.1.tar.xz` |
| pixman 0.46.4 | `libpixman-1.so` | MIT | upstream `pixman-0.46.4.tar.gz` |
| libslirp 4.9.1 | `libslirp.so` | BSD-3-Clause | upstream `libslirp-4.9.1.tar.gz` |
| libepoxy 1.5.10 | `libepoxy.so` | MIT | upstream `libepoxy-1.5.10.tar.gz` |
| libffi 3.5.2 | static, linked into glib | MIT | upstream `libffi-3.5.2.tar.gz` |
| pcre2 10.49 | static, linked into glib | BSD-3-Clause | upstream `pcre2-10.49.tar.gz` |
| zlib 1.4 | static | zlib | upstream `zlib-1.4.tar.gz` |
| PC firmware (SeaBIOS, edk2, vgabios) + `keymaps/en-us` | `assets/roms/` | per-file headers in `pc-bios/` (LGPL-3.0, BSD-2-Clause-Patent, LGPL-2.1+) | extracted from the QEMU tarball; the other 33 keymaps are dropped because the UI only offers `en-us`, which is also QEMU's built-in default; non-x86 firmware (SLOF, pnor, vof, OpenSBI, HPPA, s390, ARM bootroms) and the Windows installer graphics are dropped because only i386/x86_64 targets are built |
| Gnome icons | `res/drawable*` | GPL-2.0 | Gnome icon theme 2.28 |

Guest operating system images are **not** part of the package; users supply
their own ISO/IMG files, so no third-party OS code is redistributed here.

The upstream archives in the "Source" column are not committed to this
repository (GitHub rejects the 135 MB QEMU 11.1.3 archive, and the rest are
plain upstream releases that do not need mirroring). `build-qemu.sh` and
`fetch-deps.sh` download them into the git-ignored `downloads/` directory:

| Archive | URL |
|---|---|
| `qemu-11.1.3.tar.xz` | https://download.qemu.org/qemu-11.1.3.tar.xz |
| `qemu-2.9.1.tar.xz` | https://download.qemu.org/qemu-2.9.1.tar.xz |
| `SDL2-2.32.10.tar.gz` | https://www.libsdl.org/release/SDL2-2.32.10.tar.gz |
| `glib-2.90.1.tar.xz` | https://download.gnome.org/sources/glib/2.90/glib-2.90.1.tar.xz |
| `pixman-0.46.4.tar.gz` | https://www.cairographics.org/releases/pixman-0.46.4.tar.gz |
| `libslirp-4.9.1.tar.gz` | https://gitlab.freedesktop.org/slirp/libslirp/-/archive/v4.9.1/libslirp-v4.9.1.tar.gz |
| `libepoxy-1.5.10.tar.gz` | https://github.com/anholt/libepoxy/releases/download/1.5.10/libepoxy-1.5.10.tar.gz |
| `libffi-3.5.2.tar.gz` | https://github.com/libffi/libffi/releases/download/v3.5.2/libffi-3.5.2.tar.gz |
| `pcre2-10.49.tar.gz` | https://github.com/PCRE2Project/pcre2/releases/download/pcre2-10.49/pcre2-10.49.tar.gz |
| `zlib-1.4.tar.gz` | https://zlib.net/fossils/zlib-1.4.tar.gz |

What this repository does add — and what a rebuild actually needs from it — is
the QEMU patches, the build scripts and the JNI/UI code.

## The obligation, precisely

GPLv2 §3 allows shipping the binaries only if one of these is true:

1. the complete corresponding source accompanies the binary, **or**
2. a written offer, valid for at least three years, to hand out that source, **or**
3. (non-commercial only) you pass on the offer you received.

Option 1 is what this project does: the APK download page links to the matching
source tag. "Corresponding source" for an executable means *all* the source of
every module it contains, plus the interface definitions and **the scripts used
to control compilation and installation** — which is exactly why the QEMU
patches and `build-qemu.sh` have to be in the repository, not only on the
developer's disk.

Two things that do **not** avoid the obligation:

* `dlopen()`-ing the QEMU library instead of linking it. The library is a
  modified QEMU, it is distributed, and QEMU's own GPL requires its source to be
  available regardless of how Limbo loads it.
* Keeping the modifications out of the repository. A binary that cannot be
  rebuilt from published sources is not "corresponding source".

## Rebuilding the QEMU libraries

Both libraries are built from an unmodified upstream tarball plus the patches in
`limbo-android-lib/src/main/jni/patches/`. Nothing is edited in the QEMU tree by
hand — if a patch stops applying, the build fails instead of silently producing
a tree nobody can reproduce. The tarballs are fetched on demand into the
git-ignored `downloads/` directory; the patches are the part that lives here.

```sh
cd limbo-android-lib/src/main/jni

./fetch-deps.sh           # glib, pixman, libffi, SDL2 into their trees
make deps                 # glib, pixman, libslirp, libepoxy into deps-prefix/
make ndk                  # JNI layer + libcompat-limbo.so
./build-qemu.sh 11.1.3    # -> libs/arm64-v8a/libqemu-system-x86_64.so
./build-qemu.sh qemu-img  # -> libs/arm64-v8a/libqemuimg.so

# legacy backend
./build-qemu.sh 2.9.1     # -> libs/arm64-v8a/libqemu291-system-x86_64.so
```

`build-qemu.sh` takes the tarballs from `downloads/` (it fetches them from
`download.qemu.org` when they are absent). The NDK and python2 are discovered,
not hard-coded: `NDK_ROOT` / `PYTHON2` win when exported, otherwise the script
reads `local.properties` (`ndk.dir`, else `sdk.dir/ndk/*`) and finally the
usual SDK locations; `./build-qemu.sh --print-ndk` shows what it picked. The
NDK toolchain wrappers it needs are generated into `.toolchain/` on the fly, so
a clean checkout builds without any machine-specific setup.

`qemu-img` is built in its own objdir (`qemu/build-img`) because the system
build uses `--disable-tools` and links with `-shared`; the tool needs
`--disable-system --enable-tools --enable-pie` instead, since Android refuses
to exec a non-PIE binary. It is renamed `libqemuimg.so` so it lands in
`lib/arm64-v8a/`, and the APK is packaged with `useLegacyPackaging = true`
(`extractNativeLibs`) so the file is unpacked to disk with the executable bit
set; `VMExecutor.createDiskImage()` execs it with `LD_LIBRARY_PATH` pointing at
the native library directory for `libglib-2.0.so`.

`make qemu` configures and compiles with the same flags and additionally copies
the BIOS images and keymaps into `assets/`; `make qemu-src` uses the script to
materialise a missing tree. When you change a configure flag, change it in both
`QEMU_CONFIGURE_FLAGS` (Makefile) and `build_1113()` (`build-qemu.sh`), or the
published source stops matching the published binary.

### What the patches actually change

`qemu-11.1.3-limbo-arc.patch` (40 files, ~17.8k added lines) contains:

* `util/limbo-affinity.c`, `include/qemu/limbo-affinity.h` — pin vCPU and I/O
  threads to the big cores, called from the TCG accel ops.
* `ui/sdl2.c`, `ui/sdl2-gl.c`, `ui/console-gl.c`, `include/ui/surface.h` —
  Limbo's direct surface hand-off instead of SDL texture round-trips, plus the
  refresh-rate governor.
* `hw/display/ati*`, `hw/display/nvidia_quadro2.c`, `hw/display/vmware_vga.c`,
  `hw/display/cirrus_vga.c`, `hw/display/vga_int.h` — accelerated 2D/3D paths
  used by the display code above.
* `migration/*` — the savevm/loadvm hooks Limbo's "save machine state" feature
  drives over QMP.
* `system/vl.c`, `system/main.c`, `meson.build`, `util/*` — build and startup
  plumbing for being loaded as a shared object on Android, plus `util/osdep.c`'s
  `qemu_open()` bridge that lets the Android document picker hand over
  `content://` URIs.
* `audio/sdlaudio.c`, `block/file-posix.c`, `fsdev/9p-marshal.h` — bionic
  portability fixes.
* `hw/core/loader.c` — route `-kernel` / `-initrd` through `qemu_open()` so the
  same URI bridge applies to them.

`qemu-2.9.1-limbo-arc.patch` (4 files) only carries the build-route changes on
top of Limbo's original `qemu-2.9.1.patch`: restore the upstream link rule
instead of the ndk-build include, restore `glib_modules`, fix the C++ include
order in `disas/arm-a64.cc`, and pull in `limbo_compat_qemu.h` from
`ui/sdl2-2d.c`.

## Release checklist

- [ ] `git status` is clean; every file the APK was built from is committed.
- [ ] The shipped tree still equals "tarball + patches":
      `./build-qemu.sh 11.1.3 --fetch` in a scratch checkout, then
      `diff -r --exclude=build` its `jni/qemu` against the one the APK was
      built from. Any difference means somebody hand-edited the tree and the
      patch has to be regenerated.
- [ ] `git status` is clean, and the working tree has no hand-edited file under
      `jni/qemu` (that tree is git-ignored, so git cannot tell you).
- [ ] The APK's `assets/QEMU_VERSION` and the two `.so` files match the versions
      in the table above.
- [ ] `assets/LICENSE` (bundled in the APK) still lists every component.
- [ ] Tag the release and publish that tag's source archive next to the APK, at
      the same place, not "on request by e-mail".

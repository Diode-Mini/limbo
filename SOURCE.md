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
| QEMU 11.1.3 (default backend) | `lib/arm64-v8a/libqemu-system-x86_64.so` | GPL-2.0 / GPL-2.0+ per file | upstream `qemu-11.1.3.tar.xz` + `limbo-android-lib/src/main/jni/patches/qemu-11.1.3-limbo-arc.patch` + `patches/qemu-11.1.3-vmvga.patch` |
| QEMU VMVGA 3D device (`vmvga`) | linked into `libqemu-system-x86_64.so` | GPL-2.0-or-later; the new files keep the upstream QEMU MIT-style header | [qemus/qemu-vmvga](https://github.com/qemus/qemu-vmvga), rebased onto QEMU 11.1.3 as `patches/qemu-11.1.3-vmvga.patch`. Adds `hw/display/vmware_vga_{vmvga,3d,3d_state,dxvk,dxvk_wsi,gmr,vgpu9,vgpu10,vgpu11}.c` and `hw/display/include/vmware_vga_3d.h`, and wires the device into `hw/display/meson.build`, `system/vl.c` and `hw/i386/vmport.c`. The files carry `Copyright (c) 2026 QEMU VMVGA (https://github.com/qemus/qemu-vmvga)` |
| qemu-img 11.1.3 (disk image creation) | `lib/arm64-v8a/libqemuimg.so` | GPL-2.0 / GPL-2.0+ per file | same tarball and patch as above, built tools-only (`./build-qemu.sh qemu-img`) |
| DXVK 3.2.0 (dxvk-native), VMVGA 3D renderer | `libdxvk_d3d9.so`, `libdxvk_d3d11.so`, `libdxvk_dxgi.so` | zlib | upstream `doitsujin/dxvk` 3.2.0 with subprojects `dxbc-spirv` and `libdisplay-info`, cross-compiled for arm64 Android; three local patches (`patches/dxvk-3.2.0-android.patch`): `src/vulkan/vulkan_loader.cpp` probes `libvulkan_limbo.so` (absolute path next to the DXVK module first, then by soname) before `libvulkan.so`/`libvulkan.so.1`, because DXVK's upstream list tries the platform loader first and that one cannot see the private ICD and only exposes Vulkan 1.1 on Adreno; the `D3D11CreateDevice` / `D3D11CreateDeviceAndSwapChain` entry points catch `DxvkError` and return `E_FAIL` with the reason logged, because adapter enumeration happens outside the internal try block and an uncaught error aborts the host process; and the `libdxvk_dxgi.so.0` NEEDED entry of `libdxvk_d3d11.so` is rewritten to `libdxvk_dxgi.so` so an APK can carry it |
| Vulkan-Loader 1.4.321 (bundled Khronos loader) | `lib/arm64-v8a/libvulkan_limbo.so` | Apache-2.0 | upstream `KhronosGroup/Vulkan-Loader` v1.4.321, built for Android with `VK_USE_PLATFORM_HEADLESS_EXT`; named differently from the system `libvulkan.so` so both can coexist |
| DXVK WSI shim (libSDL2-2.0.so.0 replacement) | `lib/arm64-v8a/libdxvk_wsi_shim.so` | MIT | `jni/shim/dxvk_wsi_shim.c`, built with the NDK as a normal native library with `-Wl,-soname,libSDL2-2.0.so.0 -Wl,-z,max-page-size=16384`. DXVK's native WSI backend `dlopen()`s that soname at runtime; this object answers the sixteen SDL2 entry points DXVK resolves, reports the virtual framebuffer size and creates a `VK_EXT_headless_surface`. It is loaded from the app's native library directory because Android refuses `PROT_EXEC` mappings of files under the app data directory. The shim resolves `vkGetInstanceProcAddr` itself when the loader handle QEMU passes in does not resolve it (`dlopen` of `libvulkan_limbo.so` next to the shim, then the plain sonames), because a bionic handle that travelled through two libraries can survive as a value while no longer answering `dlsym()` |
| Mesa 26.2.5 Turnip (Adreno Vulkan driver) | `lib/arm64-v8a/libvulkan_freedreno.so` | MIT | upstream `mesa-26.2.5.tar.xz`, `-Dplatforms=android -Dandroid-stub=true -Dvulkan-drivers=freedreno -Dfreedreno-kmds=kgsl,msm`, plus `patches/mesa-26.2.5-turnip-android.patch`: the ICD entry points in `src/vulkan/vulkan-android.sym` (so the Khronos loader can open it), `TU_USE_WSI_PLATFORM` enabled for Android with `tu_wsi.cc` linked in (advertises `VK_KHR_surface` / `VK_KHR_swapchain` for the headless WSI that DXVK uses), the KGSL kernel backend (`-Dfreedreno-kmds=kgsl,msm`), because Android apps cannot read `/dev/dri` and hence never enumerate a device through the MSM/DRM path; and Adreno 710/720 device table entries (`chip_id` 0x07010000 / 0x43020000), which upstream still lacks and which the community patches describe as a7xx gen1 with the a730 configuration. The driver is built with `-Dandroid-strict=false`: Mesa's `ANDROID_STRICT` path filters `vkEnumerateDeviceExtensionProperties` through the AOSP API-level whitelist (`platform-sdk-version=29` here), which hides `VK_KHR_maintenance5` and makes DXVK refuse the device. The driver links against the system `libsync.so`, which is in `public.libraries.txt`. Mesa's own `android_stub/hardware_stub.cpp` is also fixed to return `-ENOENT` from `hw_get_module()`: the upstream stub returns 0 without setting `*module`, which makes `u_gralloc_create()` dereference a null `hw_module_t` during `tu_physical_device_init()` |
| libdrm 2.4.124 (Turnip's kernel interface) | `lib/arm64-v8a/libdrm.so` | MIT | upstream `libdrm-2.4.124.tar.xz`, `-Dfreedreno=enabled` |
| libc++ (LLVM runtime) | `lib/arm64-v8a/libc++_shared.so` | Apache-2.0 with LLVM exception | NDK r28 sysroot, required by Turnip's C++ translation units |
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

The `limbo-android-lib` module holds one native library directory that both
applications share, so every artefact is built once. The aarch64 APK excludes
the pieces that only exist for VMware SVGA 3D — `libdxvk_d3d9/d3d11/dxgi`, the
`libdxvk_wsi_shim` SDL2 stand-in, the bundled Vulkan-Loader and the Turnip ICD
(`limbo-android-arm/build.gradle`, `packaging.jniLibs.excludes`). `vmvga` is a
device of the x86_64 machine; `CONFIG_VMWARE_VGA` is not compiled into the
aarch64 target at all, so nothing in that APK could load them.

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

## Rebuilding the renderer

`build-renderer.sh` builds everything that sits between the guest's Direct3D
calls and the Adreno GPU. It clones the exact upstream revision, applies only
the patches in `patches/`, writes a cross file for the NDK found on the machine,
and drops the result into `libs/arm64-v8a/`:

```sh
cd limbo-android-lib/src/main/jni

./build-renderer.sh dxvk     # DXVK 3.2.0       -> libdxvk_d3d9/d3d11/dxgi.so
./build-renderer.sh mesa     # libdrm 2.4.124   -> libdrm.so
                             # Mesa 26.2.5      -> libvulkan_freedreno.so
./build-renderer.sh loader   # Vulkan-Loader 1.4.321 -> libvulkan_limbo.so
./build-renderer.sh all
```

`NDK_ROOT` wins when exported; otherwise the script asks `build-qemu.sh
--print-ndk`, so it uses the same toolchain as the QEMU build. `GITHUB_MIRROR`
defaults to `https://gh-proxy.com` (empty means github.com directly). The
sources are cloned into the git-ignored `downloads/src/`; DXVK is cloned with
its submodules because GitHub's source tarball does not contain them.

| Component | Patch | What it changes |
|---|---|---|
| DXVK 3.2.0 | `patches/dxvk-3.2.0-android.patch` | `vulkan_loader.cpp` loads `libvulkan_limbo.so` before the platform loader; `d3d11_main.cpp` turns `DxvkError` into `E_FAIL` instead of aborting the host process; the dxgi NEEDED entry is rewritten so the APK can carry the unversioned file |
| Mesa 26.2.5 | `patches/mesa-26.2.5-turnip-android.patch` | ICD entry points, Android headless WSI, KGSL backend, Adreno 710/720 device table entries, `android-strict=false`, and the `android_stub` null-module fix |
| Vulkan-Loader 1.4.321 | `patches/vulkan-loader-1.4.321-android.patch` | Replaces upstream's `FATAL_ERROR("Android build not supported")` with a headless-only configuration (XCB/Xlib/Wayland/DirectFB off) |

The final NEEDED rewrite of `libdxvk_d3d11.so` and the `libvulkan_limbo.so`
soname are done by the script with `patchelf`, not by hand.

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

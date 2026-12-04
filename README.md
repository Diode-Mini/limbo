# Limbo Arc

A QEMU-based virtual machine for Android — a focused fork of
[limboemu/limbo](https://github.com/limboemu/limbo).

This tree builds **one app for one job**: x86/x86_64 guests on arm64 devices.
The other guest architectures Limbo supports (ARM, PowerPC, SPARC) live in
upstream and are not built here.

| Module | Contents |
|---|---|
| `limbo-android-lib` | UI, VM lifecycle, JNI glue, QEMU patches |
| `limbo-android-x86` | the application, `com.limbo.emu.main.arc` |

The UI is Material 3 with a motion system that has exactly one off switch —
*Settings → Animations → Remove animations* — for devices where the transitions
cost more than they give. Toggling it restarts the app, the same way switching
QEMU versions does.

## Building

Requirements and the full procedure are in [README.developers](README.developers).
The short version:

```sh
cd limbo-android-lib/src/main/jni
./fetch-deps.sh          # glib, pixman, libffi, SDL2
make deps                # build them into deps-prefix/
./build-qemu.sh 11.1.3   # libqemu-system-x86_64.so
./build-qemu.sh qemu-img # libqemuimg.so
./build-renderer.sh all  # DXVK, libdrm, Mesa Turnip, Vulkan-Loader
cd ../../..
./gradlew :limbo-android-x86:assembleDebug
```

You need the Android SDK, an NDK r27 or newer (the shipped libraries were built
with r28.2.13676358), and python2.7 only if you also build the legacy 2.9.1
backend. Neither the NDK path nor any other machine-specific setting is written
into the scripts: `NDK_ROOT` is discovered or exported, never hard-coded.

## License

GNU GPL v2 or later — see [COPYING](COPYING). All icons under `res/` come from
the GNOME project (GPL v2).

The `vmvga` 3D display device is from
[qemus/qemu-vmvga](https://github.com/qemus/qemu-vmvga) (GPL-2.0-or-later),
rebased onto QEMU 11.1.3 in
[`patches/qemu-11.1.3-vmvga.patch`](limbo-android-lib/src/main/jni/patches/qemu-11.1.3-vmvga.patch).
The generated files keep their upstream header:
`Copyright (c) 2026 QEMU VMVGA (https://github.com/qemus/qemu-vmvga)`.

The rendering stack built on top of it is third-party as well:

| Component | Source | License |
|---|---|---|
| DXVK 3.2.0 (`libdxvk_d3d9/d3d11/dxgi.so`) | [doitsujin/dxvk](https://github.com/doitsujin/dxvk) | zlib |
| Mesa 26.2.5 Turnip (`libvulkan_freedreno.so`) | [mesa/mesa](https://gitlab.freedesktop.org/mesa/mesa) | MIT |
| Vulkan-Loader 1.4.321 (`libvulkan_limbo.so`) | [KhronosGroup/Vulkan-Loader](https://github.com/KhronosGroup/Vulkan-Loader) | Apache-2.0 |
| libdrm 2.4.124 (`libdrm.so`) | [mesa/drm](https://gitlab.freedesktop.org/mesa/drm) | MIT |

Every binary this project publishes is built from this repository alone.
[SOURCE.md](SOURCE.md) lists each bundled component, its exact version, and the
command that rebuilds it.

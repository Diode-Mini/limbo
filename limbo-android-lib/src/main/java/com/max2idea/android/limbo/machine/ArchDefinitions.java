/*
Copyright (C) Max Kastanas 2012

 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place, Suite 330, Boston, MA  02111-1307  USA
 *
 */
package com.max2idea.android.limbo.machine;

import android.content.Context;

import com.limbo.emu.lib.R;
import com.max2idea.android.limbo.install.Installer;
import com.max2idea.android.limbo.main.Config;
import com.max2idea.android.limbo.main.LimboApplication;
import com.max2idea.android.limbo.main.QemuVersions;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * A simple utility class to retrieved often long architecture attribute lists
 */
public class ArchDefinitions {
    private static String TAG = "ArchDefinitions";

    /** True for the aarch64 target, which also runs 32-bit ARM guests. */
    public static boolean isArm() {
        return LimboApplication.arch == Config.Arch.arm
                || LimboApplication.arch == Config.Arch.arm64;
    }

    /**
     * Sound cards of the target QEMU binary.
     *
     * <p>qemu-system-aarch64 and qemu-system-x86_64 are two different builds
     * with two different device sets, so one shared list cannot describe both.
     * The ISA cards (sb16, adlib, gus, cs4231a, isa-pcspk) are compiled only
     * into the x86 target: their Kconfig entries depend on ISA_BUS and the
     * aarch64 target has no ISA bus at all, so passing -device sb16 to it dies
     * with "Parameter 'sb16' not found". The ARM list therefore carries its own
     * set - AC97, ES1370 and intel-hda sit on PCI and work on virt/versatile,
     * the virtio cards need no emulation of a legacy chip at all.</p>
     */
    public static ArrayList<String> getSoundcards(Context context) {
        ArrayList<String> soundcards = new ArrayList<>();
        if (isArm()) {
            soundcards.addAll(Arrays.asList(Installer.getAttrs(context, R.raw.arm_soundcards)));
        } else {
            soundcards.addAll(Arrays.asList(Installer.getAttrs(context,
                    QemuVersions.isLegacy() ? R.raw.common_soundcards_291 : R.raw.common_soundcards)));
        }
        return soundcards;
    }

    /**
     * NICs of the target QEMU binary, again one list per target instead of a
     * common list plus extras. The PCI adapters exist in both builds, but
     * ne2k_isa does not exist on aarch64 and the on-SoC controllers
     * (smc91c111, lan9118, ftgmac100, cadence_gem, allwinner_emac, imx.fec,
     * imx.enet, stellaris_enet) do not exist on x86_64.
     */
    public static ArrayList<String> getNetworkDevices(Context context) {
        ArrayList<String> networkCards = new ArrayList<>();
        switch (LimboApplication.arch) {
            case x86:
            case x86_64:
                networkCards.add("Default");
                networkCards.addAll(Arrays.asList(Installer.getAttrs(context,
                        QemuVersions.isLegacy() ? R.raw.common_nic_cards_291 : R.raw.common_nic_cards)));
                break;
            case arm:
            case arm64:
                networkCards.add("Default");
                networkCards.addAll(Arrays.asList(Installer.getAttrs(context, R.raw.arm_nic_cards)));
                break;
            case ppc:
            case ppc64:
                networkCards.add("Default");
                networkCards.addAll(Arrays.asList(Installer.getAttrs(context,
                        QemuVersions.isLegacy() ? R.raw.common_nic_cards_291 : R.raw.common_nic_cards)));
                break;
            case sparc:
            case sparc64:
                networkCards.add("Default");
                networkCards.addAll(Arrays.asList(Installer.getAttrs(context, R.raw.sparc_nic_cards)));
                break;
        }
        return networkCards;
    }

    /**
     * VGA models that QEMU 11 exposes as a device (-device <model>) instead of
     * through the legacy -vga option. Kept in sync with the x86 VGA list below.
     */
    private static final String[] VGA_DEVICE_MODELS = {
            "VGA", "cirrus-vga", "ati-vga", "vmvga", "nvidia-quadro2",
            "virtio-gpu-pci", "virtio-vga", "bochs-display", "secondary-vga",
            "ramfb"
    };

    /**
     * Readable names for the adapter values that are unreadable as-is.
     *
     * <p>Only the entries whose raw form says nothing about the hardware are
     * translated: "ati-vga,model=rage128p" and "ati-vga,model=rv100" were the
     * two that made the list look like a command line. Everything else keeps
     * exactly the text it had before (std, cirrus, vmware, virtio ...), and the
     * stored value is always the raw QEMU string.</p>
     */
    private static final String[][] VGA_DISPLAY_NAMES = {
            {"ati-vga,model=rage128p", "ATI Rage128 Pro"},
            {"ati-vga,model=rv100", "ATI Radeon RV100 (3D)"},
            {"nvidia-quadro2", "NVIDIA Quadro2 Pro"},
            {"vmvga,3d=off", "VMware SVGA II"},
            {"vmvga", "VMware SVGA 3D"},
            {"vmvga,soft=on", "VMware SVGA 3D (Software)"},
            {"VGA", "Standard VGA (PCI)"},
    };

    /**
     * Whether this device should offer the VMware SVGA adapter with its 3D
     * option.
     *
     * <p>The 3D commands are translated to Vulkan by DXVK.  The old rule
     * hid the adapter unless the platform advertised Vulkan 1.3, which
     * removed it on perfectly capable vendor drivers: the version a ROM
     * reports through PackageManager is often lower than what the ICD
     * actually implements, and vendors expose the same capability under
     * different extension names.  The adapter is now offered whenever the
     * device has a Vulkan driver at all; whether the chosen driver can
     * really drive DXVK is decided by the runtime probe on the driver
     * screen, and the user can switch back if it does not.</p>
     */
    /**
     * Whether this device can give the guest a working VMware SVGA 3D stack.
     *
     * <p>Adreno parts always can: Limbo ships Turnip for them.  Everything
     * else runs on the platform Vulkan HAL, which {@code DriverStore} picks
     * automatically, so the only question is whether such a HAL exists.  The
     * PackageManager feature flag is not trustworthy on many vendor ROMs
     * (MediaTek builds commonly report 1.0/1.1 or nothing at all), hence the
     * extra check for a vulkan.&lt;hw&gt;.so in the vendor partitions.</p>
     */
    public static boolean isVmvgaAvailable(Context context) {
        if (isAdrenoGpu())
            return true;
        if (hasVulkan(context))
            return true;
        if (com.max2idea.android.limbo.driver.DriverStore
                .findSystemVulkanLibrary() != null)
            return true;
        // The software renderer ships its own Vulkan driver, so the 3D entry
        // stays usable on phones with no Vulkan support at all.
        return hasSoftwareVulkan(context);
    }

    /**
     * True when the APK carries the lavapipe ICD.  It is the fallback that
     * makes "VMware SVGA 3D" selectable on devices whose Turnip is too old or
     * whose vendor driver lacks the extensions DXVK needs.
     */
    public static boolean hasSoftwareVulkan(Context context) {
        try {
            java.io.File library = new java.io.File(
                    com.max2idea.android.limbo.files.FileUtils.getNativeLibDir(context),
                    "libvulkan_lvp.so");
            return library.isFile();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * True when the GPU is a Qualcomm Adreno.  kgsl is its kernel driver;
     * a few vendor kernels hide the 3d0 node, so the class directory and
     * the Vulkan HAL name are checked as well.
     */
    public static boolean isAdrenoGpu() {
        if (new java.io.File("/sys/class/kgsl/kgsl-3d0/gpu_model").exists()
                || new java.io.File("/dev/kgsl-3d0").exists()
                || new java.io.File("/sys/class/kgsl").isDirectory())
            return true;
        String hw = systemProperty("ro.hardware.vulkan");
        return hw != null
                && hw.toLowerCase(java.util.Locale.ROOT).contains("adreno");
    }

    private static String systemProperty(String key) {
        try {
            Class<?> cls = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method get = cls.getMethod("get", String.class,
                    String.class);
            Object value = get.invoke(null, key, "");
            return value instanceof String ? (String) value : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** True when the platform reports a Vulkan-capable GPU at all. */
    public static boolean hasVulkan(Context context) {
        if (context == null || android.os.Build.VERSION.SDK_INT < 24)
            return false;
        return context.getPackageManager().hasSystemFeature(
                android.content.pm.PackageManager.FEATURE_VULKAN_HARDWARE_VERSION,
                0x400000);
    }

    /** True when the <em>system</em> Vulkan driver advertises 1.3 or newer. */
    public static boolean hasVulkan13(Context context) {
        if (context == null || android.os.Build.VERSION.SDK_INT < 24)
            return false;
        return context.getPackageManager().hasSystemFeature(
                android.content.pm.PackageManager.FEATURE_VULKAN_HARDWARE_VERSION,
                0x403000);
    }

    /** @return what the settings list should show for a stored adapter value. */
    public static String vgaDisplayName(String value) {
        if (value == null)
            return "";
        // The software renderer is a separate adapter entry: same 3D device,
        // but DXVK talks to lavapipe instead of the GPU.
        if (VmvgaOptions.isVmvga(value) && VmvgaOptions.isSoft(value))
            return "VMware SVGA 3D (Software)";
        // vmvga keeps its 3D/DX options as device properties, so every 3D
        // variant ("vmvga", "vmvga,vgpu=11", ...) shares one list entry.
        if (value.startsWith("vmvga,") && !value.equals("vmvga,3d=off"))
            return "VMware SVGA 3D";
        for (String[] entry : VGA_DISPLAY_NAMES) {
            if (entry[0].equals(value))
                return entry[1];
        }
        return value;
    }

    /** @return the adapter value QEMU expects for a name shown in the list. */
    public static String vgaValueOfDisplay(String display) {
        if (display == null)
            return null;
        for (String[] entry : VGA_DISPLAY_NAMES) {
            if (entry[1].equals(display))
                return entry[0];
        }
        // Already a raw value, e.g. data saved by an older build.
        return display;
    }

    /** Adapter list for the settings spinner, in the same order as getVGAValues. */
    public static ArrayList<String> getVGADisplayValues(Context context) {
        ArrayList<String> displayValues = new ArrayList<>();
        for (String value : getVGAValues(context))
            displayValues.add(vgaDisplayName(value));
        return displayValues;
    }

    /** ati-vga defaults to the Rage 128 Pro when no model is given. */
    public static final String ATI_VGA_DEFAULT = "ati-vga,model=rage128p";

    // ---- x86 firmware (BIOS) ----
    // These strings are stored in the machine database as-is; VMExecutor maps
    // them to the actual -bios parameter.
    /**
     * No -bios at all: only -L points QEMU at the roms directory and QEMU
     * itself picks the firmware that matches the machine type.
     */
    public static final String BIOS_AUTO = "Auto";
    public static final String BIOS_SEABIOS_X86 = "SeaBIOS (x86)";
    public static final String BIOS_SEABIOS_X64 = "SeaBIOS (x64)";
    public static final String BIOS_OVMF_X64 = "OVMF EFI (x64)";

    /** OVMF is shipped as two images: code (read-only) and a vars template. */
    public static final String BIOS_OVMF_CODE_FILE = "ovmf-code.fd";
    public static final String BIOS_OVMF_VARS_TEMPLATE = "ovmf-vars.fd";
    /** Writable copy of the vars template, created on first UEFI boot. */
    public static final String BIOS_OVMF_VARS_FILE = "efi-vars.fd";
    public static final String BIOS_SEABIOS_X86_FILE = "bios.bin";
    public static final String BIOS_SEABIOS_X64_FILE = "bios-256k.bin";

    // ---- ARM firmware (EFI) ----
    /**
     * ARM has no SeaBIOS. A virt machine boots either a kernel handed to QEMU
     * on the command line, or an EFI firmware that then finds the bootloader
     * inside the disk image. "None" is the first case and adds no firmware
     * parameter at all, so -kernel/-initrd/-append keep working exactly as
     * before.
     */
    public static final String BIOS_ARM_NONE = "None";
    public static final String BIOS_ARM_EFI64 = "UEFI ARM64 (AAVMF)";
    public static final String BIOS_ARM_EFI32 = "UEFI ARM32 (AAVMF32)";

    /**
     * EDK2 builds for the two ARM flavours. Both are 64 MiB pflash images and
     * are shipped gzipped in assets/roms because that is a tenth of the size;
     * VMExecutor unpacks one into the roms directory the first time it is
     * selected.
     *
     * <p>The packed files use ".fdz" rather than ".gz": the Gradle asset
     * merger silently gunzips every asset whose name ends in .gz and drops the
     * suffix, which would put 192 MiB of unpacked firmware into every install
     * whether the user ever selects EFI or not.</p>
     */
    public static final String ARM_EFI64_CODE_FILE = "edk2-aarch64-code.fd";
    public static final String ARM_EFI32_CODE_FILE = "edk2-arm-code.fd";
    /** Empty variable store, shared by both flavours. */
    public static final String ARM_EFI_VARS_TEMPLATE = "edk2-arm-vars.fd";
    /** Writable copies, one per flavour so they cannot trample each other. */
    public static final String ARM_EFI64_VARS_FILE = "efi-vars-aarch64.fd";
    public static final String ARM_EFI32_VARS_FILE = "efi-vars-arm.fd";
    /** Suffix of the gzipped copies that ship in assets/roms. */
    public static final String ARM_FIRMWARE_PACKED_SUFFIX = ".fdz";

    public static String[] getBiosValues() {
        if (isArm())
            return new String[]{BIOS_ARM_NONE, BIOS_ARM_EFI64, BIOS_ARM_EFI32};
        return new String[]{BIOS_AUTO, BIOS_SEABIOS_X86, BIOS_SEABIOS_X64, BIOS_OVMF_X64};
    }

    public static boolean isVGADeviceModel(String value) {
        if (value == null)
            return false;
        // ati-vga is split by its "model" property, so accept ati-vga,model=...
        if (value.equals("ati-vga") || value.startsWith("ati-vga,"))
            return true;
        // vmvga carries its 3D/DX options as device properties.
        if (value.equals("vmvga") || value.startsWith("vmvga,"))
            return true;
        for (String model : VGA_DEVICE_MODELS) {
            if (model.equals(value))
                return true;
        }
        return false;
    }

    /**
     * Adapters offered for the ARM targets.
     *
     * <p>-vga is a PC-machine option: the machine instantiates the adapter in
     * its own init(), and no ARM board calls pci_vga_init()/isa_vga_init().
     * Passing -vga std to qemu-system-aarch64 only prints "A -vga option was
     * passed but this machine type does not use that option; No VGA device has
     * been created" and leaves the guest with no framebuffer at all, which is
     * a black screen in Limbo. Every entry below is a device model that is
     * instantiated explicitly with -device and lands on the PCI bus, which
     * virt, versatilepb, vexpress and sbsa-ref all provide.</p>
     */
    private static final String[] ARM_VGA_VALUES = {
            // virtio-gpu is what QEMU recommends for virt and has a driver in
            // every modern ARM guest (Linux, EDK2, Windows on ARM).
            "virtio-gpu-pci",
            "VGA",
            "cirrus-vga",
            "bochs-display",
            "ramfb",
            "secondary-vga",
            "ati-vga,model=rage128p",
            "ati-vga,model=rv100",
            "nvidia-quadro2",
            "nographic"
    };

    public static ArrayList<String> getVGAValues(Context context) {
        if (isArm())
            return new ArrayList<>(Arrays.asList(ARM_VGA_VALUES));

        ArrayList<String> vgaValues = new ArrayList<>();
        if (LimboApplication.arch == Config.Arch.x86 || LimboApplication.arch == Config.Arch.x86_64
                || LimboApplication.arch == Config.Arch.ppc || LimboApplication.arch == Config.Arch.ppc64) {
            vgaValues.add("std");
        }

        // QEMU 11.1.x -vga accepts std|cirrus|vmware|qxl|virtio|none, everything
        // else has to be instantiated as a device model.
        if (LimboApplication.arch == Config.Arch.x86 || LimboApplication.arch == Config.Arch.x86_64) {
            vgaValues.add("cirrus");
            vgaValues.add("vmware");
            // No QXL: CONFIG_QXL depends on SPICE and this build has no SPICE
            // support, so the device is simply not compiled in. Offering it
            // only produced a "Property 'qxl' not found" style startup error.
            vgaValues.add("virtio");
            if (QemuVersions.isLegacy()) {
                // 2.9.1 predates ati-vga, nvidia-quadro2, bochs-display,
                // secondary-vga and ramfb, so only the classic adapters are
                // offered for that runtime.
            } else {
                // QEMU 11.1.3 ati-vga is a single device whose two chipsets are
                // selected through the "model" property (hw/display/ati.c
                // ati_model_aliases): rage128p (default) and rv100.
                vgaValues.add("ati-vga,model=rage128p");
                vgaValues.add("ati-vga,model=rv100");
                // NV15 (GeForce2 GTS / Quadro2 Pro), contributed device model.
                vgaValues.add("nvidia-quadro2");
                // VMware SVGA 3D, the qemus/qemu-vmvga implementation. Full
                // 2D command stack (rect/blit/glyph/cursor/offscreen) and a
                // Vulkan-backed 3D renderer (DXVK). The two entries are the
                // same device with 3d=off/on, and they no longer blend into
                // each other: the 3D entry fails to start when DXVK cannot
                // initialise instead of degrading to 2D, so the 2D-only
                // SVGA II stays selectable on every device, while the 3D
                // entry is offered only where a Vulkan driver exists.
                vgaValues.add("vmvga,3d=off");
                if (isVmvgaAvailable(context)) {
                    vgaValues.add("vmvga");
                    // Same 3D device with DXVK switched to lavapipe. Offered
                    // as its own adapter entry so the choice is visible
                    // before starting the VM, not hidden behind a check box.
                    if (hasSoftwareVulkan(context))
                        vgaValues.add("vmvga,soft=on");
                }
                vgaValues.add("virtio-gpu-pci");
                vgaValues.add("virtio-vga");
                vgaValues.add("bochs-display");
                vgaValues.add("secondary-vga");
                vgaValues.add("ramfb");
            }
        }

        //override vga for sun4m (32bit) machines to cg3
        if (LimboApplication.arch == Config.Arch.sparc || LimboApplication.arch == Config.Arch.sparc64) {
            vgaValues.add("cg3");
        }

        //XXX: some archs don't support vga on QEMU like SPARC64
        vgaValues.add("nographic");

        //TODO: Add XEN???
        // "xenfb"
        return vgaValues;
    }

    public static ArrayList<String> getKeyboardValues(Context context) {
        ArrayList<String> arrList = new ArrayList<>();
        arrList.add("en-us");
        return arrList;
    }

    /**
     * Keyboard controller shown to the guest. "ps2" is the machine type's own
     * i8042 and emits no -device at all, mirroring how the mouse list works.
     *
     * <p>It is only offered for the PC targets. No ARM board builds an i8042
     * (the aarch64 target has no ISA bus at all), so "ps2" there silently
     * produced a guest with no keyboard; ARM only lists real device models.</p>
     */
    public static ArrayList<String> getKeyboardDeviceValues(Context context) {
        ArrayList<String> arrList = new ArrayList<>();
        if (!isArm())
            arrList.add("ps2");
        arrList.add("usb-kbd");
        // Needs a guest-side virtio-input driver: built in on Linux, an extra
        // driver package on Windows. 2.9.1 has no virtio-input at all.
        if (!QemuVersions.isLegacy())
            arrList.add("virtio-keyboard-pci");
        return arrList;
    }

    public static ArrayList<String> getMouseValues(Context context) {
        ArrayList<String> arrList = new ArrayList<>();
        // Same reasoning as the keyboard list: ARM has no i8042 to fall back
        // on, so the PC-only "ps2" entry is not shown there. The tablet goes
        // first on ARM because it is also the value new machines get, and it
        // is the one that maps the touch screen to the guest pointer 1:1.
        if (!isArm())
            arrList.add("ps2");
        if (isArm())
            arrList.add("usb-tablet" + " " + context.getString(R.string.fixesMouseParen));
        arrList.add("usb-mouse");
        if (!isArm())
            arrList.add("usb-tablet" + " " + context.getString(R.string.fixesMouseParen));
        // virtio input pairs behave like their USB counterparts but need a
        // guest-side virtio-input driver (in-tree on Linux, extra on Windows).
        // 2.9.1 has no virtio-input at all.
        if (!QemuVersions.isLegacy()) {
            arrList.add("virtio-mouse-pci");
            arrList.add("virtio-tablet-pci");
        }
        return arrList;
    }

    public static ArrayList<String> getUIValues() {
        ArrayList<String> arrList = new ArrayList<>();
        arrList.add("VNC");
        if (Config.enable_SDL) {
            // ldsp 只编进 11.x 引擎，2.9.1 选了也会被 VMExecutor 回落到 SDL，
            // 所以老引擎下不摆这一项
            if (!QemuVersions.isLegacy()) {
                arrList.add(Config.UI_LIMBO_GL);
            }
            arrList.add("SDL");
        }
        return arrList;
    }

    public static ArrayList<String> getMachineValues(Context context) {
        ArrayList<String> machinesList = new ArrayList<>();
        machinesList.add("None");
        machinesList.add("New");
        return machinesList;
    }

    public static ArrayList<String> getCpuValues(Context context) {
        ArrayList<String> arrList = new ArrayList<>();
        switch (LimboApplication.arch) {
            case x86:
            case x86_64:
                arrList.add("Default");
                arrList.addAll(Arrays.asList(Installer.getAttrs(context, QemuVersions.isLegacy() ? R.raw.x86_cpu_291 : R.raw.x86_cpu)));
                break;
            case arm:
            case arm64:
                arrList.add("Default");
                arrList.addAll(Arrays.asList(Installer.getAttrs(context, R.raw.arm_cpu)));
                break;
            case ppc:
            case ppc64:
                arrList.add("Default");
                arrList.addAll(Arrays.asList(Installer.getAttrs(context, R.raw.ppc_cpu)));
                break;
            case sparc:
            case sparc64:
                arrList.add("Default");
                arrList.addAll(Arrays.asList(Installer.getAttrs(context, R.raw.arm_cpu)));
                break;
        }

        if (LimboApplication.arch == Config.Arch.x86 || LimboApplication.arch == Config.Arch.x86_64
                || LimboApplication.arch == Config.Arch.arm || LimboApplication.arch == Config.Arch.arm64)
            arrList.add("host");
        return arrList;
    }

    public static ArrayList<String> getMachineTypeValues(Context context) {
        ArrayList<String> arrList = new ArrayList<>();
        switch (LimboApplication.arch) {
            case x86:
            case x86_64:
                arrList.add("Default");
                arrList.addAll(Arrays.asList(Installer.getAttrs(context, QemuVersions.isLegacy() ? R.raw.x86_machine_types_291 : R.raw.x86_machine_types)));
                break;
            case arm:
            case arm64:
                // "Default" keeps -M off the command line so QEMU picks its
                // own default, which for both ARM flavours is "virt" - the
                // only board that can boot a modern Linux image.
                arrList.add("Default");
                arrList.addAll(Arrays.asList(Installer.getAttrs(context, R.raw.arm_machine_types)));
                break;
            case ppc:
            case ppc64:
                arrList.add("Default");
                arrList.addAll(Arrays.asList(Installer.getAttrs(context, R.raw.ppc_machine_types)));
                break;
            case sparc:
            case sparc64:
                arrList.add("Default");
                arrList.addAll(Arrays.asList(Installer.getAttrs(context, R.raw.sparc_machine_types)));
                break;
        }
        return arrList;
    }
}

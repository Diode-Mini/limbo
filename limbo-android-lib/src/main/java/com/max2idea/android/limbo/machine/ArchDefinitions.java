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

    public static ArrayList<String> getSoundcards(Context context) {
        ArrayList<String> commonSoundcards = new ArrayList<>();
        commonSoundcards.addAll(Arrays.asList(Installer.getAttrs(context,
                QemuVersions.isLegacy() ? R.raw.common_soundcards_291 : R.raw.common_soundcards)));
        return commonSoundcards;
    }

    public static ArrayList<String> getNetworkDevices(Context context) {
        ArrayList<String> commonNetworkCards = new ArrayList<>();
        commonNetworkCards.addAll(Arrays.asList(Installer.getAttrs(context,
                QemuVersions.isLegacy() ? R.raw.common_nic_cards_291 : R.raw.common_nic_cards)));

        ArrayList<String> networkCards = new ArrayList<>();
        switch (LimboApplication.arch) {
            case x86:
            case x86_64:
                networkCards.add("Default");
                networkCards.addAll(commonNetworkCards);
                break;
            case arm:
            case arm64:
                networkCards.add("Default");
                networkCards.addAll(commonNetworkCards);
                networkCards.addAll(Arrays.asList(Installer.getAttrs(context, R.raw.arm_nic_cards)));
                break;
            case ppc:
            case ppc64:
                networkCards.add("Default");
                networkCards.addAll(commonNetworkCards);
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
            "ati-vga", "nvidia-quadro2", "virtio-gpu-pci", "virtio-vga",
            "bochs-display", "secondary-vga", "ramfb"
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
    };

    /** @return what the settings list should show for a stored adapter value. */
    public static String vgaDisplayName(String value) {
        if (value == null)
            return "";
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

    public static String[] getBiosValues() {
        return new String[]{BIOS_AUTO, BIOS_SEABIOS_X86, BIOS_SEABIOS_X64, BIOS_OVMF_X64};
    }

    public static boolean isVGADeviceModel(String value) {
        if (value == null)
            return false;
        // ati-vga is split by its "model" property, so accept ati-vga,model=...
        if (value.equals("ati-vga") || value.startsWith("ati-vga,"))
            return true;
        for (String model : VGA_DEVICE_MODELS) {
            if (model.equals(value))
                return true;
        }
        return false;
    }

    public static ArrayList<String> getVGAValues(Context context) {
        ArrayList<String> vgaValues = new ArrayList<>();
        if (LimboApplication.arch == Config.Arch.x86 || LimboApplication.arch == Config.Arch.x86_64
                || LimboApplication.arch == Config.Arch.arm || LimboApplication.arch == Config.Arch.arm64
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

        if (LimboApplication.arch == Config.Arch.arm || LimboApplication.arch == Config.Arch.arm64) {
            vgaValues.add("virtio-gpu-pci");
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
     */
    public static ArrayList<String> getKeyboardDeviceValues(Context context) {
        ArrayList<String> arrList = new ArrayList<>();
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
        arrList.add("ps2");
        arrList.add("usb-mouse");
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
        if (Config.enable_SDL)
            arrList.add("SDL");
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

/*
 Copyright (C) Max Kastanas 2012

 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.

 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.

 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place, Suite 330, Boston, MA  02111-1307  USA
 *
 */
package com.max2idea.android.limbo.machine;

/**
 * Reads and writes the device properties carried by the "vmvga" video adapter
 * value.
 *
 * <p>The VMware SVGA II/3D device takes its 3D switch and its emulated Direct3D
 * level as qdev properties, so the machine stores them as a comma separated
 * suffix of the adapter value itself: {@code vmvga,vgpu=11} or
 * {@code vmvga,3d=off}. Keeping them in the existing VGA column means old
 * machines keep loading and no schema migration is needed.</p>
 */
public final class VmvgaOptions {

    /** Values accepted by vmvga's "vgpu" property, in display order. */
    public static final String[] VGPU_VALUES = {"auto", "9", "10", "11"};
    public static final String[] VGPU_LABELS = {
            "Auto", "Direct3D 9", "Direct3D 10", "Direct3D 11"
    };

    private VmvgaOptions() {
    }

    public static boolean isVmvga(String vga) {
        return vga != null && (vga.equals("vmvga") || vga.startsWith("vmvga,"));
    }

    /** The device defaults to 3D on, so only an explicit "3d=off" turns it off. */
    public static boolean is3dOn(String vga) {
        String value = param(vga, "3d");
        return !"off".equalsIgnoreCase(value);
    }

    public static String getVgpu(String vga) {
        String value = param(vga, "vgpu");
        return value == null || value.isEmpty() ? "auto" : value;
    }

    /**
     * True when this machine renders the 3D commands with the software
     * Vulkan driver (lavapipe) instead of the GPU.
     *
     * <p>Stored as {@code soft=on} in the adapter value, next to the 3D
     * switch, so the setting travels with the machine and needs no schema
     * migration.  It only means anything while 3D is on.</p>
     */
    public static boolean isSoft(String vga) {
        return "on".equalsIgnoreCase(param(vga, "soft"));
    }

    public static String set3d(String vga, boolean on) {
        if (!isVmvga(vga))
            return vga;
        return build(on, isSoft(vga), getVgpu(vga));
    }

    public static String setVgpu(String vga, String vgpu) {
        if (!isVmvga(vga))
            return vga;
        return build(is3dOn(vga), isSoft(vga), vgpu);
    }

    public static String setSoft(String vga, boolean soft) {
        if (!isVmvga(vga))
            return vga;
        return build(is3dOn(vga), soft, getVgpu(vga));
    }

    public static int vgpuIndex(String vgpu) {
        for (int i = 0; i < VGPU_VALUES.length; i++) {
            if (VGPU_VALUES[i].equals(vgpu))
                return i;
        }
        return 0;
    }

    private static String build(boolean on3d, boolean soft, String vgpu) {
        StringBuilder value = new StringBuilder("vmvga");
        if (!on3d)
            value.append(",3d=off");
        if (on3d && soft)
            value.append(",soft=on");
        if (vgpu != null && !vgpu.isEmpty() && !vgpu.equals("auto"))
            value.append(",vgpu=").append(vgpu);
        return value.toString();
    }

    private static String param(String vga, String key) {
        if (!isVmvga(vga) || vga.indexOf(',') < 0)
            return null;
        String prefix = key + "=";
        String[] parts = vga.split(",");
        for (int i = 1; i < parts.length; i++) {
            if (parts[i].startsWith(prefix))
                return parts[i].substring(prefix.length());
        }
        return null;
    }
}

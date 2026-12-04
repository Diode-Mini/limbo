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
 * Which video adapters expose a settable amount of VRAM, and what values they
 * accept.
 *
 * <p>QEMU applies the size through {@code -global <driver>.vgamem_mb=<n>},
 * which reaches the adapter that {@code -vga} created as well, so the existing
 * command line does not have to change shape.
 *
 * <p>The ranges are not guesses, they come from the device code in this tree:
 * <ul>
 *   <li>{@code hw/display/vga.c:2249} clamps every VGACommonState to 1..512 MB
 *       and rounds up to a power of two.</li>
 *   <li>{@code hw/display/cirrus_vga.c:3116} rejects anything that is not
 *       exactly 4, 8 or 16 MB.</li>
 *   <li>{@code hw/display/ati.c} accepts 16..512 MB.</li>
 *   <li>{@code hw/display/nvidia_quadro2.c} rejects anything outside 16..128 MB
 *       and anything that is not a power of two.</li>
 *   <li>{@code hw/display/virtio-vga.c:109} hard-codes 8 MB in realize(),
 *       overwriting any property, so virtio-vga is deliberately absent.</li>
 * </ul>
 */
public final class VgaMemory {

    public static final class Support {
        /** Device type passed to -global, e.g. "VGA" or "cirrus-vga". */
        public final String driver;
        /** Sizes in MB this adapter accepts. */
        public final int[] values;

        private Support(String driver, int... values) {
            this.driver = driver;
            this.values = values;
        }

        public boolean accepts(int megabytes) {
            for (int value : values) {
                if (value == megabytes)
                    return true;
            }
            return false;
        }
    }

    private static final int[] VGA_RANGE = {4, 8, 16, 32, 64, 128, 256, 512};
    private static final int[] CIRRUS_RANGE = {4, 8, 16};
    private static final int[] ATI_RANGE = {16, 32, 64, 128, 256, 512};
    private static final int[] NVIDIA_RANGE = {16, 32, 64, 128};

    private VgaMemory() {
    }

    /**
     * @param vga value of the video adapter setting, possibly carrying device
     *            properties such as "ati-vga,model=rv100"
     * @return the supported sizes, or null when the adapter has a fixed amount
     * of memory (virtio, virtio-gpu-pci, none, nographic, ...)
     */
    public static Support of(String vga) {
        if (vga == null)
            return null;
        String id = vga.trim();
        // ati-vga carries its chipset in the property list, so match the prefix.
        if (id.equals("ati-vga") || id.startsWith("ati-vga,"))
            return new Support("ati-vga", ATI_RANGE);
        // "qxl" is remapped to std at startup (this build has no SPICE) and
        // "Default" lets QEMU instantiate the standard adapter, so both end up
        // as a plain VGA device. "VGA" is the same adapter spelled as a device
        // model, which is how the ARM targets have to request it.
        if (id.equals("std") || id.equals("qxl") || id.equals("Default")
                || id.equals("VGA"))
            return new Support("VGA", VGA_RANGE);
        if (id.equals("nvidia-quadro2"))
            return new Support("nvidia-quadro2", NVIDIA_RANGE);
        if (id.equals("cirrus") || id.equals("cirrus-vga"))
            return new Support("cirrus-vga", CIRRUS_RANGE);
        if (id.equals("vmware"))
            return new Support("vmware-svga", VGA_RANGE);
        // vmvga is the qemus/qemu-vmvga SVGA-II implementation. It derives
        // from VGACommonState, so the same 1..512 MB clamp and power-of-two
        // rounding applies; the device default is 16 MB. It may carry the
        // 3d/vgpu properties appended by the machine settings.
        if (id.equals("vmvga") || id.startsWith("vmvga,"))
            return new Support("vmvga", VGA_RANGE);
        return null;
    }

    /** Default size QEMU picks when no property is given, for display purposes. */
    public static int defaultMb(String vga) {
        if (vga == null)
            return 0;
        String id = vga.trim();
        if (id.equals("cirrus") || id.equals("cirrus-vga"))
            return 4;
        if (id.equals("std") || id.equals("VGA") || id.equals("vmware")
                || id.equals("vmvga") || id.startsWith("vmvga,")
                || id.equals("ati-vga") || id.startsWith("ati-vga,"))
            return 16;
        // Quadro2 Pro shipped with 64 MB and the device defaults to that.
        if (id.equals("nvidia-quadro2"))
            return 64;
        return 0;
    }
}

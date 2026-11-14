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

 */
package com.max2idea.android.limbo.machine;

/**
 * Storage bus / controller model shared by the settings UI and the QEMU
 * command line builder.
 *
 * <p>The value stored in the machine database is the plain bus name for every
 * bus that has a single controller ({@code ide}, {@code sata}, {@code nvme},
 * {@code virtio}, {@code usb}, {@code none}) and {@code scsi:<device>} for the
 * SCSI family, because SCSI needs an explicit host adapter.</p>
 *
 * <p>QEMU's own {@code if=scsi} is deprecated and only creates an LSI 53C895A
 * behind the user's back, so this class never emits it.</p>
 */
public final class MachineInterface {

    public static final String IDE = "ide";
    public static final String SATA = "sata";
    public static final String NVME = "nvme";
    public static final String VIRTIO = "virtio";
    public static final String USB = "usb";
    public static final String NONE = "none";

    private static final String SCSI_PREFIX = "scsi:";

    /** Default SCSI host adapter: paravirtualised, fastest with a guest driver. */
    public static final String SCSI_DEFAULT = "virtio-scsi-pci";

    private MachineInterface() {
    }

    /** One entry of the first level (bus) list. */
    public static final class Bus {
        public final String id;
        public final String label;

        Bus(String id, String label) {
            this.id = id;
            this.label = label;
        }
    }

    /** One SCSI host adapter, shown in the second level list. */
    public static final class Controller {
        public final String device;
        public final String note;

        Controller(String device, String note) {
            this.device = device;
            this.note = note;
        }
    }

    private static final Bus[] DISK_BUSES = {
            new Bus(IDE, "IDE"),
            new Bus(SATA, "SATA (AHCI)"),
            new Bus(SCSI_PREFIX + SCSI_DEFAULT, "SCSI"),
            new Bus(NVME, "NVMe"),
            new Bus(VIRTIO, "virtio-blk"),
            new Bus(USB, "USB"),
            new Bus(NONE, "none"),
    };

    /** NVMe has no optical device model, so CD-ROMs do not get that bus. */
    private static final Bus[] CDROM_BUSES = {
            new Bus(IDE, "IDE"),
            new Bus(SATA, "SATA (AHCI)"),
            new Bus(SCSI_PREFIX + SCSI_DEFAULT, "SCSI"),
            new Bus(USB, "USB"),
            new Bus(NONE, "none"),
    };

    public static Bus[] getBuses(boolean cdrom) {
        return cdrom ? CDROM_BUSES : DISK_BUSES;
    }

    private static final Controller[] SCSI_CONTROLLERS = {
            new Controller("virtio-scsi-pci", "半虚拟化，性能最好，需 guest 驱动"),
            new Controller("lsi53c895a", "LSI 53C895A，兼容性最好，老系统首选"),
            new Controller("lsi53c810", "LSI 53C810，更老的 SCSI 卡"),
            new Controller("megasas", "LSI MegaRAID SAS 1078"),
            new Controller("mptsas1068", "LSI SAS 1068"),
            new Controller("dc390", "Tekram DC390 / AMD 53C974"),
    };

    public static Controller[] getScsiControllers() {
        return SCSI_CONTROLLERS;
    }

    public static Controller getScsiController(String device) {
        for (Controller controller : SCSI_CONTROLLERS) {
            if (controller.device.equals(device))
                return controller;
        }
        return null;
    }

    public static String scsi(String controller) {
        return SCSI_PREFIX + controller;
    }

    public static boolean isScsi(String value) {
        return value != null && value.startsWith(SCSI_PREFIX);
    }

    public static String scsiController(String value) {
        if (!isScsi(value))
            return SCSI_DEFAULT;
        String controller = value.substring(SCSI_PREFIX.length());
        return controller.isEmpty() ? SCSI_DEFAULT : controller;
    }

    /** Bus name without the SCSI controller suffix. */
    public static String busOf(String value) {
        if (value == null || value.isEmpty())
            return IDE;
        if (isScsi(value))
            return "scsi";
        return value;
    }

    /**
     * Text shown in the settings row: bare bus name, except SCSI where the
     * adapter is part of the choice and has to stay visible.
     */
    public static String displayName(String value) {
        if (isScsi(value))
            return "SCSI (" + scsiController(value) + ")";
        return value == null || value.isEmpty() ? IDE : value;
    }
}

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
package com.max2idea.android.limbo.jni;

import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;

import com.limbo.emu.lib.R;
import com.max2idea.android.limbo.files.FileUtils;
import com.max2idea.android.limbo.machine.ArchDefinitions;
import com.max2idea.android.limbo.machine.MachineAction;
import com.max2idea.android.limbo.machine.MachineController;
import com.max2idea.android.limbo.machine.MachineExecutor;
import com.max2idea.android.limbo.machine.MachineInterface;
import com.max2idea.android.limbo.machine.MachineProperty;
import com.max2idea.android.limbo.machine.VgaMemory;
import com.max2idea.android.limbo.main.Config;
import com.max2idea.android.limbo.main.LimboApplication;
import com.max2idea.android.limbo.main.LimboSDLActivity;
import com.max2idea.android.limbo.main.LimboSettingsManager;
import com.max2idea.android.limbo.main.QemuVersions;
import com.max2idea.android.limbo.qmp.QmpClient;
import com.max2idea.android.limbo.toast.ToastUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;


/**
 * Class is used to start and stop the qemu process and communicate file descriptions, mouse,
 * and keyboard events.
 */
public class VMExecutor extends MachineExecutor {
    private static final String TAG = "VMExecutor";

    /* The optical drives sit on drive index 2 and 3, but their block backend
     * ids must not follow that index: the GUI talks to them by id, so the two
     * names are fixed.  They used to be built as "limbo-cd" + index, which
     * produced limbo-cd2/limbo-cd3 while the GUI asked for limbo-cd0 and QMP
     * answered "device not found". */
    private static final int CD_DRIVE_INDEX = 2;
    private static final int CD2_DRIVE_INDEX = 3;
    private static final String CD_DRIVE_PREFIX = "limbo-cd";
    private static final String cdDeviceName = CD_DRIVE_PREFIX + "0";
    private static final String cd2DeviceName = CD_DRIVE_PREFIX + "1";
    private static final String fdaDeviceName = "floppy0";
    private static final String fdbDeviceName = "floppy1";
    private static final String sdDeviceName = "sd0";
    private static int vm_width;
    private static int vm_height;
    /** Controllers already emitted on the current command line, by qdev id. */
    private final Set<String> createdControllers = new HashSet<>();
    /** Next free AHCI port, shared by disks and optical drives. */
    private int ahciPort;
    //TODO: make this a proper singleton but the views should not be able to access it
    private static VMExecutor mInstance;

    VMExecutor(MachineController machineController) {
        super(machineController);
        mInstance = this;
    }

    /**
     * This function is called when the machine resolution changes. This is called from SDL compat
     * extensions, see folder jni/compat/sdl-extensions
     *
     * @param width  Width
     * @param height Height
     */
    public static void onVMResolutionChanged(int width, int height) {
        vm_width = width;
        vm_height = height;
        mInstance.onResolutionChanged(vm_width, vm_height);
    }

    //JNI Methods
    private native String start(String storage_dir, String base_dir,
                                String lib_filename, String lib_path,
                                int sdl_scale_hint, String log_path,
                                Object[] params);

    private native String stop(int restart);

    public native void setSDLRefreshRateDefault(int value);

    public native void setSDLRefreshRateIdle(int value);

    public native int getSDLRefreshRateDefault();

    public native int getSDLRefreshRateIdle();

    public native void nativeIgnoreBreakpointInvalidate(int value);

    public native void nativeMouseEvent(int button, int action, int relative, int x, int y);

    public native void nativeMouseBounds(int xmin, int xmax, int ymin, int ymax);

    public native void nativeFullscreen();

    public native void nativeRefreshScreen(int value);

    /**
     * Creates a disk image using QEMU's own block layer, i.e. the same code
     * path "qemu-img create" uses. Requires the QEMU shared object, which is
     * loaded on demand. Any size and any format compiled into this build can
     * be produced; no pre-made templates are involved.
     *
     * @param imagePath absolute path of the image to create
     * @param format    QEMU format name: qcow2, vmdk, vdi, vpc, raw, ...
     * @param sizeBytes virtual size in bytes
     * @param options   driver options, e.g. "preallocation=metadata" (may be "")
     * @return null on success, otherwise a message suitable for the user
     */
    public static String createDiskImage(String imagePath, String format,
                                         long sizeBytes, String options) {
        Context context = LimboApplication.getInstance();
        String libDir = context.getApplicationInfo().nativeLibraryDir;
        File exe = new File(libDir, QEMU_IMG);
        if (!exe.isFile()) {
            return "qemu-img was not packaged (" + exe.getAbsolutePath() + ")";
        }
        // The installer extracts native libraries with the executable bit set,
        // but an in-place upgrade or a sideloaded install can leave it off.
        if (!exe.canExecute() && !exe.setExecutable(true, false)) {
            return "cannot execute " + exe.getAbsolutePath();
        }

        List<String> cmd = new ArrayList<>();
        cmd.add(exe.getAbsolutePath());
        cmd.add("create");
        cmd.add("-f");
        cmd.add(format);
        if (options != null && !options.isEmpty()) {
            cmd.add("-o");
            cmd.add(options);
        }
        cmd.add(imagePath);
        cmd.add(Long.toString(sizeBytes));

        ProcessBuilder builder = new ProcessBuilder(cmd);
        builder.redirectErrorStream(true);
        // qemu-img links against glib & friends, which live next to it in the
        // native library directory; the Android linker honours LD_LIBRARY_PATH.
        builder.environment().put("LD_LIBRARY_PATH", libDir);
        builder.environment().put("TMPDIR", context.getCacheDir().getAbsolutePath());
        builder.environment().put("HOME", context.getFilesDir().getAbsolutePath());

        StringBuilder output = new StringBuilder();
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            return "cannot start qemu-img: " + e.getMessage();
        }

        // Read to EOF before waiting: the child prints at most a few lines, and
        // draining first also means a full pipe can never deadlock us.
        try {
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream()));
            String line;
            while ((line = reader.readLine()) != null) {
                output.append(line).append('\n');
            }
            reader.close();
            int code = process.waitFor();
            return code == 0 ? null : output.toString().trim();
        } catch (IOException e) {
            process.destroy();
            return "qemu-img failed: " + e.getMessage();
        } catch (InterruptedException e) {
            process.destroy();
            Thread.currentThread().interrupt();
            return "qemu-img was interrupted";
        }
    }

    private static final String QEMU_IMG = "libqemuimg.so";

    /**
     * Prints parameters in qemu format
     *
     * @param params Parameters to be printed
     */
    public void printParams(String[] params) {
        Log.d(TAG, "Params:");
        for (int i = 0; i < params.length; i++) {
            Log.d(TAG, i + ": " + params[i]);
        }
    }

    // Translate to QEMU format
    private String getSoundCard() {
        /*
         * VNC carries no audio, and the SDL audio backend cannot open a device
         * outside the SDL activity: SDLAudioManager never receives a context in
         * VNC mode, so "-audiodev sdl" fails during initialisation and QEMU
         * drops it with an error. The card setting is kept in the profile, but
         * nothing is emitted while VNC is selected.
         */
        if (getMachine().getEnableVNC() == 1)
            return null;
        if (Config.enableSDLSound && getMachine().getSoundCard() != null
                && !getMachine().getSoundCard().toLowerCase().equals("none"))
            return getMachine().getSoundCard();
        return null;
    }

    private static String getQemuLibrary() {
        // The 2.9.1 runtime only contains the x86_64 system emulator; an i386
        // guest runs on it as well, so both x86 flavours map onto that library.
        if (QemuVersions.isLegacy()
                && (LimboApplication.arch == Config.Arch.x86
                    || LimboApplication.arch == Config.Arch.x86_64))
            return "libqemu291-system-x86_64.so";
        switch (LimboApplication.arch) {
            case x86:
                return "libqemu-system-i386.so";
            case x86_64:
                return "libqemu-system-x86_64.so";
            case arm:
                return "libqemu-system-arm.so";
            case arm64:
                return "libqemu-system-aarch64.so";
            case ppc:
                return "libqemu-system-ppc.so";
            case ppc64:
                return "libqemu-system-ppc64.so";
            case sparc:
                return "libqemu-system-sparc.so";
            case sparc64:
                return "libqemu-system-sparc64.so";
            default:
                throw new IllegalStateException("Unexpected value: " + LimboApplication.arch);
        }
    }

    /**
     * True when the 2.9.1 runtime is selected. Its command line differs in a
     * few places: no -nic, no -audiodev, no file: migration, and the SDL
     * display has no "gl" property.
     */
    private static boolean legacyQemu() {
        return QemuVersions.isLegacy();
    }

    private String[] prepareParams(Context context) throws Exception {
        ArrayList<String> paramsList = new ArrayList<>();
        paramsList.add(getQemuLibrary());
        addUIOptions(context, paramsList);
        addCpuBoardOptions(paramsList);
        addDrives(paramsList);
        addRemovableDrives(paramsList);
        addBootOptions(paramsList);
        addBiosOptions(paramsList);
        addGraphicsOptions(paramsList);
        addAudioOptions(paramsList);
        addNetworkOptions(paramsList);
        addGenericOptions(context, paramsList);
        addStateOptions(paramsList);
        addAdvancedOptions(paramsList);
        addAccelerationOptions(paramsList);
        return paramsList.toArray(new String[0]);
    }

    /**
     * Adds the vm state file description to the qemu parameters for resuming the vm
     *
     * @param paramsList Existing parameter list to be passed to qemu
     */
    private void addStateOptions(ArrayList<String> paramsList) {
        // 2.9.1 has no file: migration protocol, so a saved stream cannot be
        // replayed into it. Saving is disabled for that runtime in the UI.
        if (legacyQemu())
            return;
        String machineName = getMachine() == null ? null : getMachine().getName();
        if (!com.max2idea.android.limbo.machine.VmStateManager.isSaved(machineName)) {
            // QEMU deleted the file after a previous successful restore;
            // bring the SQLite flag back in sync. Never delete it from here.
            com.max2idea.android.limbo.machine.VmStateManager.reconcileFlag(machineName);
            return;
        }
        java.io.File state = com.max2idea.android.limbo.machine.VmStateManager.getStateFile(machineName);
        paramsList.add("-incoming");
        paramsList.add("file:" + state.getAbsolutePath());
        Log.d(TAG, "Restoring VM state from " + state.getAbsolutePath());
        // QEMU itself removes the state file once the incoming stream has been
        // fully loaded and the VM is confirmed running (migration/file.c).
        // No fixed timer and no QMP polling: if the restore fails or is
        // interrupted, the snapshot is kept so the next start can retry it.
    }

    private void addUIOptions(Context context, ArrayList<String> paramsList) {
        if (MachineController.getInstance().isVNCEnabled()) {
            paramsList.add("-vnc");
            String vncParam = "";
            if (LimboSettingsManager.getVNCEnablePassword(context)) {
                //TODO: Allow connections from External
                // Use with x509 auth and TLS for encryption
                vncParam += ":1";
            } else {
                // Allow connections only from localhost using localsocket without
                // a password
                vncParam += Config.defaultVNCHost + ":" + Config.defaultVNCPort;
            }
            if (LimboSettingsManager.getVNCEnablePassword(context))
                vncParam += ",password";

            paramsList.add(vncParam);

            //Allow monitor console though it's only supported for VNC, SDL for android doesn't support
            // more than 1 window
            paramsList.add("-monitor");
            paramsList.add("vc");

        } else {
            //XXX: monitor, serial, and parallel display crashes cause SDL doesn't support more than 1 window
            paramsList.add("-monitor");
            paramsList.add("none");

            paramsList.add("-serial");
            paramsList.add("none");

            paramsList.add("-parallel");
            paramsList.add("none");
        }

        if (getMachine().getKeyboard() != null) {
            paramsList.add("-k");
            paramsList.add(getMachine().getKeyboard());
        }

        // The USB host controller is chosen in the advanced settings. The
        // default ("none" internally, shown as "Default") adds no -device at
        // all, so the machine type keeps the controller it builds in.
        String usbController = getMachine().getUsbController();
        if (usbController != null && !usbController.isEmpty()
                && !usbController.equalsIgnoreCase("none")) {
            paramsList.add("-device");
            paramsList.add(usbController);
        }

        if (getMachine().getMouse() != null && !getMachine().getMouse().equals("ps2")) {
            paramsList.add("-device");
            paramsList.add(getMachine().getMouse());
        }

        // Keyboard controller, same convention as the mouse: "ps2" keeps the
        // i8042 the machine type already builds, anything else is passed on.
        String keyboardDevice = getMachine().getKeyboardDevice();
        if (keyboardDevice != null && !keyboardDevice.isEmpty() && !keyboardDevice.equals("ps2")) {
            paramsList.add("-device");
            paramsList.add(keyboardDevice);
        }
    }

    /**
     * Splits the "extra params" box the way a shell would, so that
     * <code>-device "foo,bar=baz qux"</code> keeps the quoted part as a single
     * argv entry.  QEMU receives an argv array over JNI, so there is no shell
     * to do this for us: a plain split(" ") used to hand "efg" to QEMU as a
     * bare argument, which it then tried to open as a file.
     *
     * Supported: "..." and '...' quoting, \" \' \\ and backslash-space
     * escapes.  A backslash in front of anything else is left as-is so that
     * Windows-style paths such as C:\images\x.vhd survive untouched.
     * An unterminated quote simply swallows the rest of the line instead of
     * throwing, matching what users expect from a config box.
     */
    static List<String> splitExtraParams(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) {
            return out;
        }
        StringBuilder cur = new StringBuilder();
        boolean hasToken = false;
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == '\\' && i + 1 < s.length()) {
                    char n = s.charAt(i + 1);
                    if (n == quote || n == '\\') {
                        cur.append(n);
                        i++;
                        continue;
                    }
                    cur.append(c);
                    continue;
                }
                if (c == quote) {
                    quote = 0;
                    continue;
                }
                cur.append(c);
            } else if (c == '"' || c == '\'') {
                quote = c;
                hasToken = true;
            } else if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(i + 1);
                if (n == '"' || n == '\'' || n == '\\' || n == ' ') {
                    cur.append(n);
                    i++;
                    hasToken = true;
                } else {
                    cur.append(c);
                    hasToken = true;
                }
            } else if (Character.isWhitespace(c)) {
                if (hasToken) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    hasToken = false;
                }
            } else {
                cur.append(c);
                hasToken = true;
            }
        }
        if (hasToken) {
            out.add(cur.toString());
        }
        return out;
    }

    private void addAdvancedOptions(ArrayList<String> paramsList) {

        String extra = getMachine().getExtraParams();
        if (extra != null && !extra.trim().equals("")) {
            paramsList.addAll(splitExtraParams(extra));
        }
    }

    /** id of the audiodev we create for every VM with a sound card. */
    private static final String AUDIODEV_ID = "limbo-audio";

    /** Maps our sound card model names onto 2.9.1's -soundhw names. */
    private static String legacySoundHw(String soundCard) {
        switch (soundCard) {
            case "AC97":
                return "ac97";
            case "ES1370":
                return "es1370";
            case "intel-hda":
                return "hda";
            case "sb16":
            case "adlib":
            case "gus":
            case "cs4231a":
            case "isa-pcspk":
                return soundCard;
            default:
                // virtio-sound-* and other post-2.9 models have no equivalent.
                return null;
        }
    }

    private void addAudioOptions(ArrayList<String> paramsList) {
        String soundCard = getSoundCard();
        if (soundCard == null || soundCard.equals("") || soundCard.equalsIgnoreCase("None"))
            return;

        if (legacyQemu()) {
            // 2.9.1 has no -audiodev at all: the backend is picked from
            // QEMU_AUDIO_DRV and cards are enabled through -soundhw, which uses
            // its own (lower case) names. Cards newer than 2.9 simply have no
            // equivalent and are skipped.
            String hw = legacySoundHw(soundCard);
            if (hw != null) {
                paramsList.add("-soundhw");
                paramsList.add(hw);
            }
            return;
        }

        /*
         * QEMU 8.0 removed -soundhw; every sound card is a device model now and
         * pulls its backend from the audiodev= property.  Relying on the
         * implicit "default" audiodev is not enough here: this build has no
         * usable default entry, so "-device AC97" failed with
         * "no default audio driver available" and killed the VM.  Create the
         * backend explicitly and bind every card to it by id.
         */
        paramsList.add("-audiodev");
        /*
         * A sound card only gets a capture voice when one is asked for. With
         * in.voices=0 the backend never opens a recording device, so no
         * RECORD_AUDIO permission is needed and no capture stream can fail and
         * stall the VM. Playback is unaffected.
         */
        paramsList.add(getMachine().getMicrophone()
                ? "sdl,id=" + AUDIODEV_ID
                : "sdl,id=" + AUDIODEV_ID + ",in.voices=0");

        /* The HDA controller needs its codec instantiated separately. */
        if (soundCard.equals("intel-hda")) {
            paramsList.add("-device");
            paramsList.add("intel-hda,audiodev=" + AUDIODEV_ID);
            paramsList.add("-device");
            paramsList.add("hda-duplex,audiodev=" + AUDIODEV_ID);
            return;
        }

        paramsList.add("-device");
        paramsList.add(soundCard + ",audiodev=" + AUDIODEV_ID);
    }

    private void addGenericOptions(Context context, ArrayList<String> paramsList) {
        paramsList.add("-L");
        paramsList.add(LimboApplication.getBasefileDir());
        if (LimboSettingsManager.getEnableQmp(context)) {
            paramsList.add("-qmp");
            if (getQMPAllowExternal()) {
                String qmpParams = "tcp:";
                qmpParams += (":" + Config.QMPPort);
                qmpParams += ",server,nowait";
                paramsList.add(qmpParams);
            } else {
                //Specify a unix local domain as localhost to limit to local connections only
                String qmpParams = "unix:";
                qmpParams += LimboApplication.getLocalQMPSocketPath();
                qmpParams += ",server,nowait";
                paramsList.add(qmpParams);
            }
        }

        //Enable Tracing log
        if (Config.enableTracingLog) {
            paramsList.add("-D");
            paramsList.add(Config.traceLogFile);
            paramsList.add("--trace");
            paramsList.add("events=" + Config.traceEventsFile);
            paramsList.add("--trace");
            paramsList.add("file=" + Config.traceDir);
        }

        // QEMU 11 removed -tb-size: the TCG cache size is an accel property now
        // and is emitted together with the accelerator in addAccelerationOptions().
        // Only the first -accel option is honoured by QEMU, so emitting it here
        // as well would silently drop "thread=" (or "tb-size=").

        // -overcommit only exists from QEMU 2.10 on; 2.9.1 still uses -realtime.
        if (legacyQemu()) {
            paramsList.add("-realtime");
            paramsList.add("mlock=off");
        } else {
            paramsList.add("-overcommit");
            paramsList.add("mem-lock=off");
        }

        paramsList.add("-rtc");
        paramsList.add("base=localtime");

        if (!Config.enableDefaultDevices)
            paramsList.add("-nodefaults");
    }

    private void addCpuBoardOptions(ArrayList<String> paramsList) {

        //XXX: SMP is not working correctly for some guest OSes
        //so we enable multi core only under KVM
        // anyway regular emulation is not gaining any benefit unless mttcg is enabled but that
        // doesn't work for x86 guests yet
        if (getMachine().getCpuNum() > 1) {
            paramsList.add("-smp");
            paramsList.add(getMachine().getCpuNum() + "");
        }
        String machineTypeValue = getMachineType();
        if (machineTypeValue != null && !machineTypeValue.equals("Default")) {
            StringBuilder machineOpts = new StringBuilder(machineTypeValue);
            // QEMU 11 dropped -no-hpet, it is a machine property now. 2.9.1 still
            // has only the switch and rejects the property, so keep them apart.
            if (!legacyQemu() && getMachine().getDisableHPET() != 0)
                machineOpts.append(",hpet=off");
            paramsList.add("-M");
            paramsList.add(machineOpts.toString());
        }
        if (legacyQemu() && getMachine().getDisableHPET() != 0)
            paramsList.add("-no-hpet");

        //FIXME: something is wrong with quoting that doesn't let sparc qemu find the cpu def
        // for now we remove the cpu drop downlist items for sparc
        String cpu = getMachine().getCpu();
        if (getMachine().getCpu() != null && getMachine().getCpu().contains(" "))
            cpu = "'" + getMachine().getCpu() + "'"; // XXX: needed for sparc cpu names

        // QEMU 11 removed -no-acpi; ACPI cannot be disabled on x86 anymore, so
        // the toggle is ignored there. 2.9.1 knows the old switch.
        if (legacyQemu() && getMachine().getDisableACPI() != 0)
            paramsList.add("-no-acpi");

        if (cpu != null && !cpu.equals("Default")) {
            paramsList.add("-cpu");
            paramsList.add(cpu);
        }

        paramsList.add("-m");
        paramsList.add(getMachine().getMemory() + "");
    }


    private void addAccelerationOptions(ArrayList<String> paramsList) {

        // XXX: we add the acceleration options after the extra params
        // this is due to QEMU applying the first instance of this option
        // so the extra params cannot override it.
        if (Config.isKvmUsable()) {
            paramsList.add("-enable-kvm");
        } else if (legacyQemu()) {
            // 2.9.1 understands thread= on -accel but not tb-size: back then the
            // cache size was still a separate -tb-size option.
            StringBuilder opt = new StringBuilder("tcg");
            opt.append(getMachine().getEnableMTTCG() != 0 ? ",thread=multi" : ",thread=single");
            paramsList.add("-accel");
            paramsList.add(opt.toString());
            int tbMiB = parseTbSizeMiB(Config.tbSize);
            if (tbMiB > 0) {
                paramsList.add("-tb-size");
                paramsList.add(tbMiB + "");
            }
        } else {
            paramsList.add("-accel");
            paramsList.add(buildTcgOption());
        }
    }

    /**
     * Builds the single "-accel" value used for TCG.
     *
     * QEMU stops at the first "-accel" entry that initialises successfully, so
     * everything has to go into one string. Splitting tb-size and thread into
     * two "-accel" options means the second one is dropped without a warning.
     *
     * tb-size is the size of the translation block cache in MiB. The upstream
     * default is 32 MiB, which is small for a Windows guest: once the cache
     * fills, TBs get flushed and code that was already translated has to be
     * rebuilt. The buffer is reserved lazily (mmap PROT_NONE) and only backed
     * by pages as it is actually filled, so a larger size costs nothing until
     * it is used.
     */
    private String buildTcgOption() {
        StringBuilder opt = new StringBuilder("tcg");

        int tbMiB = parseTbSizeMiB(Config.tbSize);
        if (tbMiB > 0) {
            opt.append(",tb-size=").append(tbMiB);
        }

        // Honour the per-VM MTTCG toggle exactly as before: off means one TCG
        // thread (QEMU's "rr" loop), on means one thread per vCPU.
        if (getMachine().getEnableMTTCG() != 0) {
            opt.append(",thread=multi");
        } else {
            opt.append(",thread=single");
        }
        return opt.toString();
    }

    private static int parseTbSizeMiB(String value) {
        if (value == null)
            return 0;
        String v = value.trim().toUpperCase();
        if (v.isEmpty())
            return 0;
        long mult = 1;
        try {
            if (v.endsWith("K")) {
                mult = 1 / 1024;
                v = v.substring(0, v.length() - 1);
            } else if (v.endsWith("M")) {
                v = v.substring(0, v.length() - 1);
            } else if (v.endsWith("G")) {
                mult = 1024;
                v = v.substring(0, v.length() - 1);
            } else if (v.endsWith("B")) {
                v = v.substring(0, v.length() - 1);
            }
            long n = Long.parseLong(v.trim());
            long mib = n * mult;
            return (int) Math.max(0, Math.min(mib, 2048));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private String getMachineType() {
        String machineType = getMachine().getMachineType();
        if ((LimboApplication.arch == Config.Arch.x86 || LimboApplication.arch == Config.Arch.x86_64)
                && machineType == null) {
            machineType = "pc";
        } else if ((LimboApplication.arch == Config.Arch.ppc || LimboApplication.arch == Config.Arch.ppc64)
                && machineType.equals("Default")) {
            machineType = null;
        } else if ((LimboApplication.arch == Config.Arch.sparc || LimboApplication.arch == Config.Arch.sparc64)
                && machineType.equals("Default")) {
            machineType = null;
        }
        return machineType;
    }

    private void addNetworkOptions(ArrayList<String> paramsList) throws Exception {

        String network = getNetCfg();
        if ("none".equals(network)) {
            // Explicitly keep the default (auto created) NIC away. -nic does
            // not exist before 4.x, where -net none plays the same role.
            paramsList.add(legacyQemu() ? "-net" : "-nic");
            paramsList.add("none");
            return;
        }

        // QEMU 11 wants the split -netdev/-device form; the legacy -net
        // nic/user syntax is deprecated and no longer covers every backend.
        String netdevId = "net0";
        String netParams;
        if ("tap".equals(network)) {
            netParams = "tap,id=" + netdevId + ",ifname=tap0,script=no,downscript=no";
        } else {
            netParams = "user,id=" + netdevId;
            /*
             * Android has no /etc/resolv.conf, so slirp cannot discover the
             * host resolver and silently drops every guest DNS query. The
             * value the user typed in the network settings has to be handed
             * to QEMU explicitly; without this the field was stored, shown in
             * the summary and never used.
             */
            String dns = LimboSettingsManager.getDNSServer(LimboApplication.getInstance());
            if (dns != null && !dns.trim().isEmpty()) {
                netParams += ",dns=" + dns.trim();
            }
            String hostFwd = getHostFwd();
            if (hostFwd != null) {
                //hostfwd=[tcp|udp]:[hostaddr]:hostport-[guestaddr]:guestport{,hostfwd=...}
                // example forward ssh from host port 2222 to guest port 22:
                // tcp:2222:22
                if (hostFwd.startsWith("hostfwd")) {
                    throw new Exception("Invalid format for Host Forward, should be: tcp:hostport1:guestport1,udp:hostport2:questport2,...");
                }
                String[] hostFwdParams = hostFwd.split(",");
                for (int i = 0; i < hostFwdParams.length; i++) {
                    String[] hostfwdparam = hostFwdParams[i].split(":");
                    netParams += (",hostfwd=" + hostfwdparam[0] + "::" + hostfwdparam[1] + "-:" + hostfwdparam[2]);
                }
            }
        }
        paramsList.add("-netdev");
        paramsList.add(netParams);

        String networkCard = getNicCard();
        if (networkCard == null || networkCard.equals("Default"))
            networkCard = "e1000"; // machine default NIC for pc/q35
        paramsList.add("-device");
        paramsList.add(networkCard + ",netdev=" + netdevId);
    }

    private String getHostFwd() {
        if (getMachine().getNetwork().equals("User")) {
            if (getMachine().getHostFwd() != null && !getMachine().getHostFwd().equals(""))
                return getMachine().getHostFwd();
        }
        return null;
    }

    private String getNicCard() {
        if (getMachine().getNetwork() == null || getMachine().getNetwork().equals("None")) {
            return null;
        } else if (getMachine().getNetwork().equals("User")) {
            return getMachine().getNetworkCard();
        } else if (getMachine().getNetwork().equals("TAP")) {
            return getMachine().getNetworkCard();
        }
        return null;
    }

    private String getNetCfg() {
        if (getMachine().getNetwork() == null || getMachine().getNetwork().equals("None")) {
            return "none";
        } else if (getMachine().getNetwork().equals("User")) {
            return "user";
        } else if (getMachine().getNetwork().equals("TAP")) {
            return "tap";
        }
        return null;
    }

    /**
     * Selects the x86 firmware image. "Auto" means no -bios at all: -L already
     * points QEMU at the roms directory and it picks the matching firmware
     * itself. OVMF needs an explicit pair of pflash drives.
     */
    private void addBiosOptions(ArrayList<String> paramsList) {
        if (LimboApplication.arch != Config.Arch.x86
                && LimboApplication.arch != Config.Arch.x86_64) {
            return;
        }
        String bios = getMachine().getBios();
        if (bios == null || bios.isEmpty() || ArchDefinitions.BIOS_AUTO.equals(bios))
            return;

        if (ArchDefinitions.BIOS_SEABIOS_X86.equals(bios)) {
            paramsList.add("-bios");
            paramsList.add(ArchDefinitions.BIOS_SEABIOS_X86_FILE);
        } else if (ArchDefinitions.BIOS_OVMF_X64.equals(bios)) {
            addOvmfOptions(paramsList);
        }
        // BIOS_SEABIOS_X64: leave it to QEMU (bios-256k.bin)
    }

    /**
     * OVMF occupies the top 4 MiB of the 32-bit address space and upstream
     * splits it into a read-only code image plus a writable variable store.
     * QEMU models exactly that with two pflash drives: unit 0 (code) lands at
     * 0xFFC84000, unit 1 (vars) at 0xFFC00000.  The vars template has to be
     * copied on first use because the firmware writes boot entries into it,
     * and the packaged asset must stay pristine for future machines.
     */
    private void addOvmfOptions(ArrayList<String> paramsList) {
        String baseDir = LimboApplication.getBasefileDir();

        // pflash needs a PCI host bridge; these machine types have none
        String machineType = getMachine().getMachineType();
        if ("isapc".equals(machineType) || "microvm".equals(machineType)
                || "none".equals(machineType)) {
            Log.w(TAG, "OVMF does not work with the " + machineType
                    + " machine type, falling back to SeaBIOS");
            return;
        }

        File code = new File(baseDir, ArchDefinitions.BIOS_OVMF_CODE_FILE);
        File vars = new File(baseDir, ArchDefinitions.BIOS_OVMF_VARS_FILE);
        File template = new File(baseDir, ArchDefinitions.BIOS_OVMF_VARS_TEMPLATE);

        if (!code.exists()) {
            Log.e(TAG, "OVMF code image is missing: " + code.getAbsolutePath());
            return;
        }
        if (!vars.exists()) {
            try {
                java.nio.file.Files.copy(template.toPath(), vars.toPath());
            } catch (Exception e) {
                Log.e(TAG, "Could not create the UEFI variable store: " + e.getMessage());
                return;
            }
        }

        paramsList.add("-drive");
        paramsList.add("if=pflash,format=raw,unit=0,readonly=on,file="
                + code.getAbsolutePath());
        paramsList.add("-drive");
        paramsList.add("if=pflash,format=raw,unit=1,file="
                + vars.getAbsolutePath());
    }

    private void addGraphicsOptions(ArrayList<String> paramsList) {
        String vga = getMachine().getVga();
        if (vga == null)
            return;
        // Machines saved by an older build may still carry "qxl". QXL needs
        // SPICE (CONFIG_QXL depends on it) and this QEMU is built without
        // SPICE, so the device does not exist and startup would abort. Fall
        // back to the standard VGA adapter.
        if (vga.equals("qxl")) {
            vga = "std";
        }
        if (vga.equals("Default")) {
            //do nothing
        } else if (vga.equals("nographic")) {
            paramsList.add("-nographic");
        } else if (ArchDefinitions.isVGADeviceModel(vga)) {
            // ati-vga, virtio-gpu-pci, virtio-vga, bochs-display, ... are
            // device models, -vga only knows std/cirrus/vmware/qxl/virtio.
            // ati-vga itself is split into models (rage128p / rv100) through
            // the "model" property, so the whole string goes to -device.
            if (vga.equals("ati-vga")) {
                vga = ArchDefinitions.ATI_VGA_DEFAULT;
            }
            paramsList.add("-device");
            paramsList.add(vga);
        } else {
            paramsList.add("-vga");
            paramsList.add(vga);
        }

        /* VRAM size is not a property of -vga, it belongs to the adapter object
         * QEMU instantiates. -global reaches that object no matter whether it
         * came from -vga or -device, so the command line keeps its shape.
         * Sizes the adapter does not accept are skipped: cirrus exits with
         * "invalid vram_size_mb" instead of clamping, which would make the VM
         * refuse to start. */
        int vgaMemory = getMachine().getVgaMemory();
        VgaMemory.Support vram = VgaMemory.of(vga);
        if (vram != null && vgaMemory > 0 && vram.accepts(vgaMemory)) {
            paramsList.add("-global");
            paramsList.add(vram.driver + ".vgamem_mb=" + vgaMemory);
        }

        // QEMU 11 renders through the SDL OpenGL backend. Without "gl=on" the
        // SDL2-2D backend is used, which resizes the window to the guest
        // resolution and leaves the picture in a tiny corner on Android.
        if (!vga.equals("nographic")) {
            paramsList.add("-display");
            // 2.9.1 predates the "gl" property and renders through the SDL2-2D
            // backend, which is what its Limbo patch was written against.
            paramsList.add(legacyQemu() ? "sdl" : "sdl,gl=on");
        }
    }

    private void addBootOptions(ArrayList<String> paramsList) {
        if (getBootDevice() != null) {
            paramsList.add("-boot");
            paramsList.add(getBootDevice());
        }

        String kernel = getKernel();
        if (kernel != null && !kernel.equals("")) {
            paramsList.add("-kernel");
            paramsList.add(kernel);
        }

        String initrd = getInitRd();
        if (initrd != null && !initrd.equals("")) {
            paramsList.add("-initrd");
            paramsList.add(initrd);
        }

        if (getMachine().getAppend() != null && !getMachine().getAppend().equals("")) {
            paramsList.add("-append");
            paramsList.add(getMachine().getAppend());
        }
    }

    private String getBootDevice() {
        if (LimboApplication.arch == Config.Arch.arm || LimboApplication.arch == Config.Arch.arm64) {
            return null;
        } else if (getMachine().getBootDevice().equals("Default")) {
            return null;
        } else if (getMachine().getBootDevice().equals("CDROM")) {
            return "d";
        } else if (getMachine().getBootDevice().equals("Floppy")) {
            return "a";
        } else if (getMachine().getBootDevice().equals("Hard Disk")) {
            return "c";
        }
        return null;
    }

    private String getInitRd() {
        return FileUtils.encodeDocumentFilePath(getMachine().getInitRd());
    }

    private String getKernel() {
        return FileUtils.encodeDocumentFilePath(getMachine().getKernel());
    }

    public String getDriveFilePath(String driveFilePath) {
        String imgPath = driveFilePath;
        if (imgPath == null || imgPath.equals("None"))
            return null;
        imgPath = FileUtils.encodeDocumentFilePath(imgPath);
        return imgPath;
    }

    public void addDrives(ArrayList<String> paramsList) {
        // A fresh command line: forget the controllers the previous build created.
        createdControllers.clear();
        ahciPort = 0;
        addHardDisk(paramsList, getDriveFilePath(getMachine().getHdaImagePath()),
                0, getMachine().getHdaInterface());
        addHardDisk(paramsList, getDriveFilePath(getMachine().getHdbImagePath()),
                1, getMachine().getHdbInterface());
        addHardDisk(paramsList, getDriveFilePath(getMachine().getHdcImagePath()),
                2, getMachine().getHdcInterface());
        addHardDisk(paramsList, getDriveFilePath(getMachine().getHddImagePath()),
                3, getMachine().getHddInterface());
        addSharedFolder(paramsList, getDriveFilePath(getMachine().getSharedFolderPath()));
    }

    /** "none" is a real -drive interface: QEMU creates the backend without a
     * controller so that a user supplied -device can attach it later. */
    public static boolean isDetachedInterface(String hdInterface) {
        return hdInterface != null && hdInterface.equalsIgnoreCase("none");
    }

    /** Stable drive id used by if=none drives, referenced from custom -device args. */
    public static String getDetachedDriveId(int index) {
        return "limbo-hd" + index;
    }

    /** Stable id of the if=none CD-ROM backend, e.g. -device ide-cd,drive=limbo-cd0 */
    public static String getDetachedCdId() {
        return "limbo-cd0";
    }

    public void addHardDisk(ArrayList<String> paramsList, String imagePath, int index, String hdInterface) {
        if (imagePath == null || imagePath.trim().equals(""))
            return;

        if (Config.legacyDrives) {
            switch (index) {
                case 0:
                    paramsList.add("-hda");
                    break;
                case 1:
                    paramsList.add("-hdb");
                    break;
                case 2:
                    paramsList.add("-hdc");
                    break;
                case 3:
                    paramsList.add("-hdd");
                    break;
            }
            paramsList.add(imagePath);
            return;
        }
        addStorageDevice(paramsList, imagePath, index, hdInterface, false);
    }

    /**
     * Emits one hard disk or CD-ROM.
     *
     * <p>Plain IDE keeps the compact {@code -drive index=N,if=ide} form. Every
     * other bus is modelled as an {@code if=none} backend plus an explicit
     * device, because QEMU's own {@code if=scsi} is deprecated and cannot pick
     * a SCSI host adapter. Optical drives always get an explicit device id so
     * both of them can be swapped at runtime through QMP.</p>
     */
    private void addStorageDevice(ArrayList<String> paramsList, String filePath, int index,
                                  String storageInterface, boolean cdrom) {
        String iface = (storageInterface == null || storageInterface.isEmpty())
                ? MachineInterface.IDE : storageInterface;
        String bus = MachineInterface.busOf(iface);
        // Neither NVMe nor virtio-blk has an optical device model; a machine
        // saved with one of those on a CD-ROM falls back to IDE instead of
        // failing to start.
        if (cdrom && (MachineInterface.NVME.equals(bus) || MachineInterface.VIRTIO.equals(bus)))
            bus = MachineInterface.IDE;
        String media = cdrom ? "cdrom" : "disk";
        String driveId = cdrom ? CD_DRIVE_PREFIX + (index - CD_DRIVE_INDEX)
                               : "limbo-hd" + index;
        String filePart = filePath.isEmpty() ? "" : ",file=" + filePath;
        String cachePart = "";
        String cache = LimboSettingsManager.getDiskCache(LimboApplication.getInstance());
        /* A drive with no medium must not carry a cache option. QEMU only takes
         * its "empty drive" path (blk_new() with no BlockDriverState) when the
         * option dict left over after -drive parsing is completely empty; any
         * surviving key makes it call bdrv_open() with neither driver nor
         * filename. 2.9.1 keeps cache.direct / cache.no-flush in that dict
         * because its qemu_common_drive_opts only absorbs cache.writeback, so
         * an empty CD-ROM plus "cache=none|unsafe" dies at startup with
         * "Must specify either driver or file". Caching is meaningless without
         * a file anyway. */
        if (!filePath.isEmpty() && cache != null && !cache.equals("default"))
            cachePart = ",cache=" + cache;

        if (MachineInterface.NONE.equals(bus)) {
            // Detached backend, exactly "if=none" with nothing else attached.
            // The id is still needed: a user supplied -device refers to it.
            paramsList.add("-drive");
            paramsList.add("if=none,id=" + driveId + ",media=" + media + filePart + cachePart);
            return;
        }

        if (MachineInterface.IDE.equals(bus)) {
            if (!cdrom) {
                paramsList.add("-drive");
                paramsList.add("index=" + index + ",if=ide,media=" + media
                        + filePart + cachePart);
                return;
            }
            // QEMU cannot auto-place the second optical drive: on i440fx the
            // secondary IDE channel accepts two units, on q35 every AHCI port
            // accepts exactly one. Give each drive an explicit slot that no
            // hard disk has claimed.
            addDriveBackend(paramsList, driveId, media, filePart, cachePart);
            String machineType = getMachine().getMachineType();
            if (machineType != null && machineType.startsWith("q35")) {
                // q35 hangs the IDE devices off the six-port AHCI controller;
                // the four disk ports are 0-3, so the CD-ROMs take 4 and 5.
                paramsList.add("-device");
                paramsList.add("ide-cd,drive=" + driveId + ",id=" + driveId
                        + ",bus=ide." + (4 + Math.max(0, index - 2)));
                return;
            }
            int ideUnit = freeIdeUnit(index - 2);
            if (ideUnit < 0) {
                // Four IDE hard disks (or three plus the shared folder) fill
                // every unit of the i440fx controller; hanging the CD-ROM off
                // a spare AHCI controller beats refusing to boot the machine.
                String ahciId = ensureAhciController(paramsList);
                paramsList.add("-device");
                paramsList.add("ide-cd,drive=" + driveId + ",id=" + driveId
                        + ",bus=" + ahciId + "." + (ahciPort++));
                return;
            }
            paramsList.add("-device");
            paramsList.add("ide-cd,drive=" + driveId + ",id=" + driveId
                    + ",bus=ide." + (ideUnit / 2) + ",unit=" + (ideUnit % 2));
            return;
        }

        addDriveBackend(paramsList, driveId, media, filePart, cachePart);
        switch (bus) {
            case "scsi": {
                String controllerId = ensureScsiController(paramsList,
                        MachineInterface.scsiController(iface));
                paramsList.add("-device");
                paramsList.add((cdrom ? "scsi-cd" : "scsi-hd") + ",drive=" + driveId
                        + ",id=" + driveId + ",bus=" + controllerId + ".0");
                break;
            }
            case MachineInterface.SATA: {
                String ahciId = ensureAhciController(paramsList);
                paramsList.add("-device");
                paramsList.add((cdrom ? "ide-cd" : "ide-hd") + ",drive=" + driveId
                        + ",id=" + driveId + ",bus=" + ahciId + "." + (ahciPort++));
                break;
            }
            case MachineInterface.NVME:
                paramsList.add("-device");
                paramsList.add("nvme,drive=" + driveId + ",serial=" + driveId);
                break;
            case MachineInterface.VIRTIO:
                paramsList.add("-device");
                paramsList.add("virtio-blk-pci,drive=" + driveId + ",id=" + driveId);
                break;
            case MachineInterface.USB:
                paramsList.add("-device");
                paramsList.add("usb-storage,drive=" + driveId + ",id=" + driveId);
                break;
            default:
                // Value from an older build we no longer understand: IDE is safe.
                paramsList.add("-drive");
                paramsList.add("index=" + index + ",if=ide,media=" + media
                        + filePart + cachePart);
                break;
        }
    }

    private void addDriveBackend(ArrayList<String> paramsList, String driveId, String media,
                                 String filePart, String cachePart) {
        paramsList.add("-drive");
        paramsList.add("if=none,id=" + driveId + ",media=" + media + filePart + cachePart);
    }

    /**
     * Index (0-3) of an IDE unit still unused by the hard disks, or -1 when the
     * i440fx controller is full. IDE units are ordered ide.0.0, ide.0.1,
     * ide.1.0, ide.1.1; a disk with {@code index=N} always lands on unit N.
     */
    private int freeIdeUnit(int ordinal) {
        boolean[] used = new boolean[4];
        if (!Config.legacyDrives) {
            markIdeUnit(used, 0, getMachine().getHdaImagePath(), getMachine().getHdaInterface());
            markIdeUnit(used, 1, getMachine().getHdbImagePath(), getMachine().getHdbInterface());
            markIdeUnit(used, 2, getMachine().getHdcImagePath(), getMachine().getHdcInterface());
            markIdeUnit(used, 3, getMachine().getHddImagePath(), getMachine().getHddInterface());
        } else {
            markIdeUnit(used, 0, getMachine().getHdaImagePath(), "ide");
            markIdeUnit(used, 1, getMachine().getHdbImagePath(), "ide");
            markIdeUnit(used, 2, getMachine().getHdcImagePath(), "ide");
            markIdeUnit(used, 3, getMachine().getHddImagePath(), "ide");
        }
        // The shared folder is mounted as index=3 on the IDE bus.
        if (Config.enableSharedFolder && getMachine().getSharedFolderPath() != null)
            used[3] = true;

        for (int i = 0; i < used.length; i++) {
            if (!used[i]) {
                if (ordinal-- == 0)
                    return i;
            }
        }
        return -1;
    }

    private void markIdeUnit(boolean[] used, int index, String path, String iface) {
        boolean present = path != null && !path.trim().isEmpty();
        if (present && MachineInterface.IDE.equals(MachineInterface.busOf(iface)))
            used[index] = true;
    }

    /** Creates the SCSI host adapter once and returns the qdev id its bus hangs off. */
    private String ensureScsiController(ArrayList<String> paramsList, String controller) {
        String id = "limbo-" + controller.replaceAll("[^A-Za-z0-9_.-]", "_");
        if (createdControllers.add(id)) {
            paramsList.add("-device");
            paramsList.add(controller + ",id=" + id);
        }
        return id;
    }

    /** A single AHCI controller provides all six SATA ports. */
    private String ensureAhciController(ArrayList<String> paramsList) {
        String id = "limbo-ahci0";
        if (createdControllers.add(id)) {
            paramsList.add("-device");
            paramsList.add("ich9-ahci,id=" + id);
        }
        return id;
    }

    public void addSharedFolder(ArrayList<String> paramsList, String sharedFolderPath) {
        if (Config.enableSharedFolder && sharedFolderPath != null) {
            //XXX; We use hdd to mount any virtual fat drives
            paramsList.add("-drive"); //empty
            String driveParams = "index=3";
            driveParams += ",media=disk";
            driveParams += ",if=ide";
            driveParams += ",format=raw";
            driveParams += ",file=fat:";
            driveParams += "rw:"; //Always Read/Write
            driveParams += sharedFolderPath;
            paramsList.add(driveParams);
        }

    }

    public void addRemovableDrives(ArrayList<String> paramsList) {
        String cdImagePath = getDriveFilePath(getMachine().getCdImagePath());
        if (cdImagePath != null) {
            if (Config.legacyDrives) {
                paramsList.add("-cdrom");
                paramsList.add(cdImagePath);
            } else {
                addStorageDevice(paramsList, cdImagePath, CD_DRIVE_INDEX,
                        getMachine().getCDInterface(), true);
            }
        }

        // QEMU has always supported two IDE/SCSI optical drives; expose the
        // second one so a guest that asks for a second disc actually gets it.
        String cd2ImagePath = getDriveFilePath(getMachine().getCd2ImagePath());
        if (cd2ImagePath != null) {
            if (Config.legacyDrives) {
                paramsList.add("-cdrom");
                paramsList.add(cd2ImagePath);
            } else {
                addStorageDevice(paramsList, cd2ImagePath, CD2_DRIVE_INDEX,
                        getMachine().getCD2Interface(), true);
            }
        }

        String fdaImagePath = getDriveFilePath(getMachine().getFdaImagePath());
        if (Config.enableEmulatedFloppy && fdaImagePath != null) {
            if (Config.legacyDrives) {
                paramsList.add("-fda");
                paramsList.add(fdaImagePath);
            } else {
                paramsList.add("-drive"); //empty
                String param = "index=0,if=floppy";
                if (!fdaImagePath.equals("")) {
                    param += ",file=" + fdaImagePath;
                }
                paramsList.add(param);
            }
        }

        String fdbImagePath = getDriveFilePath(getMachine().getFdbImagePath());
        if (Config.enableEmulatedFloppy && fdbImagePath != null) {
            if (Config.legacyDrives) {
                paramsList.add("-fdb");
                paramsList.add(fdbImagePath);
            } else {
                paramsList.add("-drive"); //empty
                String param = "index=1,if=floppy";
                if (!fdbImagePath.equals("")) {
                    param += ",file=" + fdbImagePath;
                }
                paramsList.add(param);
            }
        }

        String sdImagePath = getDriveFilePath(getMachine().getSdImagePath());
        if (Config.enableEmulatedSDCard && sdImagePath != null) {
            if (Config.legacyDrives) {
                paramsList.add("-sd");
                paramsList.add(sdImagePath);
            } else {
                paramsList.add("-device");
                paramsList.add("sd-card,drive=sd0,bus=sd-bus");
                paramsList.add("-drive");
                String param = "if=none,id=sd0";
                if (!sdImagePath.equals("")) {
                    param += ",file=" + sdImagePath;
                }
                paramsList.add(param);
            }
        }

    }


    /**
     * change the vnc password before we connect
     * The user is also prompted to create a certificate
     *
     * @param vncPassword The VNC password to be send to QEMU
     */
    protected void vncchangepassword(String vncPassword) throws Exception {
        String res = QmpClient.sendCommand(QmpClient.getChangeVncPasswdCommand(vncPassword));
        String desc = null;
        if (res != null && !res.equals("")) {
            JSONObject resObj = new JSONObject(res);
            if (resObj != null && !resObj.equals("") && res.contains("error")) {
                String resInfo = resObj.getString("error");
                if (resInfo != null && !resInfo.equals("")) {
                    JSONObject resInfoObj = new JSONObject(resInfo);
                    desc = resInfoObj.getString("desc");
                    Log.e(TAG, desc);
                }
            }
        }
    }

    protected String changedev(String dev, String value) {
        String response = QmpClient.sendCommand(QmpClient.getChangeDeviceCommand(dev, value));
        String displayDevValue = FileUtils.getFullPathFromDocumentFilePath(value);
        if (Config.debug)
            ToastUtils.toastLong(LimboApplication.getInstance(), Gravity.BOTTOM,
                    LimboApplication.getInstance().getString(R.string.ChangedDevice) + ": "
                            + dev + ": " + displayDevValue);
        return response;
    }

    protected String ejectdev(String dev) {
        String response = QmpClient.sendCommand(QmpClient.getEjectDeviceCommand(dev));
        if (Config.debug)
            ToastUtils.toastLong(LimboApplication.getInstance(), Gravity.BOTTOM,
                    LimboApplication.getInstance().getString(R.string.EjectedDevice) + ": " + dev);
        return response;
    }


    /**
     * Starts the service that will later start the qemu process
     */
    public void startService() {
        Intent i = new Intent(Config.ACTION_START, null, LimboApplication.getInstance(),
                MachineController.getInstance().getServiceClass());
        Bundle b = new Bundle();
        i.putExtras(b);
        Log.d(TAG, "Starting VM service");
        LimboApplication.getInstance().startService(i);
    }

    /**
     * Starts the native process. This should be called from a background thread from a
     * foreground service in order to prevent the process from being killed
     *
     * @return String from the native code vm-executor-jni.cpp
     */
    /**
     * Kept for signature compatibility with the native entry point.  QEMU's
     * stderr/stdout is mirrored into logcat (tag "QEMU"); FileUtils captures
     * that stream into the file View Log reads.
     */
    public static String getQemuLogPath() {
        return null;
    }

    public String start() {
        String res = null;
        applySdlScaleMode();
        try {
            String[] params = prepareParams(LimboApplication.getInstance());
            printParams(params);
            // XXX: for VNC we need to resume manually after a reasonable amount of time
            if (getMachine().getPaused() == 1 && MachineController.getInstance().isVNCEnabled()) {
                continueVM(5000);
            }

            if (MachineController.getInstance().isVNCEnabled() && LimboSettingsManager.getVNCEnablePassword(LimboApplication.getInstance())) {
                changeVncPass(LimboApplication.getInstance(), 2000);
            }

            ignoreBreakpointInvalidation(LimboSettingsManager.getIgnoreBreakpointInvalidation(LimboApplication.getInstance())?1:0, 2000);
            QmpClient.setExternal(LimboSettingsManager.getEnableExternalQMP(LimboApplication.getInstance()));
            String libFilename = getQemuLibrary();
            res = start(Config.storagedir, LimboApplication.getBasefileDir(),
                    libFilename, FileUtils.getNativeLibDir(LimboApplication.getInstance()) + "/" + libFilename,
                    Config.SDLHintScale, getQemuLogPath(), params);
        } catch (Exception ex) {
            ToastUtils.toastLong(LimboApplication.getInstance(), ex.getMessage());
            return res;
        }
        return res;
    }

    /**
     * QEMU's GL console picks the texture filter from LIMBO_SDL_SCALE_MODE
     * when it creates the guest framebuffer texture (ui/console-gl.c). The
     * variable has to be in the process environment before SDL/QEMU is
     * initialised, hence it is set here rather than through a QEMU option.
     */
    private void applySdlScaleMode() {
        String mode = LimboSettingsManager.getSDLScaleMode(LimboApplication.getInstance());
        try {
            android.system.Os.setenv("LIMBO_SDL_SCALE_MODE", mode, true);
        } catch (Throwable t) {
            Log.w(TAG, "Could not apply SDL scale mode: " + t);
        }
    }

    private void changeVncPass(final Context context, final long delay) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException e) {
                    e.printStackTrace();
                }
                try {
                    vncchangepassword(LimboSettingsManager.getVNCPass(context));
                } catch (Exception e) {
                    ToastUtils.toastLong(LimboApplication.getInstance(),
                            context.getString(R.string.CouldNotSetVNCPass) + ": " + e.getMessage());
                    e.printStackTrace();
                }
            }
        }).start();
    }

    private void continueVM(final int delay) {
        // TODO: We shouldn't have to go through the view dispatcher
        LimboApplication.getViewListener().onAction(MachineAction.CONTINUE_VM, delay);
    }

    public void stopvm(final int restart) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                if (restart != 0) {
                    QmpClient.sendCommand(QmpClient.getResetCommand());
                } else {
                    //XXX: Qmp command only halts the VM but doesn't exit so we use force close
//            QmpClient.sendCommand(QmpClient.powerDown());
                    stop(restart);
                }
            }
        }).start();
    }

    @Override
    public int getSdlRefreshRate(boolean idle) {
        if (idle)
            return getSDLRefreshRateIdle();
        else
            return getSDLRefreshRateDefault();
    }

    @Override
    public void setSdlRefreshRate(int value, boolean idle) {
        if (idle)
            setSDLRefreshRateIdle(value);
        else
            setSDLRefreshRateDefault(value);
    }

    @Override
    public String getDeviceName(MachineProperty driveProperty) {
        switch (driveProperty) {
            case CDROM:
                return cdDeviceName;
            case CDROM2:
                return cd2DeviceName;
            case FDA:
                return fdaDeviceName;
            case FDB:
                return fdbDeviceName;
            case SD:
                return sdDeviceName;
        }
        return null;
    }

    @Override
    public synchronized void updateDisplay(int width, int height, int orientation) {
        if (!LimboSettingsManager.getPreventMouseOutOfBounds(LimboApplication.getInstance())) {
            return;
        }
        String mouse = getMachine().getMouse();
        // If we use absolute pointer devices in the guest os (usb-tablet) we need to prevent
        // the mouse from going out of bounds. This case happens when we use trackpad and when the
        // guest display doesn't fit inside the Android Surface which is pretty much all the time.
        // we could use SurfaceHolder.setFixedSize() to bound the surfaceview but it creates
        // problems with refreshing the surfaceview plus we would still need this fix for trackpad
        if (isAbsolutePointer(mouse)) {
            int xmin = 0;
            int xmax = width;
            int ymin = 0;
            int ymax = height;
            if (orientation == Configuration.ORIENTATION_PORTRAIT) {
                ymin = (int) (height - width * vm_height / (float) vm_width) / 2;
                ymax = (int) (height + width * vm_height / (float) vm_width) / 2;
            } else {
                xmin = (int) (width - height * vm_width / (float) vm_height) / 2;
                xmax = (int) (width + height * vm_width / (float) vm_height) / 2;
            }
            nativeMouseBounds(xmin, xmax, ymin, ymax);
        }
    }

    /**
     * Devices that report absolute coordinates taken straight from the touch
     * position. They all need the out-of-bounds guard in updateDisplay();
     * relative pointers (ps2, usb-mouse, virtio-mouse-pci) do not.
     */
    private static boolean isAbsolutePointer(String mouse) {
        return "usb-tablet".equals(mouse) || "virtio-tablet-pci".equals(mouse);
    }

    @Override
    public void setFullscreen() {
        nativeFullscreen();
        //TODO: sparc doesn't not have vga so we need to
        // see if we can apply similar call to the cg3
        if(LimboApplication.arch == Config.Arch.x86
                || LimboApplication.arch == Config.Arch.x86_64
                || LimboApplication.arch == Config.Arch.arm
                || LimboApplication.arch == Config.Arch.arm64
                || LimboApplication.arch == Config.Arch.ppc
                || LimboApplication.arch == Config.Arch.ppc64
        ) {
            nativeRefreshScreen(1);
        }
    }

    @Override
    public void enableAaudio(int value) {
        /* The old native AAudio passthrough (SDL_limboaudio.c) is no longer
         * built: playback goes through SDL's own AAudio backend now.  Calling
         * the missing JNI entry point only produced an UnsatisfiedLinkError in
         * logcat on every start, so the switch is a no-op. */
    }

    @Override
    public void ignoreBreakpointInvalidation(int value){
        ignoreBreakpointInvalidation(value, 0);
    }

    private void ignoreBreakpointInvalidation(final int value, final long delay) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException e) {
                    e.printStackTrace();
                }
                nativeIgnoreBreakpointInvalidate(value);
            }
        }).start();
    }

    //TODO: re-enable getting status from the vm
    public String getVmState() {
        String res = QmpClient.sendCommand(QmpClient.getStateCommand());
        String state = "";
        if (res != null && !res.equals("")) {
            try {
                JSONObject resObj = new JSONObject(res);
                String resInfo = resObj.getString("return");
                JSONObject resInfoObj = new JSONObject(resInfo);
                state = resInfoObj.getString("status");
            } catch (JSONException e) {
                e.printStackTrace();
            }
        }
        return state;
    }

    /**
     * Returns the block backend name QEMU actually uses for this drive.
     *
     * <p>The names are constructed on our side, so a machine started by an
     * older build can carry a different id than the one compiled in today
     * (that is exactly how "device 'limbo-cd0' not found" happened while the
     * drive was really called limbo-cd1).  Asking QEMU what it has, and
     * falling back to the drive family when the expected name is missing,
     * keeps the swap working across those builds.</p>
     */
    private String resolveBlockDevice(MachineProperty drive) {
        String preferred = getDeviceName(drive);
        if (preferred == null)
            return null;

        List<String> names = queryBlockDevices();
        if (names.isEmpty() || names.contains(preferred))
            return preferred;

        String prefix;
        int ordinal;
        switch (drive) {
            case CDROM:
                prefix = CD_DRIVE_PREFIX;
                ordinal = 0;
                break;
            case CDROM2:
                prefix = CD_DRIVE_PREFIX;
                ordinal = 1;
                break;
            case FDA:
            case FDB:
                prefix = "floppy";
                ordinal = drive == MachineProperty.FDA ? 0 : 1;
                break;
            case SD:
                prefix = "sd";
                ordinal = 0;
                break;
            default:
                return preferred;
        }

        List<String> family = new ArrayList<>();
        for (String name : names) {
            if (name != null && name.startsWith(prefix))
                family.add(name);
        }
        Collections.sort(family);
        if (family.size() > ordinal)
            return family.get(ordinal);
        return preferred;
    }

    /** Device names of the block backends currently attached to the VM. */
    private List<String> queryBlockDevices() {
        List<String> names = new ArrayList<>();
        String response = QmpClient.sendCommand(QmpClient.getQueryBlockCommand());
        if (response == null)
            return names;
        try {
            JSONObject reply = new JSONObject(response);
            JSONArray blocks = reply.optJSONArray("return");
            if (blocks == null)
                return names;
            for (int i = 0; i < blocks.length(); i++) {
                JSONObject block = blocks.optJSONObject(i);
                if (block == null)
                    continue;
                String name = block.optString("device", "");
                if (!name.isEmpty())
                    names.add(name);
            }
        } catch (JSONException e) {
            Log.e(TAG, "query-block failed: " + response, e);
        }
        return names;
    }

    /**
     * Function sends a command via qmp to change or eject the removable device
     *
     * @param drive     The device to be changed
     * @param imagePath If its null it ejects the drive otherwise it uses the disk file at that path
     */
    public boolean changeRemovableDevice(final MachineProperty drive, final String imagePath) {
        if (!LimboSettingsManager.getEnableQmp(LimboApplication.getInstance())) {
            ToastUtils.toastShort(LimboApplication.getInstance(), LimboApplication.getInstance().getString(R.string.EnableQMPForChangingDrives));
            return false;
        }
        String dev = resolveBlockDevice(drive);
        if (dev == null)
            return false;

        /* Empty path means "give the guest no medium".  blockdev-change-medium
         * handles the tray for a real swap, an explicit eject is only needed
         * when the tray should end up open. */
        if (imagePath == null || imagePath.trim().equals("")) {
            String res = ejectdev(dev);
            if (qmpFailed(res)) {
                reportQmpError(res, dev);
                return false;
            }
            return true;
        }

        //XXX: we encode some characters from the document file path so it's processed
        // correctly by qemu
        String imagePathConverted = FileUtils.encodeDocumentFilePath(imagePath);

        if (!FileUtils.fileValid(imagePathConverted)) {
            String msg = LimboApplication.getInstance().getString(R.string.CouldNotOpenDocFile) + " "
                    + FileUtils.getFullPathFromDocumentFilePath(imagePathConverted)
                    + "\n" + LimboApplication.getInstance().getString(R.string.PleaseReassingYourDiskFiles);
            ToastUtils.toastLong(LimboApplication.getInstance(), msg);
            return false;
        }

        String response = VMExecutor.this.changedev(dev, imagePathConverted);
        if (qmpFailed(response)) {
            reportQmpError(response, dev);
            return false;
        }
        return true;
    }

    /** A QMP reply is a failure when the socket dropped or "error" came back. */
    private static boolean qmpFailed(String response) {
        return response == null || response.contains("\"error\"");
    }

    private void reportQmpError(String response, String dev) {
        String desc = "";
        try {
            JSONObject err = new JSONObject(response == null ? "{}" : response).optJSONObject("error");
            if (err != null)
                desc = err.optString("desc", err.optString("class", ""));
        } catch (Exception ignored) {
        }
        String msg = LimboApplication.getInstance().getString(R.string.ChangedDevice) + " "
                + dev + ": " + (desc.isEmpty() ? "QMP error" : desc);
        ToastUtils.toastLong(LimboApplication.getInstance(), msg);
        Log.e(TAG, "change medium failed for " + dev + ": " + response);
    }

    /**
     * Fuction is a pass thru from the c get_fd() function called from native code
     * This is bridged to the java code because it's the only way to open a file descriptor
     * from the native code
     *
     * @param path File path
     * @return Return value of FileUtils.get_fd()
     */
    public int get_fd(String path) {
        return FileUtils.get_fd(path);
    }

    /**
     * Fuction is a pass thru from the c close_fd() function called from native code
     * This is similar to the above get_fd but perhaps not needed.
     *
     * @param fd File Descriptor to be closed
     * @return Return value of FileUtils.close_fd()
     */
    public int close_fd(int fd) {
        return FileUtils.close_fd(fd);
    }

    // The old fd:-based "Pause VM" save chain (saveVM / getSaveVMStatus /
    // processMigrationResponse) is retired. Saving is done by VmStateManager
    // with a QMP "migrate" to a standalone file, restored with -incoming.

    @Override
    public void continueVM() {
        String command = QmpClient.getContinueVMCommand();
        QmpClient.sendCommand(command);
    }

    public void sendMouseEvent(int button, int action, int relative, float x, float y) {
        //XXX: Make sure that mouse motion is not triggering crashes in SDL while resizing
        if (LimboSDLActivity.isResizing) {
            return;
        }

        nativeMouseEvent(button, action, relative, (int) x, (int) y);
    }

    public boolean getQMPAllowExternal() {
        return LimboSettingsManager.getEnableExternalQMP(LimboApplication.getInstance());
    }
}


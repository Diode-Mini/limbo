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
import android.view.Surface;

import com.limbo.emu.lib.R;
import com.max2idea.android.limbo.files.FileUtils;
import com.max2idea.android.limbo.machine.ArchDefinitions;
import com.max2idea.android.limbo.machine.Machine;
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
     * 把渲染用的 Surface 交给 QEMU 的 ldsp 后端；传 null 表示 Surface 已经
     * 销毁，后端要停止绘制。
     *
     * <p>SDL 后端下这个调用是空操作（符号存在但后端没初始化），所以两条路径
     * 用同一套 Activity 代码都不会出问题。</p>
     */
    public static native void setDisplaySurface(Surface surface);

    /**
     * QEMU 现在是不是真的跑在 ldsp 后端上。
     *
     * <p>输入走哪条路必须看这个，而不是看设置里的显示后端：设置是启动前
     * 读的，参数是启动时传的，两者之间任何一次改写都会让按键被送进一个
     * 根本没在运行的后端，然后静默丢掉。</p>
     */
    public static native boolean nativeLdspActive();

    /**
     * 把 Android 的按键直接送进 QEMU 的输入层（ldsp 后端用）。
     *
     * <p>SDL 后端走的是 {@code SDLActivity.onNativeKeyDown}，事件先进 SDL
     * 队列再被 QEMU 的 SDL 前端取走；ldsp 下没有 SDL 前端，所以这里直接调
     * QEMU 的 keyboard API，键码映射在 native 侧完成。</p>
     *
     * @param keycode android.view.KeyEvent.KEYCODE_* 值
     * @param down    1 按下，0 抬起
     */
    public static native void nativeLdspKey(int keycode, int down);

    /**
     * 把触摸/鼠标事件直接送进 QEMU 的输入层（ldsp 后端用）。
     *
     * @param button   1/2/3 = 左/中/右，按键事件时有效
     * @param action   0 按下、1 抬起、2 移动、7 悬停移动、8 滚轮
     * @param relative 1 表示 x/y 是增量
     * @param x        窗口像素坐标或水平增量/滚轮量
     * @param y        窗口像素坐标或垂直增量/滚轮量
     */
    public static native void nativeLdspMouse(int button, int action,
                                              int relative, int x, int y);

    /**
     * 打开/关闭客户机指令吞吐统计。
     *
     * <p>关闭时 QEMU 的执行循环里只剩一个预测不跳转的分支，实测无影响；
     * 打开后每个 vCPU 只累加自己的计数槽，不需要锁或原子操作。</p>
     */
    public static native void setGuestCpuFreqEnabled(boolean on);

    /**
     * 取上一次采样到客户机指令吞吐，单位 MIPS（百万条指令/秒，数值等于
     * 指令数/微秒）。
     *
     * <p>返回的是所有 vCPU 的合计值，按核平均由 Java 层完成。第一次
     * 调用只建立基线，返回 0。</p>
     */
    public static native int getGuestCpuMhz();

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
                // QEMU's aarch64 build carries the same target/arm TCG core
                // and the same 32 bit boards (versatilepb, vexpress, ...);
                // AArch32 is just another execution state of an ARMv8 CPU.
                // There is therefore no libqemu-system-arm.so in this APK.
                return "libqemu-system-aarch64.so";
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
            if (hengeActive()) {
                /*
                 * TEMPORARY bring-up diagnostic -- remove once the guest boots.
                 *
                 * The guest is landing in EDK2's DefaultExceptionHandler, which
                 * prints "Synchronous Exception at 0x%X" to the first serial
                 * port and then CpuDeadLoop()s at pc 0x5088.  With -serial none
                 * that line goes nowhere and the only visible symptom is a
                 * frozen pc.  Writing it to a file turns "black screen" into a
                 * faulting address; View Log appends the file.
                 */
                paramsList.add("file:" + getHengeSerialLogPath());
            } else {
                paramsList.add("none");
            }

            paramsList.add("-parallel");
            paramsList.add("none");
        }

        if (getMachine().getKeyboard() != null) {
            paramsList.add("-k");
            paramsList.add(getMachine().getKeyboard());
        }

        // Mouse and keyboard. "ps2" means "emit no -device and let the machine
        // type keep its own i8042"; that only exists on the PC targets, so on
        // ARM it is remapped to the USB pair instead of leaving the guest with
        // nothing attached at all (an old ARM machine could still carry it).
        String mouseDevice = getMachine().getMouse();
        String keyboardDevice = getMachine().getKeyboardDevice();
        if (ArchDefinitions.isArm()) {
            if (mouseDevice != null && mouseDevice.equals("ps2"))
                mouseDevice = "usb-tablet";
            if (keyboardDevice != null && keyboardDevice.equals("ps2"))
                keyboardDevice = "usb-kbd";
        }

        // The USB host controller is chosen in the advanced settings. The
        // default ("none" internally, shown as "Default") adds no -device at
        // all, so the machine type keeps the controller it builds in. No ARM
        // board has one built in, though, and a USB HID device without any
        // controller is a hard startup error, so supply xHCI in that case.
        String usbController = getMachine().getUsbController();
        boolean controllerExplicit = usbController != null && !usbController.isEmpty()
                && !usbController.equalsIgnoreCase("none");
        if (!controllerExplicit && ArchDefinitions.isArm()
                && (isUsbInput(mouseDevice) || isUsbInput(keyboardDevice))) {
            usbController = "qemu-xhci";
            controllerExplicit = true;
        }
        if (controllerExplicit) {
            paramsList.add("-device");
            paramsList.add(usbController);
        }

        if (mouseDevice != null && !mouseDevice.isEmpty() && !mouseDevice.equals("ps2")) {
            paramsList.add("-device");
            paramsList.add(mouseDevice);
        }

        if (keyboardDevice != null && !keyboardDevice.isEmpty() && !keyboardDevice.equals("ps2")) {
            paramsList.add("-device");
            paramsList.add(keyboardDevice);
        }
    }

    /** True for the device models that need a USB bus underneath them. */
    private static boolean isUsbInput(String device) {
        return device != null && (device.equals("usb-kbd") || device.equals("usb-mouse")
                || device.startsWith("usb-tablet"));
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

        /* The HDA controller needs its codec instantiated separately.  Only
         * the codec carries the audiodev property (hda-codec.c
         * DEFINE_AUDIO_PROPERTIES); the intel-hda controller itself does not
         * have one, and passing audiodev= to it aborts the VM with
         * "Property 'intel-hda.audiodev' not found". */
        if (soundCard.equals("intel-hda")) {
            paramsList.add("-device");
            paramsList.add("intel-hda");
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
        /* Henge only owns a GICv3 and only models EL0/EL1, so the machine has
         * to be virt with an explicit GICv3. Choosing it also means the board
         * is fixed: there is no point letting QEMU pick the default (which
         * would be the same virt, but with gic-version=max and thus possibly
         * GICv2, which the accelerator refuses).
         *
         * ITS stays on, which is virt's own default.  The engine implements a
         * full ITS: hw/intc/arm_gicv3_its.c hands the GITS_TRANSLATER write of
         * a virtio device to the engine's authoritative ITS
         * (henge_shadow_its_msi -> hv_gicv3_its_msi), so an MSI-X becomes an
         * LPI.  The its=off in the upstream README predates that hook; copying
         * it here would push every virtio interrupt back onto a shared
         * level-triggered INTx line. */
        if (hengeActive()) {
            if (machineTypeValue == null || "Default".equals(machineTypeValue))
                machineTypeValue = "virt";
            if (machineTypeValue.startsWith("virt")
                    && !machineTypeValue.contains("gic-version="))
                machineTypeValue += ",gic-version=3";
        }
        if (machineTypeValue != null && !machineTypeValue.equals("Default")) {
            StringBuilder machineOpts = new StringBuilder(machineTypeValue);
            /* A 32 bit guest cannot address the PCI window that virt maps
             * above 1 GiB by default; without highmem=off the kernel finds
             * no PCI and dies before the console.  qemu-system-aarch64 runs
             * AArch32 guests, this is the one property they need changed. */
            if (LimboApplication.arch == Config.Arch.arm
                    && machineTypeValue.startsWith("virt"))
                machineOpts.append(",highmem=off");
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
        if (Config.isKvmUsable() && getMachine().getEnableKVM() == 1) {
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
        } else if (hengeActive()) {
            // The Henge translator brings its own vCPU threads and its own
            // GICv3 model. It is mutually exclusive with both TCG modes: the
            // UI keeps the two switches apart, and this is the backstop for
            // machines saved before that rule existed.
            //
            // TEMPORARY BRING-UP DIAGNOSTIC -- remove once the guest boots.
            //
            //   trace=ram  one line per mirror add/del at machine setup, and
            //              nothing during execution.  It answers one question:
            //              did the 64 MB pflash window (where edk2's reset
            //              vector at pa=0 lives) reach the engine?  Without it
            //              the guest cannot fetch its first instruction.
            //
            // stats= is deliberately NOT set.  Its default (3600 s) keeps the
            // engine's counters running and silent; asking for stats=3 made
            // print_stats() emit ~25 lines to stderr every 4096 blocks, and on
            // Android that stderr is a pipe into logd -- the vCPU thread then
            // sat in __android_log_write long enough that the guest advanced
            // 4096 blocks per 12 s (341 blocks/s, 2.9 ms each).  The heartbeat
            // in the kicker thread reports live pc and blocks/s instead, from a
            // thread that cannot be blocked by the log path.
            //
            // trace= takes exactly one channel per -accel value: ',' is the
            // option separator for -accel, so "trace=ram,sysreg" would be
            // parsed as trace=ram plus a second, unnamed accel ("sysreg") and
            // QEMU would refuse to start.
            paramsList.add("-accel");
            paramsList.add("henge,trace=ram");
        } else {
            paramsList.add("-accel");
            paramsList.add(buildTcgOption());
        }
    }

    /**
     * Whether this VM can and should use the Henge accelerator.
     *
     * <p>Henge copies AArch64 instructions 1:1 onto an AArch64 host, so it only
     * exists in the aarch64 build of the engine and only for a 64-bit guest.
     * It also owns the GIC (GICv3 only) and models EL0/EL1 only, which in
     * practice means the "virt" machine. Anything else stays on TCG instead of
     * failing at startup.</p>
     */
    private boolean hengeActive() {
        if (legacyQemu() || getMachine().getEnableHenge() == 0)
            return false;
        if (LimboApplication.arch != Config.Arch.arm64)
            return false;
        // KVM and Henge both own the vCPU threads; KVM wins when the user has
        // left it enabled. Turning the KVM switch off lets Henge take over.
        if (Config.isKvmUsable() && getMachine().getEnableKVM() == 1)
            return false;
        String machineType = getMachineType();
        return machineType == null || machineType.equals("Default")
                || machineType.startsWith("virt");
    }

    /**
     * Where the guest's first serial port goes under henge, so EDK2's own
     * diagnostics survive.  Same directory the firmware images are unpacked
     * into, so it is guaranteed to exist and to be writable.
     */
    private String getHengeSerialLogPath() {
        java.io.File dir = new java.io.File(
                LimboApplication.getInstance().getCacheDir(), "limbo");
        dir.mkdirs();
        return new java.io.File(dir, "henge-serial.log").getAbsolutePath();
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
        } else if ((LimboApplication.arch == Config.Arch.arm || LimboApplication.arch == Config.Arch.arm64)
                && machineType != null && machineType.equals("Default")) {
            // Let qemu-system-aarch64/-arm fall back to its own default board
            // (virt), instead of forcing a board the user never picked.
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
        if (networkCard == null || networkCard.equals("Default")) {
            // "Default" means the adapter the board is normally used with, and
            // that differs per target: e1000 is the PC default, while virt has
            // no on-board NIC and is documented with virtio-net-pci. Both
            // devices exist in both builds, this is about what the guest
            // images for that architecture expect to find.
            networkCard = ArchDefinitions.isArm() ? "virtio-net-pci" : "e1000";
        }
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
     * ARM firmware.
     *
     * <p>Both EDK2 builds are 64 MiB pflash images, which is exactly one bank
     * of the virt machine's flash array (VIRT_FLASH is 128 MiB, split into
     * code at 0x0 and variables at 0x4000000). They cannot be loaded through
     * -bios: that path copies the file into guest RAM, and a flash layout is
     * not a RAM image. The code bank goes to pflash unit 0 read-only, the
     * writable variable store to unit 1.</p>
     *
     * <p>Choosing "None" leaves the command line untouched, which is what a
     * direct kernel boot (-kernel/-initrd/-append) needs.</p>
     */
    private void addArmBiosOptions(ArrayList<String> paramsList) {
        String bios = getMachine().getBios();
        if (bios == null || bios.isEmpty()
                || ArchDefinitions.BIOS_ARM_NONE.equals(bios)
                // "Auto" is what machines created by an older build carry.
                || ArchDefinitions.BIOS_AUTO.equals(bios))
            return;

        // pflash only exists on the virt machine; the older ARM boards have
        // no flash array at all, so UEFI is simply not available there.
        String machineType = getMachine().getMachineType();
        if (machineType != null && !machineType.equals("Default")
                && !machineType.startsWith("virt")) {
            Log.w(TAG, "UEFI needs the pflash of the virt machine, '"
                    + machineType + "' has none; booting without firmware");
            return;
        }

        boolean arm32 = ArchDefinitions.BIOS_ARM_EFI32.equals(bios);
        File code = armFirmware(arm32
                ? ArchDefinitions.ARM_EFI32_CODE_FILE
                : ArchDefinitions.ARM_EFI64_CODE_FILE);
        if (code == null)
            return;

        File vars = new File(LimboApplication.getBasefileDir(),
                arm32 ? ArchDefinitions.ARM_EFI32_VARS_FILE
                        : ArchDefinitions.ARM_EFI64_VARS_FILE);
        if (!vars.exists() || vars.length() == 0) {
            File template = armFirmware(ArchDefinitions.ARM_EFI_VARS_TEMPLATE);
            if (template == null)
                return;
            try {
                java.nio.file.Files.copy(template.toPath(), vars.toPath());
            } catch (Exception e) {
                Log.e(TAG, "Could not create the EFI variable store: " + e.getMessage());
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

    /**
     * Returns a firmware image from the roms directory, unpacking the gzipped
     * copy that ships in assets on first use. The images are 64 MiB of mostly
     * 0xFF, so shipping them raw would cost 192 MiB of assets; unpacking takes
     * a moment but happens once per image.
     */
    private File armFirmware(String fileName) {
        File target = new File(LimboApplication.getBasefileDir(), fileName);
        if (target.exists() && target.length() > 0)
            return target;

        File packed = new File(LimboApplication.getBasefileDir(),
                fileName + ArchDefinitions.ARM_FIRMWARE_PACKED_SUFFIX);
        if (!packed.exists()) {
            Log.e(TAG, "Firmware image is missing: " + packed.getAbsolutePath());
            return null;
        }

        // Unpack next to the target and rename at the end, so an interrupted
        // run cannot leave a half image that looks complete next time.
        File tmp = new File(target.getAbsolutePath() + ".part");
        try (java.util.zip.GZIPInputStream in = new java.util.zip.GZIPInputStream(
                new java.io.BufferedInputStream(new java.io.FileInputStream(packed)));
             java.io.OutputStream out = new java.io.BufferedOutputStream(
                     new java.io.FileOutputStream(tmp))) {
            byte[] buffer = new byte[1 << 16];
            int read;
            while ((read = in.read(buffer)) > 0)
                out.write(buffer, 0, read);
        } catch (Exception e) {
            Log.e(TAG, "Could not unpack " + packed.getName() + ": " + e.getMessage());
            tmp.delete();
            return null;
        }

        if (!tmp.renameTo(target)) {
            Log.e(TAG, "Could not install " + target.getAbsolutePath());
            tmp.delete();
            return null;
        }
        return target;
    }

    /**
     * Selects the x86 firmware image. "Auto" means no -bios at all: -L already
     * points QEMU at the roms directory and it picks the matching firmware
     * itself. OVMF needs an explicit pair of pflash drives.
     */
    private void addBiosOptions(ArrayList<String> paramsList) {
        if (ArchDefinitions.isArm()) {
            addArmBiosOptions(paramsList);
            return;
        }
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

    /**
     * Maps the PC-style -vga keywords onto device models for the ARM targets.
     *
     * <p>-vga is resolved by the machine itself in its init(): the PC boards
     * call pci_vga_init()/isa_vga_init(), and no ARM board does. Passing
     * -vga std to qemu-system-aarch64 therefore creates nothing at all, the
     * guest runs without a framebuffer and Limbo shows a black screen. The
     * same adapters exist as devices and work on any board with a PCI bus
     * (virt, versatilepb, vexpress, sbsa-ref), so the values stored by an
     * older build keep working after this translation. vmware-svga is x86-only
     * in this build (CONFIG_VMWARE_VGA), so it degrades to the standard VGA
     * device instead of failing to start.</p>
     */
    private static String armVgaDevice(String vga) {
        switch (vga) {
            case "":
            case "Default":
            case "std":
                return "VGA";
            case "cirrus":
                return "cirrus-vga";
            case "vmware":
                return "VGA";
            case "virtio":
                return "virtio-gpu-pci";
            default:
                // Already a device model (virtio-gpu-pci, VGA, ati-vga,...)
                return vga;
        }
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
        // -vga only works on the PC machines; an ARM board never instantiates
        // the adapter itself, so the classic keyword values are translated to
        // the matching device model instead of being handed to -vga.
        if (ArchDefinitions.isArm())
            vga = armVgaDevice(vga);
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
            // ldsp is Limbo's own EGL/GLES backend, it only exists in the
            // 11.x build.
            if (legacyQemu()) {
                paramsList.add("sdl");
            } else if (LimboSettingsManager.useLimboDisplay(
                    LimboApplication.getInstance())) {
                paramsList.add("ldsp");
            } else {
                paramsList.add("sdl,gl=on");
            }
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
        // The drive is also created when the user enabled it but has not
        // picked a disc yet: an empty tray is the only way to insert a medium
        // later, because an IDE port cannot be hot-added after the machine
        // started.
        String cd2ImagePath = getDriveFilePath(getMachine().getCd2ImagePath());
        if (cd2ImagePath != null || getMachine().isEnableCD2()) {
            if (Config.legacyDrives) {
                if (cd2ImagePath != null) {
                    paramsList.add("-cdrom");
                    paramsList.add(cd2ImagePath);
                }
            } else {
                addStorageDevice(paramsList, cd2ImagePath == null ? "" : cd2ImagePath,
                        CD2_DRIVE_INDEX, getMachine().getCD2Interface(), true);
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
    /**
     * The file "View Log" reads.  QEMU's output is captured by the JNI layer
     * (limbo_log_begin) and written straight to this path: re-reading logcat
     * from inside the app cannot work, because a normal app has held no
     * READ_LOGS permission since Android 4.1 and the collector came back
     * empty no matter what QEMU printed.
     */
    public static String getQemuLogPath() {
        if (Config.logFilePath == null) {
            Config.logFilePath = LimboApplication.getInstance().getCacheDir()
                    + "/" + Config.destLogFilename;
        }
        return Config.logFilePath;
    }

    public String start() {
        String res = null;
        applySdlScaleMode();
        prepareVulkanIcd();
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
     * Writes the Vulkan ICD manifest that points at the selected driver.
     *
     * <p>Android's system loader deliberately ignores VK_ICD_FILENAMES and
     * only scans /vendor/lib64/hw, so a non-root app cannot make it load a
     * driver from its own directory. Limbo therefore ships its own copy of
     * the Khronos loader (libvulkan_limbo.so); that loader reads this
     * manifest.</p>
     *
     * <p>Imported AdrenoTools packages export the Vulkan HAL entry point
     * (HMI) instead of an ICD, so for those the manifest points at
     * libvulkan_hal_shim.so and the library itself is passed through
     * LIMBO_VULKAN_DRIVER. DriverStore owns the selection.</p>
     */
    private void prepareVulkanIcd() {
        Machine machine = getMachine();
        String vga = machine != null ? machine.getVga() : null;

        /*
         * The "software rendering" switch of the VMware SVGA adapter points
         * the loader at lavapipe and ignores the GPU entirely.  It has to be
         * decided here, before QEMU starts, because the runtime reads
         * LIMBO_VULKAN_ICD once when the device is realised.
         */
        if (com.max2idea.android.limbo.machine.VmvgaOptions.isSoft(vga)
                && com.max2idea.android.limbo.driver.DriverStore
                        .prepareSoftwareVulkan(LimboApplication.getInstance())) {
            return;
        }

        com.max2idea.android.limbo.driver.DriverStore.prepareVulkan(
                LimboApplication.getInstance());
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


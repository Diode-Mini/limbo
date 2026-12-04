package com.limbo.emu.main;

import android.os.Bundle;

import com.max2idea.android.limbo.links.LinksManager;
import com.max2idea.android.limbo.log.Logger;
import com.max2idea.android.limbo.main.Config;
import com.max2idea.android.limbo.main.LimboActivity;
import com.max2idea.android.limbo.main.LimboApplication;
import com.max2idea.android.limbo.main.LimboSettingsManager;
import com.max2idea.android.limbo.main.QemuVersions;

/**
 * aarch64 front end. Same library, same UI, different guest architecture:
 * the only things that change here are the architecture handed to the machine
 * defaults and the QEMU system emulator that gets mapped into the process.
 */
public class LimboEmuActivity extends LimboActivity {

    public void onCreate(Bundle bundle) {
        LimboApplication.arch = Config.Arch.arm64;

        /* The 2.9.1 runtime only contains qemu-system-x86_64.  The setting is
         * global and survives a reinstall, so an ARM build can inherit it from
         * a previous x86 session; without this it would try to load a library
         * that is not in the APK. */
        if (QemuVersions.isLegacy()) {
            LimboSettingsManager.setQemuVersion(this, Config.QEMU_VERSION_11);
        }

        Config.clientClass = this.getClass();
        Config.enableKVM = true;
        Config.enableEmulatedFloppy = false;
        Config.enableEmulatedSDCard = true;
        //XXX; only for 64bit hosts, also make sure you have qemu 2.9.1 arm-softmmu and above compiled
        if (LimboApplication.isHost64Bit() && Config.enableMTTCG)
            Config.enableMTTCG = true;
        else
            Config.enableMTTCG = false;
        Config.osImages.put(getString(R.string.DebianArmLinux), new LinksManager.LinkInfo(getString(R.string.DebianArmLinux),
                getString(R.string.DebianArmLinuxDescr),
                "https://github.com/limboemu/limbo/wiki/Debian-ARM-Linux",
                LinksManager.LinkType.ISO));
        super.onCreate(bundle);
        /*
         * No Logger.setupLogFile("/limbo/limbo-arm-log.txt") here.
         *
         * That path was the file the old native logger wrote.  The native side
         * no longer writes it (QEMU's stdout/stderr go to logcat and
         * FileUtils.startLogging() copies logcat into cache/limbolog.txt), so
         * pointing Config.logFilePath at it made View Log read a file frozen
         * at the last time that logger existed -- same bytes, same timestamp,
         * every launch, no matter what the collector did.
         */
    }

    protected void loadQEMULib() {
        // Only one QEMU build is mapped per process: the two backends export
        // the same symbol names and the first one loaded wins the dynamic
        // lookup for the second.
        System.loadLibrary("qemu-system-aarch64");
    }
}

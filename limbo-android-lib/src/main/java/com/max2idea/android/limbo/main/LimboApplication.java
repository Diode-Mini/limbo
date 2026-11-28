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
package com.max2idea.android.limbo.main;

import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;
import android.util.Log;

import com.limbo.emu.lib.R;
import com.max2idea.android.limbo.files.FileUtils;
import com.max2idea.android.limbo.log.Logger;
import com.max2idea.android.limbo.machine.Dispatcher;
import com.max2idea.android.limbo.machine.FavOpenHelper;
import com.max2idea.android.limbo.machine.MachineOpenHelper;
import com.max2idea.android.limbo.toast.ToastUtils;
import com.max2idea.android.limbo.ui.Motion;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;

/**
 * We use the application context for the initiliazation of some of the Storage and
 * Controller implementations.
 */
public class LimboApplication extends Application {
    private static final String TAG = "LimboApplication";
    //Do not update these directly, see inherited project java files
    public static Config.Arch arch;
    private static Context sInstance;
    private static String qemuVersionString;
    private static int qemuVersion;
    private static String limboVersionString;
    private static int limboVersion;

    public static Context getInstance() {
        return sInstance;
    }

    public static void setupEnv(Context context) {
        try {
            // NOTE: use the real application id, not the java package of the caller:
            // the x86/arm frontends live in com.limbo.emu.main.* while the installed
            // package is com.limbo.emu.main.<arch>, so getPackage() would throw
            // NameNotFoundException and leave both version strings null.
            PackageInfo packageInfo = context.getPackageManager().getPackageInfo(context.getPackageName(),
                    PackageManager.GET_META_DATA);
            limboVersion = packageInfo.versionCode;
            limboVersionString = packageInfo.versionName;
            Log.d(TAG, "Limbo Version: " + limboVersion);
            Log.d(TAG, "Limbo Version Code: " + limboVersionString);

            qemuVersionString = FileUtils.LoadFile(context, "QEMU_VERSION", false);
            String [] qemuVersionParts = qemuVersionString.trim().split("\\.");
            qemuVersion = Integer.parseInt(qemuVersionParts[0]) * 10000
                    + Integer.parseInt(qemuVersionParts[1]) * 100
                    + Integer.parseInt(qemuVersionParts[2]);
            Log.d(TAG, "Qemu Version: " + qemuVersionString);
            Log.d(TAG, "Qemu Version Number: " + qemuVersion);
        } catch (Exception e) {
            e.printStackTrace();
            ToastUtils.toastShort(context, context.getString(R.string.couldNotLoadVersionInfo) + e);
        }
    }

    public static String getUserId(Context context) {
        String userid = "None";
        try {
            ApplicationInfo appInfo = context.getPackageManager().getApplicationInfo(context.getPackageName(),
                    PackageManager.GET_META_DATA);
            userid = appInfo.uid + "";
        } catch (PackageManager.NameNotFoundException e) {
            e.printStackTrace();
        }
        return userid;
    }

    public static boolean isHost64Bit() {
        return Build.SUPPORTED_64_BIT_ABIS != null && Build.SUPPORTED_64_BIT_ABIS.length > 0;
    }

    // Legacy
    public static boolean isHostX86_64() {
        if (Build.SUPPORTED_64_BIT_ABIS != null) {
            for (int i = 0; i < Build.SUPPORTED_64_BIT_ABIS.length; i++)
                if (Build.SUPPORTED_64_BIT_ABIS[i].equals("x86_64"))
                    return true;
        }
        return false;
    }

    // Legacy
    public static boolean isHostX86() {
        if (Build.SUPPORTED_32_BIT_ABIS != null) {
            for (int i = 0; i < Build.SUPPORTED_32_BIT_ABIS.length; i++)
                if (Build.SUPPORTED_32_BIT_ABIS[i].equals("x86"))
                    return true;
        }
        return false;
    }

    public static boolean isHostArm() {
        if (Build.SUPPORTED_32_BIT_ABIS != null) {
            for (int i = 0; i < Build.SUPPORTED_32_BIT_ABIS.length; i++)
                if (Build.SUPPORTED_32_BIT_ABIS[i].equals("armeabi-v7a"))
                    return true;
        }
        return false;
    }

    public static boolean isHostArmv8() {
        if (Build.SUPPORTED_64_BIT_ABIS != null) {
            for (int i = 0; i < Build.SUPPORTED_64_BIT_ABIS.length; i++)
                if (Build.SUPPORTED_64_BIT_ABIS[i].equals("arm64-v8a"))
                    return true;
        }
        return false;
    }

    public static ViewListener getViewListener() {
        return Dispatcher.getInstance();
    }

    public static String getBasefileDir() {
        return getInstance().getCacheDir() + "/limbo/";
    }

    public static String getTmpFolder() {
        return getBasefileDir() + "var/tmp"; // Do not modify
    }

    public static String getMachineDir() {
        return getBasefileDir() + Config.machineFolder;
    }

    public static String getLocalQMPSocketPath() {
        return getInstance().getCacheDir() + "/qmpsocket";
    }

    public static String getQemuVersionString() {
        return qemuVersionString;
    }

    public static int getQemuVersion() {
        return qemuVersion;
    }

    public static String getLimboVersionString() {
        return limboVersionString;
    }

    public static int getLimboVersion() {
        return limboVersion;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        /* 动效总闸：必须在任何 Activity 起来之前定下来，所以放在最前面。
         * 设置里一改就重启（Relaunch），运行期间两套行为不会混在一起。 */
        Motion.setEnabled(!LimboSettingsManager.getReduceAnimations(this));
        /* Start collecting before anything can fail. A runtime switch that dies
         * in onCreate used to leave nothing at all: the collector had not been
         * started yet, so neither the QEMU lines nor a native tombstone reached
         * the log file, and the previous session's file was the only clue left. */
        Logger.setupLogFile("/" + Config.destLogFilename);
        installCrashHandler();
        FileUtils.startLogging();
        try {
            Class.forName("android.os.AsyncTask");
        } catch (Throwable ignore) {
            // ignored
        }
        MachineOpenHelper.initialize(this);
        FavOpenHelper.initialize(this);
        setupFolders();
    }

    /** Writes an uncaught Java exception to cache/crash.txt together with the
     *  runtime that was selected, so a failed 2.9.1 switch can be diagnosed. */
    private void installCrashHandler() {
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread thread, Throwable error) {
                try {
                    File out = new File(getCacheDir(), "crash.txt");
                    PrintWriter writer = new PrintWriter(new FileWriter(out, false));
                    writer.println("time: " + new java.util.Date());
                    writer.println("qemu runtime: " + QemuVersions.current()
                            + " (legacy=" + QemuVersions.isLegacy() + ")");
                    writer.println("thread: " + thread.getName());
                    error.printStackTrace(writer);
                    writer.flush();
                    writer.close();
                } catch (Throwable ignored) {
                    // never mask the original crash
                }
                if (previous != null)
                    previous.uncaughtException(thread, error);
            }
        });
    }

    private void setupFolders() {
        Config.storagedir = Environment.getExternalStorageDirectory().toString();
        File folder = new File(LimboApplication.getTmpFolder());
        if (!folder.exists()) {
            boolean res = folder.mkdirs();
            if (!res) {
                Log.e(TAG, "Could not create temp folder: " + folder.getPath());
            }
        }
    }
}

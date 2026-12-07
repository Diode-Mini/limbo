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

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.preference.PreferenceActivity;
import android.preference.PreferenceManager;
import android.text.InputType;
import android.text.method.HideReturnsTransformationMethod;
import android.text.method.PasswordTransformationMethod;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.limbo.emu.lib.R;
import com.max2idea.android.limbo.machine.MachineController;
import com.max2idea.android.limbo.network.NetworkUtils;
import com.max2idea.android.limbo.toast.ToastUtils;

import java.util.HashSet;
import java.util.Set;

public class LimboSettingsManager extends PreferenceActivity {
    private static final String TAG = "LimboSettingsManager";

    // DNS server
    public static String getDNSServer(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getString("dnsServer", Config.defaultDNSServer);
    }

    public static void setDNSServer(Context context, String dnsServer) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        SharedPreferences.Editor edit = prefs.edit();
        edit.putString("dnsServer", dnsServer);
        edit.apply();
    }

    // Screen
    public static int getOrientationSetting(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        int orientation = Integer.parseInt(prefs.getString("orientationPref", "0"));
        return orientation;
    }

    public static boolean getAlwaysShowMenuToolbar(Context activity) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        return prefs.getBoolean("AlwaysShowMenuToolbar", false);
    }

    public static boolean getFullscreen(Context activity) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        return prefs.getBoolean("ShowFullscreen", true);
    }

    // 标题栏显示客户机频率（吞吐量折算），默认关闭
    public static boolean getShowCpuFreq(Context activity) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        return prefs.getBoolean("ShowCpuFreq", false);
    }

    public static void setShowCpuFreq(Context activity, boolean value) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        SharedPreferences.Editor edit = prefs.edit();
        edit.putBoolean("ShowCpuFreq", value);
        edit.apply();
    }

    // updates
    public static boolean getPromptUpdateVersion(Context context) {
        if(!Config.enableSoftwareUpdates)
            return false;
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getBoolean("updateVersionPrompt", Config.defaultCheckNewVersion);
    }

    public static void setPromptUpdateVersion(Context context, boolean value) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        SharedPreferences.Editor edit = prefs.edit();
        edit.putBoolean("updateVersionPrompt", value);
        edit.apply();
    }

    // advanced
    public static boolean getPrio(Context activity) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        return prefs.getBoolean("HighPrio", false);
    }

    // files
    public static boolean getEnableLegacyFileManager(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getBoolean("EnableLegacyFileManager", false);
    }

    public static String getLastDir(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getString("lastDir", null);
    }

    public static void setLastDir(Context context, String imagesPath) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        SharedPreferences.Editor edit = prefs.edit();
        edit.putString("lastDir", imagesPath);
        edit.apply();
    }

    public static String getImagesDir(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getString("imagesDir", null);
    }

    public static void setImagesDir(Context context, String imagesPath) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        SharedPreferences.Editor edit = prefs.edit();
        edit.putString("imagesDir", imagesPath);
        edit.apply();
    }

    public static String getExportDir(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getString("exportDir", null);
    }

    public static void setExportDir(Context context, String imagesPath) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        SharedPreferences.Editor edit = prefs.edit();
        edit.putString("exportDir", imagesPath);
        edit.apply();
    }

    public static String getSharedDir(Context context) {
        String lastDir = Environment.getExternalStorageDirectory().getPath();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getString("sharedDir", lastDir);
    }

    public static void setSharedDir(Context context, String lastDir) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        SharedPreferences.Editor edit = prefs.edit();
        edit.putString("sharedDir", lastDir);
        edit.apply();
    }

    // exit code
    public static int getExitCode(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getInt("exitCode", Config.EXIT_SUCCESS);
    }

    //XXX: we need to make sure this gets written to preferences right before we call System.exit()
    // so we need to use commit instead of apply
    @SuppressLint("ApplySharedPref")
    public static void setExitCode(Context context, int exitCode) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        SharedPreferences.Editor edit = prefs.edit();
        edit.putInt("exitCode", exitCode);
        edit.commit();
    }

    public static boolean isFirstLaunch(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getBoolean("firstTime" + LimboApplication.getLimboVersionString(), true);
    }

    public static void setFirstLaunch(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        SharedPreferences.Editor edit = prefs.edit();
        edit.putBoolean("firstTime" + LimboApplication.getLimboVersionString(), false);
        edit.apply();
    }

    // Key Mapper
    public static Set<String> getKeyMappers(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        Set<String> set = new HashSet<>();
        return prefs.getStringSet("keyMappers", set);
    }

    public static void setKeyMappers(Context context, Set<String> keyMappers) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        SharedPreferences.Editor edit = prefs.edit();
        edit.putStringSet("keyMappers", keyMappers);
        edit.apply();
    }

    public static int getKeyMapperSize(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        String sizeStr = prefs.getString("keyMapperSize", "3");
        return Integer.parseInt(sizeStr);
    }

    // VNC
    public static boolean getVNCEnablePassword(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getBoolean("enableVNCPassword", false);
    }

    public static String getVNCPass(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getString("vncPass", "");
    }

    public static void setVNCPass(Context context, String value) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        SharedPreferences.Editor edit = prefs.edit();
        edit.putString("vncPass", value);
        edit.apply();
    }

    public static boolean getEnableExternalVNC(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getBoolean("enableExternalVNC", false);
    }

    // QMP
    public static boolean getEnableQmp(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getBoolean("enableQMP", true);
    }

    /** QEMU runtime the user picked in the main menu: 11.1.1 or 2.9.1. */
    public static String getQemuVersion(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getString("qemuVersion", Config.QEMU_VERSION_DEFAULT);
    }

    public static void setQemuVersion(Context context, String version) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        // commit(), not apply(): the caller kills the process right after this to
        // switch runtimes, and an async write can be lost with it.
        prefs.edit().putString("qemuVersion", version).commit();
    }

    public static boolean getEnableExternalQMP(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getBoolean("enableExternalQMP", false);
    }

    public static boolean getImmersiveMode(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getBoolean("immersiveMode", false);
    }

    /**
     * 关掉全部界面动效。给性能吃紧的设备用：动画本身的开销不大，但每一帧
     * 都要重新测量、布局、重绘，老旧 GPU 上就是“卡不卡”的差别。
     *
     * <p>读一次就固定在 {@code Motion} 的静态字段里，所以改完必须重启进程，
     * 否则同一个界面里会混着新旧两套行为。</p>
     */
    public static boolean getReduceAnimations(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getBoolean("reduceAnimations", false);
    }

    public static void setReduceAnimations(Context context, boolean value) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        // commit(), not apply(): the caller kills the process right after this.
        prefs.edit().putBoolean("reduceAnimations", value).commit();
    }

    public static int getKeyPressDelay(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        String sizeStr = prefs.getString("keyPressDelay", "100");
        return Integer.parseInt(sizeStr);
    }

    public static int getMouseButtonDelay(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        String sizeStr = prefs.getString("mouseButtonDelay", "100");
        return Integer.parseInt(sizeStr);
    }

    public static boolean getEnableAaudio(Context activity) {
        // LIMBO: AAudio is the only audio backend we ship, so it is always on.
        // The preference is gone from the UI on purpose.
        return true;
    }

    public static String getDiskCache(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getString("diskCachePref", context.getString(R.string.Default));
    }

    /**
     * Texture filtering used when the VM framebuffer is scaled to the screen.
     * One of "nearest", "linear" (default) or "anisotropic".
     */
    public static String getSDLScaleMode(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getString("sdlScaleMode", "linear");
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent data = new Intent();
        setResult(Config.SETTINGS_RETURN_CODE, data);
        addPrefs();
        getPreferenceManager().findPreference("enableVNCPassword").setOnPreferenceChangeListener(
                new android.preference.Preference.OnPreferenceChangeListener() {
                    @Override
                    public boolean onPreferenceChange(android.preference.Preference preference, Object newValue) {
                        if ((boolean) newValue)
                            promptVNCPass(LimboSettingsManager.this);
                        return true;
                    }
                });
        getPreferenceManager().findPreference("vncPass").setOnPreferenceClickListener(
                new android.preference.Preference.OnPreferenceClickListener() {
                    @Override
                    public boolean onPreferenceClick(android.preference.Preference preference) {
                        promptVNCPass(LimboSettingsManager.this);
                        return true;
                    }
                });

        setupDiskCacheWarning();
        setupMotionToggle();
    }

    /**
     * 动效开关只在进程启动时读一次，所以一改就得重启——和切换 QEMU 版本
     * 走同一条路（{@link Relaunch}），而不是在这里想办法让正在跑的那套
     * 动画原地退场。
     */
    private void setupMotionToggle() {
        final android.preference.Preference pref =
                getPreferenceManager().findPreference("reduceAnimations");
        if (pref == null)
            return;
        pref.setOnPreferenceChangeListener(
                new android.preference.Preference.OnPreferenceChangeListener() {
                    @Override
                    public boolean onPreferenceChange(android.preference.Preference preference,
                                                      Object newValue) {
                        boolean reduce = (Boolean) newValue;
                        if (reduce == getReduceAnimations(LimboSettingsManager.this))
                            return false;
                        if (MachineController.getInstance().isRunning()) {
                            // Restarting would take the running VM down with the process.
                            ToastUtils.toastShort(LimboSettingsManager.this,
                                    getString(R.string.motionNeedsStoppedVM));
                            return false;
                        }
                        // 自己写：CheckBoxPreference 在返回 true 时才写，而且用的是
                        // apply()，进程 150ms 后就没了，那条异步写会跟着丢
                        setReduceAnimations(LimboSettingsManager.this, reduce);
                        Relaunch.restart(LimboSettingsManager.this);
                        return true;
                    }
                });
    }

    /**
     * cache=unsafe is the only disk cache mode QEMU will not flush on its own:
     * on an unclean shutdown the guest filesystem can be left corrupted. Ask
     * before switching, and stay on the previous value unless the user accepts.
     */
    private void setupDiskCacheWarning() {
        final android.preference.ListPreference pref =
                (android.preference.ListPreference) getPreferenceManager().findPreference("diskCachePref");
        if (pref == null)
            return;
        pref.setOnPreferenceChangeListener(
                new android.preference.Preference.OnPreferenceChangeListener() {
                    @Override
                    public boolean onPreferenceChange(android.preference.Preference preference,
                                                      Object newValue) {
                        if (!"unsafe".equals(newValue))
                            return true;
                        // Returning false keeps the old value; we set the new one
                        // ourselves once the user accepts, so a cancel is a no-op.
                        confirmUnsafeDiskCache(pref);
                        return false;
                    }
                });
    }

    private void confirmUnsafeDiskCache(final android.preference.ListPreference pref) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.cacheUnsafeTitle)
                .setMessage(R.string.cacheUnsafeMessage)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.cacheUnsafeContinue,
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                pref.setValue("unsafe");
                            }
                        })
                .show();
    }

    public void addPrefs() {
        addPreferencesFromResource(R.xml.settings);
        if(Config.enableSoftwareUpdates)
            addPreferencesFromResource(R.xml.software_updates);
        if(Config.enableImmersiveMode)
            addPreferencesFromResource(R.xml.immersive);
        // LIMBO: the "Enable Aaudio" preference has been removed, AAudio is mandatory
        // LIMBO: the GPU driver manager has been removed; the renderer picks
        // the platform driver automatically on non-Adreno devices.
    }

    public void promptVNCPass(final Activity activity) {
        final AlertDialog alertDialog;
        alertDialog = new AlertDialog.Builder(activity).create();
        alertDialog.setTitle(getString(R.string.VNCPassword));

        TextView textView = new TextView(activity);
        textView.setVisibility(View.VISIBLE);
        textView.setPadding(20, 20, 20, 20);
        textView.setText(getString(R.string.vncServer) + ": " + NetworkUtils.getVNCAddress(activity)
                + ":" + Config.defaultVNCPort + "\n" + getString(R.string.externalVNCWarning));

        final EditText passwdView = new EditText(activity);
        passwdView.setInputType(InputType.TYPE_CLASS_TEXT |
                InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        passwdView.setSelection(passwdView.getText().length());
        passwdView.setHint(R.string.Password);
        passwdView.setEnabled(true);
        passwdView.setVisibility(View.VISIBLE);
        passwdView.setSingleLine();

        LinearLayout mLayout = new LinearLayout(this);
        mLayout.setPadding(20, 20, 20, 20);
        mLayout.setOrientation(LinearLayout.VERTICAL);

        LinearLayout.LayoutParams textViewParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mLayout.addView(textView, textViewParams);

        LinearLayout.LayoutParams passwordViewParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mLayout.addView(passwdView, passwordViewParams);

        alertDialog.setView(mLayout);
        passwdView.setTag(false);
        passwdView.setTransformationMethod(new PasswordTransformationMethod());
        passwdView.setSelection(passwdView.getText().length());

        alertDialog.setButton(DialogInterface.BUTTON_POSITIVE, getString(android.R.string.ok), new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface dialog, int which) {
                if (passwdView.getText().toString().trim().equals("")) {
                    ToastUtils.toastShort(getApplicationContext(), getString(R.string.passwordCannotBeEmpty));
                } else {
                    LimboSettingsManager.setVNCPass(activity, passwdView.getText().toString());
                }
            }
        });
        alertDialog.setButton(DialogInterface.BUTTON_NEGATIVE, getString(R.string.Cancel), new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface dialog, int which) {
                LimboSettingsManager.setVNCPass(activity, null);
            }
        });


        alertDialog.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override
            public void onCancel(DialogInterface dialog) {
                LimboSettingsManager.setVNCPass(activity, null);
            }
        });
        alertDialog.show();

        try {
            Button passwordButton = alertDialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            passwordButton.setVisibility(View.VISIBLE);
            passwordButton.setBackgroundResource(android.R.drawable.ic_menu_view);
            passwordButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    if ((boolean) passwdView.getTag()) {
                        passwdView.setTransformationMethod(new PasswordTransformationMethod());
                    } else
                        passwdView.setTransformationMethod(new HideReturnsTransformationMethod());
                    passwdView.setTag(!(boolean) passwdView.getTag());
                    passwdView.setSelection(passwdView.getText().length());
                }
            });
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }


    public static boolean getPreventMouseOutOfBounds(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getBoolean("preventMouseOutOfBounds", false);
    }

    public static boolean getIgnoreBreakpointInvalidation(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getBoolean("ignoreBreakpointInvalidation", false);
    }

    /**
     * 显示后端。
     *
     * <p>sdl 是原来的实现，带完整的键盘、鼠标和运行菜单；ldsp 是 Limbo 自己的
     * EGL/GLES 后端，只负责把画面画到 Surface 上，输入还没接。</p>
     *
     * <p>默认 sdl：ldsp 现在只能看不能操作，误选会以为虚拟机坏了。</p>
     */
    public static final String DISPLAY_BACKEND_SDL = "sdl";
    public static final String DISPLAY_BACKEND_LDSP = "ldsp";
    public static final String KEY_DISPLAY_BACKEND = "displayBackend";

    public static String getDisplayBackend(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        // 上一版把 ldsp 当默认值，可它还没有输入，从那个版本升上来的人会
        // 看到一个能出画面却点不动的虚拟机。只迁移一次，之后用户自己选的照旧。
        if (prefs.getInt("displayBackendRev", 0) < 1) {
            prefs.edit()
                    .putString(KEY_DISPLAY_BACKEND, DISPLAY_BACKEND_SDL)
                    .putInt("displayBackendRev", 1)
                    .commit();
        }
        return prefs.getString(KEY_DISPLAY_BACKEND, DISPLAY_BACKEND_SDL);
    }

    public static void setDisplayBackend(Context context, String backend) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        prefs.edit().putString(KEY_DISPLAY_BACKEND, backend).apply();
    }

    public static boolean useLimboDisplay(Context context) {
        return DISPLAY_BACKEND_LDSP.equals(getDisplayBackend(context));
    }

}

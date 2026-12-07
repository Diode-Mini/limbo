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

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.SeekBar.OnSeekBarChangeListener;
import android.widget.TextView;

import androidx.appcompat.app.ActionBar;
import androidx.appcompat.widget.Toolbar;

import com.limbo.emu.lib.R;
import com.max2idea.android.limbo.files.FileUtils;
import com.max2idea.android.limbo.help.Help;
import com.max2idea.android.limbo.jni.VMExecutor;
import com.max2idea.android.limbo.keyboard.KeyboardUtils;
import com.max2idea.android.limbo.keymapper.KeyMapManager;
import com.max2idea.android.limbo.log.Logger;
import com.max2idea.android.limbo.machine.Machine;
import com.max2idea.android.limbo.machine.MachineAction;
import com.max2idea.android.limbo.machine.MachineController;
import com.max2idea.android.limbo.machine.MachineProperty;
import com.max2idea.android.limbo.qmp.HmpShell;
import com.max2idea.android.limbo.screen.ScreenUtils;
import com.max2idea.android.limbo.toast.ToastUtils;

import org.libsdl.app.SDLActivity;
import org.libsdl.app.SDLAudioManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Our overloaded SDLActivity with compatibility reroutes for the mouse and other extra functionality
 * for better usability. In general SDL is slower than VNC but offers Audio support for QEMU.
 */
public class LimboSDLActivity extends SDLActivity
        implements KeyMapManager.OnSendKeyEventListener, KeyMapManager.OnSendMouseEventListener,
        KeyMapManager.OnUnhandledTouchEventListener, MachineController.OnMachineStatusChangeListener,
        MachineController.OnEventListener {
    public static final int KEYBOARD = 10000;
    private static final String TAG = "LimboSDLActivity";

    public static boolean toggleKeyboardFlag = true;
    public static boolean isResizing = false;
    public static boolean pendingStop;
    private static boolean machineRunning;

    public static MouseMode mouseMode = MouseMode.Trackpad;
    private final ExecutorService mouseEventsExecutor = Executors.newFixedThreadPool(1);
    private final ExecutorService keyEventsExecutor = Executors.newFixedThreadPool(1);
    public DrivesDialogBox drives = null;
    public AudioManager am;
    protected int maxVolume;
    // store state
    private AudioTrack audioTrack;
    private AudioRecord mAudioRecord;
    private MonitorDialog monitorDialog;
    private HmpShell hmpShell;
    private KeyMapManager mKeyMapManager;
    private ViewListener viewListener;
    private volatile boolean quit = false;
    private View mGap;
    private boolean resettingLayout;

    /**
     * True when the VM renders through Limbo's own EGL backend ("ldsp")
     * instead of SDL.  The Surface is still the one this activity owns, so
     * the toolbar, the menus, the keyboard button and the log viewer are
     * identical for both backends - only the code that paints the Surface
     * differs, and that lives in QEMU.
     */
    private boolean ldspBackend;

    /** 标题下方副标题显示的客户机指令吞吐，缓存上次文本避免重复触发重排。 */
    private String mCpuFreqText;
    private Handler mCpuFreqHandler;
    private final Runnable mCpuFreqTick = new Runnable() {
        @Override
        public void run() {
            updateCpuFreqText();
            if (mCpuFreqHandler != null)
                mCpuFreqHandler.postDelayed(this, 1000);
        }
    };

    public void showHints() {
        ToastUtils.toastShortTop(this, getString(R.string.PressVolumeDownForRightClick));
    }

    public void setupToolBar() {
        Toolbar tb = findViewById(R.id.toolbar);
        setSupportActionBar(tb);

        // Get the ActionBar here to configure the way it behaves.
        ActionBar ab = getSupportActionBar();
        if (ab != null) {
            ab.setHomeAsUpIndicator(R.drawable.limbo); // set a custom icon
            ab.setDisplayShowHomeEnabled(true); // show or hide the default home
            ab.setDisplayHomeAsUpEnabled(true);
            ab.setDisplayShowCustomEnabled(true); // enable overriding the
            ab.setDisplayShowTitleEnabled(true); // disable the default title
            ab.setTitle(R.string.app_name);
            // 频率显示在标题正下方（副标题），必须用比标题小的字号和次要色，
            // 否则会抢标题的视觉重心。
            tb.setSubtitleTextColor(
                    getResources().getColor(R.color.md_on_surface_variant));
            // 频率开关打开时保留工具栏：没有标题栏就没有地方显示频率。
            if (!LimboSettingsManager.getAlwaysShowMenuToolbar(this)
                    && !LimboSettingsManager.getShowCpuFreq(this)) {
                ab.hide();
                // ActionBar.hide() only flips the visibility of the Toolbar view
                // and appcompat can re-show it during the decor setup; make sure
                // the very first layout already excludes it, otherwise the SDL
                // surface is a toolbar shorter than the screen.
                tb.setVisibility(View.GONE);
            }
        }
    }

    /**
     * 客户机指令吞吐，显示为工具栏副标题，即 "Limbo Arc" 标题正下方。
     *
     * <p>用副标题而不是自定义子 View：位置和左对齐由 Toolbar 自己保证，
     * 也不会被状态栏/灵动岛压到。数值来自 QEMU 侧按 translation block
     * 累加的指令数，除以墙上时间后单位就是"百万条指令/秒"，即 MIPS；
     * 多核时按核平均显示。</p>
     */
    private void updateCpuFreqText() {
        ActionBar ab = getSupportActionBar();
        if (ab == null)
            return;
        if (!LimboSettingsManager.getShowCpuFreq(this)) {
            if (mCpuFreqText != null) {
                mCpuFreqText = null;
                ab.setSubtitle(null);
            }
            return;
        }
        Machine machine = MachineController.getInstance().getMachine();
        int cpus = machine != null ? Math.max(1, machine.getCpuNum()) : 1;
        int total = VMExecutor.getGuestCpuMhz();
        String text = (total / cpus) + " MIPS";
        // setSubtitle() 每次都会走一遍 TextView 的排版，数值没变就不动它。
        if (!text.equals(mCpuFreqText)) {
            mCpuFreqText = text;
            ab.setSubtitle(text);
        }
    }

    private void startCpuFreqUpdates() {
        boolean on = LimboSettingsManager.getShowCpuFreq(this);
        VMExecutor.setGuestCpuFreqEnabled(on);
        if (!on)
            return;
        if (mCpuFreqHandler == null)
            mCpuFreqHandler = new Handler(Looper.getMainLooper());
        mCpuFreqHandler.postDelayed(mCpuFreqTick, 1000);
    }

    private void stopCpuFreqUpdates() {
        if (mCpuFreqHandler != null) {
            mCpuFreqHandler.removeCallbacks(mCpuFreqTick);
            mCpuFreqHandler = null;
        }
        VMExecutor.setGuestCpuFreqEnabled(false);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == Config.OPEN_IMAGE_FILE_REQUEST_CODE || requestCode == Config.OPEN_IMAGE_FILE_ASF_REQUEST_CODE) {
            String file;
            if (requestCode == Config.OPEN_IMAGE_FILE_ASF_REQUEST_CODE) {
                file = FileUtils.getFileUriFromIntent(this, data, true);
            } else {
                drives.fileType = FileUtils.getFileTypeFromIntent(this, data);
                file = FileUtils.getFilePathFromIntent(this, data);
            }
            if (drives != null && file != null)
                drives.setDriveAttr(drives.fileType, file);
        } else if (requestCode == Config.OPEN_LOG_FILE_DIR_REQUEST_CODE || requestCode == Config.OPEN_LOG_FILE_DIR_ASF_REQUEST_CODE) {
            String file;
            if (requestCode == Config.OPEN_LOG_FILE_DIR_ASF_REQUEST_CODE) {
                file = FileUtils.getFileUriFromIntent(this, data, true);
            } else {
                file = FileUtils.getDirPathFromIntent(this, data);
            }
            if (file != null) {
                FileUtils.saveLogToFile(this, file);
            }
        }
    }

    public synchronized void sendKeys(int [] codes) {
        sendKeys(codes, Config.keyDelay);
    }

    public synchronized void sendKeys(int [] codes, int delay) {
        for(int code : codes)
            sendKeyEvent(null, code, true, delay);
        for(int code : codes)
            sendKeyEvent(null, code, false, delay);
    }

    public synchronized void sendCtrlAlt(int code) {
        sendKeys(new int[]{KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_ALT_LEFT,
            code}, 100);
    }

    public synchronized void sendCtrlAltShift(int code) {
        sendKeys(new int[]{KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_ALT_LEFT,
                KeyEvent.KEYCODE_SHIFT_LEFT, code}, 100);
    }

    public void onDestroy() {
        stopCpuFreqUpdates();
        if (ldspBackend) {
            // The Surface dies with this activity; stop QEMU drawing into it.
            VMExecutor.setDisplaySurface(null);
        }
        if (monitorDialog != null) {
            if (monitorDialog.isShowing())
                monitorDialog.dismiss();
            monitorDialog = null;
        }
        if (hmpShell != null) {
            hmpShell.close();
            hmpShell = null;
        }

        mNextNativeState = NativeState.PAUSED;
        mIsResumedCalled = false;

        if (SDLActivity.mBrokenLibraries) {
            super.onDestroy();
            return;
        }

        SDLActivity.handleNativeState();
        SDLActivity.mSuspendOnly = true;
        removeListeners();
        quit = true;
        // Release the SDLThread parked in runSDLMain(). Without this it keeps a
        // stack frame pointing at this Activity (and its 170kB of views), which
        // is exactly the leak LeakCanary reports after disconnect/reconnect.
        synchronized (this) {
            notifyAll();
        }
        super.onDestroy();
    }

    private void removeListeners() {
        MachineController controller = MachineController.getInstance();
        controller.removeOnStatusChangeListener(this);
        // MachineController is a process-wide singleton: leaving the event
        // listener registered pins this Activity (and its whole view tree)
        // for the lifetime of the process.
        controller.removeOnEventListener(this);
        mKeyMapManager.setOnSendKeyEventListener(this);
        mKeyMapManager.setOnSendMouseEventListener(this);
        mKeyMapManager.setOnUnhandledTouchEventListener(this);
        setViewListener(null);
    }

    @Override
    public boolean onOptionsItemSelected(final MenuItem item) {
        super.onOptionsItemSelected(item);
        if (item.getItemId() == R.id.itemDrives) {
            // Show up removable devices dialog
            if (MachineController.getInstance().getMachine().hasRemovableDevices()) {
                drives = new DrivesDialogBox(LimboSDLActivity.this, R.style.Transparent, MachineController.getInstance().getMachine());
                drives.show();
            } else {
                ToastUtils.toastShort(this, getString(R.string.NoRemovableDevicesAttached));
            }
        } else if (item.getItemId() == R.id.itemReset) {
            LimboActivityCommon.promptResetVM(this, viewListener);
        } else if (item.getItemId() == R.id.itemShutdown) {
            KeyboardUtils.hideKeyboard(this, mSurface);
            LimboActivityCommon.promptStopVM(this, viewListener);
        } else if (item.getItemId() == R.id.itemDisconnet) {
            finish();
        } else if (item.getItemId() == R.id.itemMouse) {
            promptMouseMode();
        } else if (item.getItemId() == KEYBOARD || item.getItemId() == R.id.itemKeyboard) {
            //XXX: need to delay to work properly
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    toggleKeyboardFlag = KeyboardUtils.showKeyboard(LimboSDLActivity.this, toggleKeyboardFlag, mSurface);
                }
            }, 500);
        } else if (item.getItemId() == R.id.itemMonitor) {
            showMonitor();
        } else if (item.getItemId() == R.id.itemVolume) {
            promptVolume();
        } else if (item.getItemId() == R.id.itemSaveState) {
            LimboActivityCommon.promptSaveVM(this, viewListener);
        } else if (item.getItemId() == R.id.itemCtrlAltDel) {
            sendCtrlAltDel();
        } else if (item.getItemId() == R.id.itemHelp) {
            Help.showHelp(this);
        } else if (item.getItemId() == R.id.itemHideToolbar) {
            hideToolbar();
        } else if (item.getItemId() == R.id.itemDisplay) {
            promptSDLDisplay();
        } else if (item.getItemId() == R.id.itemViewLog) {
            Logger.viewLimboLog(this);
        } else if (item.getItemId() == R.id.itemKeyboardMapper) {
            toggleKeyMapper();
        } else if (item.getItemId() == R.id.itemSendText) {
            promptSendText();
        }

        invalidateOptionsMenu();
        return true;
    }

    private void promptSendText() {
        final AlertDialog alertDialog;
        alertDialog = new AlertDialog.Builder(this).create();
        alertDialog.setTitle(getString(R.string.SendText));
        final EditText text = new EditText(this);
        text.setText("");
        text.setEnabled(true);
        text.setVisibility(View.VISIBLE);
        text.setSingleLine();
        alertDialog.setView(text);

        ClipboardManager clipboardManager = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        ClipData clipData = clipboardManager.getPrimaryClip();
        if (clipData != null) {
            if (clipData.getItemCount() > 0)
                text.setText(clipData.getItemAt(0).getText());
        }

        alertDialog.setButton(DialogInterface.BUTTON_POSITIVE, getString(R.string.Send), new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface dialog, int which) {
                String textStr = text.getText().toString();
                sendText(textStr);
            }
        });
        alertDialog.show();
    }

    public void hideToolbar() {
        ActionBar bar = getSupportActionBar();
        if (bar != null) {
            bar.hide();
        }
    }

    private void promptMouseMode() {

        String[] items = {
                getString(R.string.TrackpadDescr),
                getString(R.string.TouchScreen),
                getString(R.string.ExternalMouseDescr)
        };
        final AlertDialog.Builder mBuilder = new AlertDialog.Builder(this);
        mBuilder.setTitle(R.string.Mouse);
        mBuilder.setSingleChoiceItems(items, -1, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int i) {
                switch (i) {
                    case 0:
                        setTrackpadMode();
                        break;
                    case 1:
                    case 2:
                        promptAbsoluteDevice(i == 2);
                        break;
                    default:
                        break;
                }
                dialog.dismiss();
            }
        });
        final AlertDialog alertDialog = mBuilder.create();
        alertDialog.show();
    }

    protected void setTrackpadMode() {
        try {
            ScreenUtils.updateOrientation(this, -1);
            mouseMode = MouseMode.Trackpad;
            invalidateOptionsMenu();
            ((LimboSDLSurface) mSurface).refreshSurfaceView();
        } catch (Exception ex) {
            if (Config.debug)
                ex.printStackTrace();
        }

    }

    private void promptAbsoluteDevice(final boolean externalMouse) {
        final AlertDialog alertDialog;
        alertDialog = new AlertDialog.Builder(this).create();
        alertDialog.setTitle(getString(R.string.desktopMode));

        LinearLayout mLayout = new LinearLayout(this);
        mLayout.setPadding(20, 20, 20, 20);
        mLayout.setOrientation(LinearLayout.VERTICAL);

        TextView textView = new TextView(this);
        textView.setVisibility(View.VISIBLE);
        String instructions = getString(R.string.absolutePointerInstructions);
        if (externalMouse)
            instructions += "\n" + getString(R.string.externalMouseInstructions);
        textView.setText(instructions);
        mLayout.addView(textView);
        alertDialog.setView(mLayout);
        alertDialog.setButton(DialogInterface.BUTTON_POSITIVE, getString(R.string.Ok), new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface dialog, int which) {
                // we handle external mouse at all times
                if (!externalMouse)
                    setTouchScreenMode();
                alertDialog.dismiss();
            }
        });
        alertDialog.setButton(DialogInterface.BUTTON_NEGATIVE, getString(R.string.Cancel), new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface dialog, int which) {
                alertDialog.dismiss();
            }
        });
        alertDialog.show();

    }

    protected void setTouchScreenMode() {
        try {
            mouseMode = MouseMode.TOUCHSCREEN;
            invalidateOptionsMenu();
            ((LimboSDLSurface) mSurface).refreshSurfaceView();
        } catch (Exception ex) {
            if (Config.debug)
                ex.printStackTrace();
        }
    }

    private void sendCtrlAltDel() {
        sendCtrlAlt(KeyEvent.KEYCODE_FORWARD_DEL);
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        menu.clear();
        getMenuInflater().inflate(R.menu.sdlactivitymenu, menu);

        int maxMenuItemsShown = 4;
        int actionShow = MenuItem.SHOW_AS_ACTION_IF_ROOM;
        if (ScreenUtils.isLandscapeOrientation(this)) {
            maxMenuItemsShown = 6;
            actionShow = MenuItem.SHOW_AS_ACTION_ALWAYS;
        }

        // Remove scaling for now
        menu.removeItem(menu.findItem(R.id.itemScaling).getItemId());

        // Remove external mouse for now
        menu.removeItem(menu.findItem(R.id.itemExternalMouse).getItemId());

        menu.removeItem(menu.findItem(R.id.itemCtrlAltDel).getItemId());
        menu.removeItem(menu.findItem(R.id.itemCtrlC).getItemId());

        if (MachineController.getInstance().getMachine().getSoundCard() == null) {
            menu.removeItem(menu.findItem(R.id.itemVolume).getItemId());
            maxMenuItemsShown--;
        }

        for (int i = 0; i < menu.size() && i < maxMenuItemsShown; i++) {
            menu.getItem(i).setShowAsAction(actionShow);
        }
        LimboActivity.tintMenuIcons(menu);
        return true;
    }

    private void showMonitor() {
        // QEMU's own SDL text console needs a second window, which libSDL on
        // Android cannot create. The monitor therefore runs in-app and drives
        // QEMU over the QMP socket with human-monitor-command.
        // Always build a fresh dialog and socket. Re-showing the same instance
        // after it was dismissed leaves it with a shut-down executor, and the
        // old dialog's onStop() would close a shared socket underneath the new
        // one, which is why tapping "terminal" a second time used to do nothing.
        final boolean reopen = monitorDialog != null && monitorDialog.isShowing();
        if (reopen) {
            monitorDialog.dismiss();
            monitorDialog = null;
            // dismiss() removes the window on the next loop turn; showing the
            // replacement in the same frame makes the window manager drop it.
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!isFinishing() && !isDestroyed())
                        openMonitor();
                }
            }, 80);
            return;
        }
        openMonitor();
    }

    private void openMonitor() {
        hmpShell = new HmpShell();
        monitorDialog = new MonitorDialog(this, hmpShell);
        monitorDialog.show();
    }

    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_MULTIPLE && event.getKeyCode() == KeyEvent.KEYCODE_UNKNOWN) {
            sendText(event.getCharacters());
            return true;
        } else if (event.getKeyCode() == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_DOWN) {
            onBackPressed();
            return true;
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN) {
            // We emulate right click with volume down
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                sendRightClick();
            }
            return true;
        } else if (event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP) {
            // We emulate middle click with volume up
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                sendMiddleClick();
            }
            return true;
        } else {
            return super.dispatchKeyEvent(event);
        }
    }

    // FIXME: We need this to able to catch complex characters strings like
    // grave and send it as text
    public void sendText(String string) {
        KeyCharacterMap keyCharacterMap = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
        KeyEvent[] keyEvents = keyCharacterMap.getEvents(string.toCharArray());
        if (keyEvents == null)
            return;
        for (KeyEvent keyEvent : keyEvents) {
            if (keyEvent.getAction() == KeyEvent.ACTION_DOWN) {
                sendKeyEvent(null, keyEvent.getKeyCode(), true);
            } else if (keyEvent.getAction() == KeyEvent.ACTION_UP) {
                sendKeyEvent(null, keyEvent.getKeyCode(), false, 10);
            }
        }
    }

    protected void onCreate(Bundle savedInstanceState) {
        ldspBackend = !QemuVersions.isLegacy() && LimboSettingsManager.useLimboDisplay(this);
        if (ldspBackend) {
            // SDL normally asks for this when the guest sets its video mode;
            // ldsp does not talk to SDL at all, so the activity has to hold
            // the screen on itself or it dims after the usual timeout.
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        setupScreen();
        saveAudioState();
        super.onCreate(savedInstanceState);
        mSingleton = this;
        restoreAudioState();
        setupWidgets();
        setupListeners();
        setupToolBar();
        startCpuFreqUpdates();
        showHints();
        ScreenUtils.updateOrientation(this, -1);
        checkPendingActions();
        setupUserInterface();
        setupAudio();
        applyWindowFullscreen();

        // The window insets are still settling while we are being created (system
        // bars are being hidden by applyWindowFullscreen()), so the SDL surface
        // can be measured against the old, bar-padded window and the VM image is
        // drawn a bit smaller than the screen with black borders around it. Once
        // the window is really up, re-dispatch the insets and re-measure. This is
        // what showing/hiding the toolbar does by hand.
        if (mSurface != null) {
            mSurface.postDelayed(new Runnable() {
                @Override
                public void run() {
                    applyWindowFullscreen();
                    syncSurfaceWithWindow();
                }
            }, 600);
            mSurface.postDelayed(new Runnable() {
                @Override
                public void run() {
                    syncSurfaceWithWindow();
                }
            }, 1800);
        }
    }

    /**
     * Re-applies the window insets and forces the SDL surface to be measured
     * again, so it takes the whole screen once the system bars are gone.
     */
    private void syncSurfaceWithWindow() {
        View decor = getWindow().getDecorView();
        decor.requestApplyInsets();
        if (mSurface != null) {
            mSurface.requestLayout();
            View toolbar = findViewById(R.id.toolbar);
            Log.d(TAG, "surface sync: decor=" + decor.getWidth() + "x" + decor.getHeight()
                    + " surface=" + mSurface.getWidth() + "x" + mSurface.getHeight()
                    + " toolbar=" + (toolbar == null ? "null" : toolbar.getVisibility()));
        }
    }

    private void setupUserInterface() {
        Config.keyDelay = LimboSettingsManager.getKeyPressDelay(this);
        Config.mouseButtonDelay = LimboSettingsManager.getMouseButtonDelay(this);
    }

    private void setupScreen() {
        applyWindowFullscreen();
        PowerManager pm = (PowerManager) getApplicationContext().getSystemService(Context.POWER_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            if(pm.isSustainedPerformanceModeSupported())
                getWindow().setSustainedPerformanceMode(true);
        }
    }

    /**
     * Puts the SDL screen into fullscreen right away.
     * <p>
     * SDL only switches the window to fullscreen when QEMU reports a resolution
     * change. The first (and often only) report happens while this activity is
     * still being created, i.e. before the LimboSDLSurface exists, so it is
     * dropped. The screen then stays windowed - status and navigation bars
     * visible - until something forces a relayout (showing/hiding the toolbar),
     * which finally triggers LimboSDLSurface.refreshSurfaceView(). Applying the
     * window flags ourselves makes the first frame fullscreen.
     */
    private void applyWindowFullscreen() {
        if (!LimboSettingsManager.getFullscreen(this))
            return;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FORCE_NOT_FULLSCREEN);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        // keep SDL in sync so it re-hides the bars if the user swipes them out
        mFullscreenModeActive = true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // draw into the notch area as well, same as SDL does when QEMU asks
            // for fullscreen
            WindowManager.LayoutParams attrs = getWindow().getAttributes();
            attrs.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(attrs);
        }
    }

    private void setupListeners() {
        MachineController.getInstance().addOnStatusChangeListener(this);
        MachineController.getInstance().addOnEventListener(this);
        setViewListener(LimboApplication.getViewListener());
    }

    public void setViewListener(ViewListener viewListener) {
        this.viewListener = viewListener;
    }

    private void saveAudioState() {
        audioTrack = SDLAudioManager.mAudioTrack;
        mAudioRecord = SDLAudioManager.mAudioRecord;
    }

    private void restoreAudioState() {
        SDLAudioManager.mAudioTrack = audioTrack;
        SDLAudioManager.mAudioRecord = mAudioRecord;
    }

    private void setupWidgets() {
        mSurface = new LimboSDLSurface(this, this);

        setContentView(R.layout.limbo_sdl);
        mLayout = (RelativeLayout) findViewById(R.id.sdl_layout);

        setupKeyMapManager();
        RelativeLayout mLayout = (RelativeLayout) findViewById(R.id.sdl);
        mLayout.addView(mSurface);

        mGap = (View) findViewById(R.id.gap);
        updateLayout(getResources().getConfiguration().orientation);

        setupLdspSurface();

    }

    /**
     * Hands the SurfaceView's Surface to QEMU's ldsp backend.
     *
     * <p>Nothing here goes through SDL: the SDL video subsystem is only
     * initialised when QEMU is started with "-display sdl", so in ldsp mode
     * the SDLSurface above is an ordinary (empty) SurfaceView whose buffer we
     * lend to QEMU.  That is why the activity - and therefore the whole
     * runtime UI - can be shared by both backends.</p>
     */
    private void setupLdspSurface() {
        if (!ldspBackend || mSurface == null) {
            return;
        }
        mSurface.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                VMExecutor.setDisplaySurface(holder.getSurface());
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format,
                                       int width, int height) {
                // ldsp re-reads the window size every frame, nothing to do.
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                VMExecutor.setDisplaySurface(null);
            }
        });
    }

    private void setupKeyMapManager() {
        try {
            int size = LimboSettingsManager.getKeyMapperSize(this);
            mKeyMapManager = new KeyMapManager(this, mSurface, size, 2 * size);
            mKeyMapManager.setOnSendKeyEventListener(this);
            mKeyMapManager.setOnSendMouseEventListener(this);
            mKeyMapManager.setOnUnhandledTouchEventListener(this);
        } catch (Exception e) {
            e.printStackTrace();
            ToastUtils.toastShort(this, e.getMessage());
        }

    }

    private void toggleKeyMapper() {
        KeyboardUtils.hideKeyboard(LimboSDLActivity.this, mSurface);
        boolean shown = mKeyMapManager.toggleKeyMapper();
        if (shown) {
            //XXX: force portrait when key mapper is on edit mode
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            toggleKeyboardFlag = KeyboardUtils.showKeyboard(LimboSDLActivity.this, false, mSurface);
        }
    }

    protected void onPause() {
        if (MachineController.getInstance().isRunning())
            notifyAction(MachineAction.UPDATE_NOTIFICATION,
                    getString(R.string.VMSuspended));
        super.onPause();
    }

    public void promptVolume() {

        final AlertDialog alertDialog;
        alertDialog = new AlertDialog.Builder(this).create();
        alertDialog.setTitle(getString(R.string.Volume));

        LinearLayout.LayoutParams volParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);

        LinearLayout t = createVolumePanel();
        t.setLayoutParams(volParams);

        ScrollView s = new ScrollView(this);
        s.addView(t);
        alertDialog.setView(s);
        alertDialog.setButton(android.app.Dialog.BUTTON_POSITIVE, getString(android.R.string.ok), new DialogInterface.OnClickListener() {

            public void onClick(DialogInterface dialog, int which) {
                alertDialog.cancel();
            }
        });
        alertDialog.show();

    }

    public LinearLayout createVolumePanel() {
        LinearLayout layout = new LinearLayout(this);
        layout.setPadding(20, 20, 20, 20);
        LinearLayout.LayoutParams volparams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT);
        SeekBar vol = new SeekBar(this);
        int volume;
        vol.setMax(maxVolume);
        volume = getCurrentVolume();
        vol.setProgress(volume);
        vol.setLayoutParams(volparams);
        ((SeekBar) vol).setOnSeekBarChangeListener(new OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean touch) {
                setVolume(progress);
            }

            public void onStartTrackingTouch(SeekBar arg0) {
            }

            public void onStopTrackingTouch(SeekBar arg0) {
            }
        });
        layout.addView(vol);
        return layout;
    }

    protected void onResume() {
        if (MachineController.getInstance().isRunning())
            notifyAction(MachineAction.UPDATE_NOTIFICATION,
                    getString(R.string.VMRunning));
        super.onResume();
    }

    public void loadLibraries() {
        //XXX: Do not remove we need this to prevent loading libraries from SDL so
        // we handle libraries for specific architectures later
    }

    @Override
    public void onSendKeyEvent(int keyCode, boolean down) {
        sendKeyEvent(null, keyCode, down);
    }

    @Override
    public void onSendMouseEvent(int button, boolean down) {
        // events from key mapper should be finger tool type with a delay
        sendMouseEvent(button, down ? 0 : 1, MotionEvent.TOOL_TYPE_FINGER, 0, 0);
    }

    @Override
    public void OnUnhandledTouchEvent(MotionEvent event) {
        if (isRelativeMode(event.getToolType(0)))
            processTrackPadEvents(event);
        else
            ((LimboSDLSurface) mSurface).onTouchProcess(mSurface, event);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        processTrackPadEvents(event);
        return true;
    }

    /**
     * For Virtual Trackpad we need relative coordinates so we capture the events from the
     * activity since we want to use the whole area for touch gestures therefore this should be
     * called from within the activity onTouchEvent callbacks
     *
     * @param event MotionEvent to be processed
     */
    public void processTrackPadEvents(MotionEvent event) {
        if (mouseMode == MouseMode.TOUCHSCREEN)
            return;
        ((LimboSDLSurface) mSurface).onTouchProcess(mSurface, event);
    }

    private void checkPendingActions() {
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                if (pendingStop) {
                    pendingStop = false;
                    LimboActivityCommon.promptStopVM(LimboSDLActivity.this, viewListener);
                }
            }
        }, 1000);

        if (!MachineController.getInstance().isPaused()) {
            machineRunning = true;
            // QEMU sets its initial video mode while this activity is still being
            // created, so the resolution change that normally asks SDL for
            // fullscreen was dropped (the surface did not exist yet). Ask again
            // once the surface is laid out and the VM is up.
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (machineRunning && mSurface != null) {
                        ((LimboSDLSurface) mSurface).refreshSurfaceView();
                    }
                }
            }, 1000);
        }

        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                if (MachineController.getInstance().isPaused())
                    notifyAction(MachineAction.CONTINUE_VM, 0);
            }
        }, 5000);
    }

    public void onBackPressed() {
        if (mKeyMapManager != null && mKeyMapManager.isEditMode()) {
            toggleKeyMapper();
        } else if (!LimboSettingsManager.getAlwaysShowMenuToolbar(this)) {
            ActionBar bar = getSupportActionBar();
            if (bar != null) {
                if (bar.isShowing())
                    bar.hide();
                else {
                    bar.show();
                }
            }
        } else {
            KeyboardUtils.hideKeyboard(this, mSurface);
            finish();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        invalidateOptionsMenu();
        updateLayout(newConfig.orientation);
        getWindow().getDecorView().post(new Runnable() {
            @Override
            public void run() {
                applyWindowFullscreen();
                syncSurfaceWithWindow();
            }
        });
    }

    public void updateLayout(int orientation) {
        if (orientation == Configuration.ORIENTATION_PORTRAIT)
            mGap.setVisibility(View.VISIBLE);
        else
            mGap.setVisibility(View.GONE);
    }

    public void promptSDLDisplay() {

        final AlertDialog alertDialog;
        alertDialog = new AlertDialog.Builder(this).create();
        alertDialog.setTitle(getString(R.string.display));

        LinearLayout.LayoutParams volParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);

        LinearLayout t = createSDLDisplayPanel();
        t.setLayoutParams(volParams);

        ScrollView s = new ScrollView(this);
        s.addView(t);
        alertDialog.setView(s);
        alertDialog.setButton(android.app.Dialog.BUTTON_POSITIVE, getString(R.string.Ok), new DialogInterface.OnClickListener() {

            public void onClick(DialogInterface dialog, int which) {
                alertDialog.cancel();
            }
        });
        alertDialog.show();
    }

    public LinearLayout createSDLDisplayPanel() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(20, 20, 20, 20);

        layout.addView(createRefreshRateSlider(R.string.DefaultRefreshRate, false));
        layout.addView(createRefreshRateSlider(R.string.IdleRefreshRate, true));

        return layout;
    }

    /**
     * One refresh rate slider. The seek bar runs from {@link Config#MIN_DISPLAY_REFRESH_RATE}
     * to {@link Config#MAX_DISPLAY_REFRESH_RATE} Hz, so progress p means p + min Hz.
     */
    private LinearLayout createRefreshRateSlider(int titleRes, final boolean idle) {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);

        final int min = Config.MIN_DISPLAY_REFRESH_RATE;
        final int max = Math.max(min + 1, Config.MAX_DISPLAY_REFRESH_RATE);
        final int current = getCurrentSDLRefreshRate(idle);

        final TextView value = new TextView(this);
        value.setText(getString(titleRes) + ": " + current + " Hz");
        value.setPadding(10, 10, 10, 10);
        value.setLayoutParams(params);

        SeekBar seek = new SeekBar(this);
        seek.setMax(max - min);
        seek.setProgress(current - min);
        seek.setLayoutParams(params);
        seek.setOnSeekBarChangeListener(new OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                value.setText(getString(titleRes) + ": " + (progress + min) + " Hz");
            }

            public void onStartTrackingTouch(SeekBar arg0) {
            }

            public void onStopTrackingTouch(SeekBar arg0) {
                int hz = arg0.getProgress() + min;
                notifyAction(MachineAction.SET_SDL_REFRESH_RATE, new Object[] {hz, idle});
            }
        });

        block.addView(value);
        block.addView(seek);
        return block;
    }

    /** Refresh rate in Hz for the busy/idle state, clamped to the supported range. */
    public int getCurrentSDLRefreshRate(boolean idle) {
        int hz = MachineController.getInstance().getSdlRefreshRate(idle);
        if (hz < Config.MIN_DISPLAY_REFRESH_RATE || hz > Config.MAX_DISPLAY_REFRESH_RATE) {
            // Native returned 0/-1: the VM is not running yet, or the symbol is
            // missing. Show the documented default instead of a nonsense number.
            hz = idle ? Config.DEFAULT_IDLE_REFRESH_RATE : Config.DEFAULT_DISPLAY_REFRESH_RATE;
        }
        return hz;
    }

    //    private static Thread limboSDLThread = null;

    /**
     * Limbo has no SDL_main entry point: the VM is started by runSDLMain() below
     * through the limbo JNI library. The upstream list ends with "main"
     * (libmain.so), a library this project does not build, so loading it made
     * SDLActivity set mBrokenLibraries and pop the "SDL Error" dialog on every
     * VM start. Load what Limbo actually ships instead.
     */
    @Override
    protected String[] getLibraries() {
        return new String[]{"SDL2", "limbo"};
    }

    @Override
    protected synchronized void runSDLMain() {
        notifyAction(MachineAction.START_VM, null);
        //XXX: we hold the thread because SDLActivity will exit
        while (!quit) {
            try {
                wait();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        Log.d(TAG, "SDLThread exited");
    }

    /**
     * Notifies when the machine resolution changes. This is called from SDL compat extensions
     * see folder jni/compat/sdl-extensions
     *
     * @param width  Width
     * @param height Height
     */
    public void resolutionChanged(int width, int height) {
        if (mSurface == null || LimboSDLActivity.isResizing) {
            return;
        }
        if (ldspBackend) {
            // QEMU owns the Surface in this mode and scales the guest itself;
            // asking the (unused) SDL surface to relayout only causes a
            // fullscreen re-request in the middle of a resolution change.
            return;
        }
        Log.d(TAG, "VM resolution changed to " + width + "x" + height);
        ((LimboSDLSurface) mSurface).refreshSurfaceView();
    }

    protected void setupAudio() {
        notifyAction(MachineAction.ENABLE_AAUDIO, LimboSettingsManager.getEnableAaudio(this)?1:0);
        if (am == null) {
            am = (AudioManager) mSingleton.getSystemService(Context.AUDIO_SERVICE);
            maxVolume = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        }
    }

    public void setVolume(int volume) {
        if (am != null)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0);
    }

    protected int getCurrentVolume() {
        int volumeTmp = 0;
        if (am != null)
            volumeTmp = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        return volumeTmp;
    }

    //XXX: We want to suspend only when app is calling onPause()
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        // The system (or a dialog, the keyboard, ...) resets the system UI flags
        // when we lose focus, so put the window back to fullscreen.
        if (hasFocus) {
            applyWindowFullscreen();
        }
    }

    public void sendRightClick() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                // we use a finger tool type to add the delay
                sendMouseEvent(Config.SDL_MOUSE_RIGHT, MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_FINGER, 0, 0);
                sendMouseEvent(Config.SDL_MOUSE_RIGHT, MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_FINGER, 0, 0);
            }
        });
        t.start();
    }


    public void sendMiddleClick() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                // we use a finger tool type to add the delay
                sendMouseEvent(Config.SDL_MOUSE_MIDDLE, MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_FINGER, 0, 0);
                sendMouseEvent(Config.SDL_MOUSE_MIDDLE, MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_FINGER, 0, 0);
            }
        });
        t.start();
    }

    public boolean onKeyLongPress(int keyCode, KeyEvent event) {
        return false;
    }

    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (!processKey(keyCode, event))
            return super.onKeyDown(keyCode, event);
        return true;
    }

    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (!processKey(keyCode, event))
            return super.onKeyUp(keyCode, event);
        return true;
    }

    public boolean processKey(int keyCode, KeyEvent event) {
        if ((keyCode == KeyEvent.KEYCODE_BACK) || (keyCode == KeyEvent.KEYCODE_FORWARD)) {
            // dismiss android back and forward keys
            return true;
        } else if (event.getKeyCode() == KeyEvent.KEYCODE_MENU) {
            return false;
        } else if (event.getAction() == KeyEvent.ACTION_DOWN) {
            sendKey(event, keyCode, event.getAction(), true);
            return true;
        } else if (event.getAction() == KeyEvent.ACTION_UP) {
            sendKey(event, keyCode, event.getAction(), false);
            return true;
        } else {
            return false;
        }
    }

    private synchronized void sendKey(final KeyEvent event, final int keyCode, final int action,
                                      final boolean down) {
        if (!handleMissingKeys(keyCode, action)) {
            sendKeyEvent(event, keyCode, down);
        }
    }

    // Handles key codes missing in sdl2-keymap.h
    // This function will create them with a Shift Modifier
    private boolean handleMissingKeys(int keyCode, int action) {

        int newKeyCode;
        switch (keyCode) {
            case 77:
                newKeyCode = 9;
                break;
            case 81:
                newKeyCode = 70;
                break;
            case 17:
                newKeyCode = 15;
                break;
            case 18:
                newKeyCode = 10;
                break;
            default:
                return false;
        }
        if (action == KeyEvent.ACTION_DOWN) {
            sendKeyEvent(null, 59, true);
            sendKeyEvent(null, newKeyCode, true);
        } else {
            sendKeyEvent(null, 59, false);
            sendKeyEvent(null, newKeyCode, false);
        }
        return true;
    }

    private void delay(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            e.printStackTrace();
        }
    }

    /**
     * We treat as relative mode only events with TOOL_TYPE_FINGER as long as the user has not
     * selected to emulate a touch screen.
     *
     * @param toolType Event Tool type
     * @return True if the device will be expected as relative mode by the emulator
     */
    public boolean isRelativeMode(int toolType) {
        return toolType == MotionEvent.TOOL_TYPE_FINGER
                && LimboSDLActivity.mouseMode != LimboSDLActivity.MouseMode.TOUCHSCREEN;
    }


    protected void sendMouseEvent(int button, int action, int toolType, float x, float y) {
        //HACK: we generate an artificial delay since the qemu main event loop
        // is probably not able to process them if the timestamps are too close together?
        sendMouseEvent(button, action, toolType, x, y, action == MotionEvent.ACTION_UP ? Config.mouseButtonDelay : 0);
    }

    private void sendMouseEvent(final int button, final int action, final int toolType,
                                final float x, final float y, final long delayMs) {
        if(resettingLayout)
            return;
        mouseEventsExecutor.submit(new Runnable() {
            @Override
            public void run() {
                boolean relative = isRelativeMode(toolType);
                if (mKeyMapManager.processMouseMap(button, action)) {
                    return;
                }
                if (delayMs > 0 && toolType != MotionEvent.TOOL_TYPE_MOUSE)
                    delay(delayMs);
                //XXX: for mouse events we use our jni compatibility extensions instead of the sdl native functions
                // SDLActivity.onSDLNativeMouse(button, action, x, y);
                float nx = x;
                float ny = y;
                LimboSDLSurface.MouseState mouseState = ((LimboSDLSurface) mSurface).mouseState;
                if (mouseState.isDoubleTap()) {
                    nx = mouseState.taps.get(0).x;
                    ny = mouseState.taps.get(0).y;
                }
//                Log.d(TAG, "sendMouseEvent button: " + button + ", action: " + action
//                        + ", relative: " + relative + ", nx = " + nx + ", ny = " + ny
//                        + ", delay = " + delayMs);
                if (VMExecutor.nativeLdspActive()) {
                    // Only the backend that is really running gets the event.
                    VMExecutor.nativeLdspMouse(button, action,
                            relative ? 1 : 0, (int) nx, (int) ny);
                } else {
                    notifyAction(MachineAction.SEND_MOUSE_EVENT, new Object[]{button, action, relative ? 1 : 0, nx, ny});
                }
                if (delayMs > 0 && toolType != MotionEvent.TOOL_TYPE_MOUSE)
                    delay(delayMs);
            }
        });
    }

    protected void sendKeyEvent(KeyEvent event, int keycode, boolean down) {
        //HACK: we generate an artificial delay since the qemu main event loop
        // is probably not able to process them if the timestamps are too close together?
        sendKeyEvent(event, keycode, down, !down ? Config.keyDelay : 0);
    }

    private void sendKeyEvent(final KeyEvent event, final int keycode, final boolean down, final long delayMs) {
        keyEventsExecutor.submit(new Runnable() {
            @Override
            public void run() {
                if (mKeyMapManager != null && mKeyMapManager.processKeyMap(event)) {
                    return;
                }
                if (delayMs > 0)
                    delay(delayMs);
//                Log.d(TAG, "sendKeyEvent: " + ", keycode = " + keycode + ", down = " + down
//                + ", delay = " + delayMs);
                if (VMExecutor.nativeLdspActive()) {
                    VMExecutor.nativeLdspKey(keycode, down ? 1 : 0);
                } else if (down)
                    SDLActivity.onNativeKeyDown(keycode);
                else {
                    SDLActivity.onNativeKeyUp(keycode);
                }
            }
        });
    }

    @Override
    public void onMachineStatusChanged(Machine machine, MachineController.MachineStatus status, Object o) {
        // The legacy SaveFailed/SaveCompleted callbacks from the retired fd:
        // save chain are no longer emitted. Saving is handled by VmStateManager.
    }

    public void notifyFieldChange(MachineProperty property, Object value) {
        if (viewListener != null)
            viewListener.onFieldChange(property, value);
    }

    public void notifyAction(MachineAction action, Object value) {
        if (viewListener != null)
            viewListener.onAction(action, value);
    }

    @Override
    public void onEvent(Machine machine, MachineController.Event event, Object o) {
        switch (event) {
            case MachineResolutionChanged:
                Object[] params = (Object[]) o;
                resolutionChanged((int) params[0], (int) params[1]);
                break;
            case MachineContinued:
                machineRunning = true;
                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        invalidateOptionsMenu();
                        ((LimboSDLSurface) mSurface).refreshSurfaceView();
                        }
                }, 1000);
                break;
        }
    }

    public synchronized void setFullscreen() {
        if(!machineRunning) {
            Log.w(TAG, "Machine not running not reset layout");
            return;
        }
        resettingLayout = true;
        try {
            Log.d(TAG, "Requesting fullscreen");
            viewListener.onAction(MachineAction.FULLSCREEN, null);
        } catch (Exception ex) {
            ex.printStackTrace();
        }
        resettingLayout = false;
    }

    public enum MouseMode {
        Trackpad, TOUCHSCREEN
    }

}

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

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.StrictMode;
import android.text.InputType;
import android.util.Log;
import android.view.Display;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.View.OnClickListener;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.AdapterView.OnItemSelectedListener;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.CompoundButton.OnCheckedChangeListener;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.limbo.emu.lib.R;
import com.max2idea.android.limbo.dialog.DialogUtils;
import com.max2idea.android.limbo.files.FileInstaller;
import com.max2idea.android.limbo.files.FileUtils;
import com.max2idea.android.limbo.help.Help;
import com.max2idea.android.limbo.install.Installer;
import com.max2idea.android.limbo.keyboard.KeyboardUtils;
import com.max2idea.android.limbo.links.LinksManager;
import com.max2idea.android.limbo.log.Logger;
import com.max2idea.android.limbo.machine.ArchDefinitions;
import com.max2idea.android.limbo.machine.BIOSImporter;
import com.max2idea.android.limbo.machine.Machine;
import com.max2idea.android.limbo.machine.Machine.FileType;
import com.max2idea.android.limbo.machine.MachineAction;
import com.max2idea.android.limbo.machine.MachineController;
import com.max2idea.android.limbo.machine.MachineController.MachineStatus;
import com.max2idea.android.limbo.machine.MachineExporter;
import com.max2idea.android.limbo.machine.MachineFilePaths;
import com.max2idea.android.limbo.machine.MachineImporter;
import com.max2idea.android.limbo.machine.MachineInterface;
import com.max2idea.android.limbo.machine.MachineProperty;
import com.max2idea.android.limbo.machine.VgaMemory;
import com.max2idea.android.limbo.machine.VmvgaOptions;
import com.max2idea.android.limbo.jni.VMExecutor;
import com.max2idea.android.limbo.network.NetworkUtils;
import com.max2idea.android.limbo.toast.ToastUtils;
import com.max2idea.android.limbo.ui.Motion;
import com.max2idea.android.limbo.ui.SpinnerAdapter;
import com.max2idea.android.limbo.updates.UpdateChecker;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Hashtable;
import java.util.Observable;
import java.util.Observer;

public class LimboActivity extends AppCompatActivity
        implements MachineController.OnMachineStatusChangeListener,
        MachineController.OnEventListener, Observer {

    private static final String TAG = "LimboActivity";
    /** 底部导航当前页，只用于 onSaveInstanceState/onCreate 之间传递。 */
    private static final String STATE_PAGE = "limbo:page";

    private static final int HELP = 0;
    private static final int QUIT = 1;
    private static final int INSTALL = 2;
    private static final int DELETE = 3;
    private static final int EXPORT = 4;
    private static final int IMPORT = 5;
    private static final int CHANGELOG = 6;
    private static final int LICENSE = 7;
    private static final int VIEWLOG = 8;
    private static final int CREATE = 9;
    private static final int DISCARD_VM_STATE = 11;
    private static final int SETTINGS = 13;
    private static final int TOOLS = 14;
    private static final int IMPORT_BIOS_FILE = 15;
    private static final int QEMU_VERSION_MENU = 16;
    private static final int SHOW_CPU_FREQ = 17;

    // disk mapping
    private static final Hashtable<FileType, DiskInfo> diskMapping = new Hashtable<>();

    private static boolean libLoaded;
    public View parent;
    private boolean machineLoaded;
    private FileType browseFileType = null;

    //Widgets
    private ImageView mStatus;
    // 上一次的电源图标：只有图标真的换了才弹一下，Running→Paused 这种只换字
    private int mLastStatusIcon = 0;
    private EditText mDNS;
    private EditText mHOSTFWD;
    private EditText mAppend;
    private EditText mExtraParams;
    private TextView mStatusText;
    private Spinner mMachine;
    private Spinner mCPU;
    private Spinner mMachineType;
    private Spinner mCPUNum;
    private Spinner mKernel;
    private Spinner mInitrd;
    // HDD
    private ImageView mHDAOptions;
    private Spinner mHDA;
    private ImageView mHDBOptions;
    private Spinner mHDB;
    private ImageView mHDCOptions;
    private Spinner mHDC;
    private ImageView mHDDOptions;
    private Spinner mHDD;
    private Spinner mSharedFolder;

    //removable
    private Spinner mCD;
    private Spinner mCD2;
    private Spinner mFDA;
    private Spinner mFDB;
    private Spinner mSD;
    private CheckBox mCDenable;
    private CheckBox mCD2enable;
    private CheckBox mFDAenable;
    private CheckBox mFDBenable;
    private CheckBox mSDenable;
    private ImageView mCDOptions;
    private ImageView mCD2Options;

    // misc
    private Spinner mRamSize;
    private Spinner mBootDevices;
    private Spinner mBios;
    private Spinner mNetworkCard;
    private Spinner mNetConfig;
    private Spinner mVGAConfig;
    private Spinner mVgaMem;
    private View mVgaMemRow;
    private Spinner mSoundCard;
    private CheckBox mMicrophone;
    private Spinner mUI;
    private CheckBox mDisableACPI;
    private CheckBox mDisableHPET;
    private CheckBox mEnableMTTCG;
    private CheckBox mEnableHenge;
    private LinearLayout mHengeLayout;
    private CheckBox mEnableKvm;
    private LinearLayout mKvmLayout;
    private Spinner mVmvgaVgpu;
    private View mVmvgaVgpuRow;
    private CheckBox mVmvgaSoft;
    private View mVmvgaSoftRow;
    private Spinner mUsbController;
    private Spinner mKeyboard;
    private Spinner mKeyboardDevice;
    private Spinner mMouse;

    // buttons
    private ImageButton mStart;
    private ImageButton mPause;
    private ImageButton mStop;
    private ImageButton mRestart;

    //sections
    private LinearLayout mCPUSectionDetails;
    private LinearLayout mStorageSectionDetails;
    private LinearLayout mUserInterfaceSectionDetails;
    private LinearLayout mAdvancedSectionDetails;
    private LinearLayout mBootSectionDetails;
    private LinearLayout mGraphicsSectionDetails;
    private LinearLayout mRemovableStorageSectionDetails;
    private LinearLayout mNetworkSectionDetails;
    private LinearLayout mAudioSectionDetails;

    //summary
    private TextView mUISectionSummary;
    private TextView mCPUSectionSummary;
    private TextView mStorageSectionSummary;
    private TextView mRemovableStorageSectionSummary;
    private TextView mGraphicsSectionSummary;
    private TextView mAudioSectionSummary;
    private TextView mNetworkSectionSummary;
    private TextView mBootSectionSummary;
    private TextView mAdvancedSectionSummary;

    //layouts
    private NestedScrollView mScrollView;
    private BottomNavigationView mBottomNav;
    private int mPendingPage = R.id.nav_vm;
    private boolean firstMTTCGCheck;
    private ViewListener viewListener;

    public void changeStatus(final MachineStatus status_changed) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (MachineController.getInstance().isRunning() || status_changed == MachineStatus.Running) {
                    setStatusIcon(R.drawable.on);
                    if (mUI.getSelectedItemPosition() == 0) {
                        // VNC
                        setStatusText(R.string.Running);
                        //XXX: we block the user from changing the drives
                        // from this activitybecause sdl is suspended and the thread will block
                        // so they have to change it from within the SDL Activity
                        enableRemovableDiskValues(true);
                    } else {
                        // SDL is always suspend in the background
                        setStatusText(R.string.Suspended);
                        enableRemovableDiskValues(false);
                    }
                    unlockRemovableDevices(false);
                    enableNonRemovableDeviceOptions(false);
                    mMachine.setEnabled(false);
                } else if (status_changed == MachineStatus.Ready || status_changed == MachineStatus.Stopped) {
                    setStatusIcon(R.drawable.off);
                    setStatusText(R.string.Stopped);
                    unlockRemovableDevices(true);
                    enableRemovableDiskValues(true);
                    enableNonRemovableDeviceOptions(true);
                } else if (status_changed == MachineStatus.Saving) {
                    setStatusIcon(R.drawable.on);
                    setStatusText(R.string.savingState);
                    unlockRemovableDevices(false);
                    enableRemovableDiskValues(false);
                    enableNonRemovableDeviceOptions(false);
                } else if (status_changed == MachineStatus.Paused) {
                    setStatusIcon(R.drawable.on);
                    setStatusText(R.string.paused);
                    unlockRemovableDevices(false);
                    enableRemovableDiskValues(false);
                    enableNonRemovableDeviceOptions(false);
                }
            }
        });
    }

    /**
     * 电源图标只在真的换了图时弹一下。虚拟机内部 Running→Paused 只换文字，
     * 图标一直是 on，这时候再弹就成了噪音。
     */
    private void setStatusIcon(int resId) {
        if (mLastStatusIcon == resId) {
            return;
        }
        mLastStatusIcon = resId;
        mStatus.setImageResource(resId);
        Motion.pulse(mStatus);
    }

    private void setStatusText(int resId) {
        Motion.swapText(mStatusText, getString(resId));
    }

    private void onTap() {
        String userid = LimboApplication.getUserId(this);
        if (!(new File("/dev/net/tun")).exists()) {
            LimboActivityCommon.tapNotSupported(this, userid);
            return;
        }
        LimboActivityCommon.promptTap(this, userid);
    }

    public void setUserPressed(boolean pressed) {
        if (pressed) {
            setupMiscOptions();
            setupNonRemovableDiskListeners();
            enableRemovableDiskListeners();
        } else {
            disableListeners();
            disableRemovableDiskListeners();
        }
    }

    private void disableRemovableDiskListeners() {
        disableRemovableDiskListener(mCDenable, mCD);
        disableRemovableDiskListener(mCD2enable, mCD2);
        disableRemovableDiskListener(mFDAenable, mFDA);
        disableRemovableDiskListener(mFDBenable, mFDB);
        disableRemovableDiskListener(mSDenable, mSD);
    }

    private void disableRemovableDiskListener(CheckBox enableDrive, Spinner spinner) {
        enableDrive.setOnCheckedChangeListener(null);
        spinner.setOnItemSelectedListener(null);
    }

    private void enableRemovableDiskListeners() {
        enableRemovableDiskListener(mCD, mCDenable, mCDOptions, MachineProperty.CDROM, FileType.CDROM);
        enableRemovableDiskListener(mCD2, mCD2enable, mCD2Options, MachineProperty.CDROM2, FileType.CDROM2);
        enableRemovableDiskListener(mFDA, mFDAenable, null, MachineProperty.FDA, FileType.FDA);
        enableRemovableDiskListener(mFDB, mFDBenable, null, MachineProperty.FDB, FileType.FDB);
        enableRemovableDiskListener(mSD, mSDenable, null, MachineProperty.SD, FileType.SD);
    }

    private void enableRemovableDiskListener(final Spinner spinner, final CheckBox driveEnable,
                                             final ImageView driveOptions,
                                             final MachineProperty driveName,
                                             final FileType fileType) {
        spinner.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;
                String value = (String) ((ArrayAdapter<?>) spinner.getAdapter()).getItem(position);
                if (position == 1 && driveEnable.isChecked()) {
                    browseFileType = fileType;
                    LimboFileManager.browse(LimboActivity.this, browseFileType, Config.OPEN_IMAGE_FILE_REQUEST_CODE);
                    spinner.setSelection(0);
                } else {
                    notifyFieldChange(MachineProperty.REMOVABLE_DRIVE, new Object[]{driveName, value});
                }
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });
        driveEnable.setOnCheckedChangeListener(
                new OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton viewButton, boolean isChecked) {
                        spinner.setEnabled(isChecked);
                        notifyFieldChange(MachineProperty.DRIVE_ENABLED, new Object[]{driveName, isChecked});
                        triggerUpdateSpinner(spinner);
                    }

                }
        );
        if(driveOptions!=null) {
            driveOptions.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    if(driveEnable.isChecked())
                        promptDriveInterface(driveName);
                }
            });
        }
    }


    private void setupMiscOptions() {

        mCPU.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;
                String cpu = (String) ((ArrayAdapter<?>) mCPU.getAdapter()).getItem(position);
                notifyFieldChange(MachineProperty.CPU, cpu);
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });

        mMachineType.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;
                String machineType = (String) ((ArrayAdapter<?>) mMachineType.getAdapter()).getItem(position);
                notifyFieldChange(MachineProperty.MACHINETYPE, machineType);
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });

        mUI.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;
                String ui = (String) ((ArrayAdapter<?>) mUI.getAdapter()).getItem(position);
                notifyFieldChange(MachineProperty.UI, ui);
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });

        mCPUNum.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;
                final String cpuNum = (String) ((ArrayAdapter<?>) mCPUNum.getAdapter()).getItem(position);
                if (position > 0 && getMachine().getEnableMTTCG() != 1 && !Config.isKvmUsable() && !firstMTTCGCheck) {
                    firstMTTCGCheck = true;
                    promptMultiCPU(cpuNum);
                } else {
                    notifyFieldChange(MachineProperty.CPUNUM, cpuNum);
                }
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });

        mRamSize.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;
                String ram = (String) ((ArrayAdapter<?>) mRamSize.getAdapter()).getItem(position);
                notifyFieldChange(MachineProperty.MEMORY, ram);
            }

            public void onNothingSelected(AdapterView<?> parentView) {

            }
        });

        mKernel.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;
                String kernel = (String) ((ArrayAdapter<?>) mKernel.getAdapter()).getItem(position);
                if (position == 0) {
                    notifyFieldChange(MachineProperty.KERNEL, null);
                } else if (position == 1) {
                    browseFileType = FileType.KERNEL;
                    LimboFileManager.browse(LimboActivity.this, browseFileType, Config.OPEN_IMAGE_FILE_REQUEST_CODE);
                    mKernel.setSelection(0);
                } else if (position > 1) {
                    notifyFieldChange(MachineProperty.KERNEL, kernel);
                }
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });

        mInitrd.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;
                String initrd = (String) ((ArrayAdapter<?>) mInitrd.getAdapter()).getItem(position);
                if (position == 0) {
                    notifyFieldChange(MachineProperty.INITRD, initrd);
                } else if (position == 1) {
                    browseFileType = FileType.INITRD;
                    LimboFileManager.browse(LimboActivity.this, browseFileType, Config.OPEN_IMAGE_FILE_REQUEST_CODE);
                    mInitrd.setSelection(0);
                } else if (position > 1) {
                    notifyFieldChange(MachineProperty.INITRD, initrd);
                }
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });

        mBootDevices.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;

                String bootDev = (String) ((ArrayAdapter<?>) mBootDevices.getAdapter()).getItem(position);
                notifyFieldChange(MachineProperty.BOOT_CONFIG, bootDev);
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });

        mBios.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;

                String bios = (String) ((ArrayAdapter<?>) mBios.getAdapter()).getItem(position);
                notifyFieldChange(MachineProperty.BIOS, bios);
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });

        mNetConfig.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;

                String netcfg = (String) ((ArrayAdapter<?>) mNetConfig.getAdapter()).getItem(position);
                notifyFieldChange(MachineProperty.NETCONFIG, netcfg);
                if (position > 0 && getMachine().getPaused() == 0
                        && MachineController.getInstance().getCurrStatus() != MachineStatus.Running) {
                    mNetworkCard.setEnabled(true);
                    mDNS.setEnabled(true);
                    mHOSTFWD.setEnabled(true);
                } else {
                    mNetworkCard.setEnabled(false);
                    mDNS.setEnabled(false);
                    mHOSTFWD.setEnabled(false);
                }

                if (netcfg.equals("TAP")) {
                    onTap();
                } else if (netcfg.equals("User")) {
                    LimboActivityCommon.onNetworkUser(LimboActivity.this);
                }
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });

        mNetworkCard.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;
                if (position < 0 || position >= mNetworkCard.getCount()) {
                    mNetworkCard.setSelection(0);
                    return;
                }
                String niccfg = (String) ((ArrayAdapter<?>) mNetworkCard.getAdapter()).getItem(position);
                notifyFieldChange(MachineProperty.NICCONFIG, niccfg);
            }

            public void onNothingSelected(final AdapterView<?> parentView) {
            }
        });

        mVGAConfig.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;
                String label = (String) ((ArrayAdapter<?>) mVGAConfig.getAdapter()).getItem(position);
                // The list shows names like "ATI Rage 128 Pro"; the database
                // keeps the value QEMU understands.
                String vgacfg;
                if ("VMware SVGA 3D".equals(label)
                        && VmvgaOptions.isVmvga(getMachine().getVga())) {
                    // Keep the Direct3D level the user already picked; the
                    // list entry itself only means "3D on".
                    vgacfg = VmvgaOptions.set3d(getMachine().getVga(), true);
                } else {
                    vgacfg = ArchDefinitions.vgaValueOfDisplay(label);
                }
                notifyFieldChange(MachineProperty.VGA, vgacfg);
                // Each adapter accepts a different set of sizes, and Machine
                // drops a size the new adapter cannot take, so rebuild the row
                // from the state it settled on.
                setupVgaMemory(vgacfg, getMachine().getVgaMemory());
                setupVmvgaRows(vgacfg);
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });

        mSoundCard.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;
                String sndcfg = (String) ((ArrayAdapter<?>) mSoundCard.getAdapter()).getItem(position);
                notifyFieldChange(MachineProperty.SOUNDCARD, sndcfg);
                // Without a card there is nothing to record from.
                mMicrophone.setEnabled(hasSoundCard() && mSoundCard.isEnabled());
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });

        mMicrophone.setOnCheckedChangeListener(new OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton viewButton, boolean isChecked) {
                if (getMachine() == null)
                    return;
                if (isChecked && needsRecordAudioPermission()) {
                    /* Opting in here is the only place that asks for the
                     * permission. Starting a VM never prompts any more, so a VM
                     * without a microphone simply carries on. */
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},
                            REQUEST_RECORD_AUDIO);
                    return;
                }
                notifyFieldChange(MachineProperty.MICROPHONE, isChecked);
            }
        });

        mDisableACPI.setOnCheckedChangeListener(new OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton viewButton, boolean isChecked) {
                if (getMachine() == null)
                    return;
                notifyFieldChange(MachineProperty.DISABLE_ACPI, isChecked);
            }
        });

        mDisableHPET.setOnCheckedChangeListener(new OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton viewButton, boolean isChecked) {
                if (getMachine() == null)
                    return;
                notifyFieldChange(MachineProperty.DISABLE_HPET, isChecked);
            }
        });

        mDNS.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View view, boolean hasFocus) {
                if (getMachine() == null)
                    return;
                if (!hasFocus) {
                    setDNSServer(mDNS.getText().toString());
                    LimboSettingsManager.setDNSServer(LimboActivity.this, mDNS.getText().toString());
                }
            }
        });

        mHOSTFWD.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View view, boolean hasFocus) {
                if (getMachine() == null)
                    return;
                if (!hasFocus) {
                    notifyFieldChange(MachineProperty.HOSTFWD, mHOSTFWD.getText().toString());
                }
            }
        });

        mAppend.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View view, boolean hasFocus) {
                if (getMachine() == null)
                    return;
                if (!hasFocus) {
                    notifyFieldChange(MachineProperty.APPEND, mAppend.getText().toString());
                }
            }
        });

        mExtraParams.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View view, boolean hasFocus) {
                if (getMachine() == null)
                    return;
                if (!hasFocus) {
                    notifyFieldChange(MachineProperty.EXTRA_PARAMS, mExtraParams.getText().toString());
                }
            }
        });

        OnClickListener resetClickListener = new OnClickListener() {
            @Override
            public void onClick(View view) {
                view.setFocusableInTouchMode(true);
                view.setFocusable(true);
            }
        };

        mDNS.setOnClickListener(resetClickListener);
        mAppend.setOnClickListener(resetClickListener);
        mHOSTFWD.setOnClickListener(resetClickListener);
        mExtraParams.setOnClickListener(resetClickListener);
        mEnableKvm.setOnCheckedChangeListener(new OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton viewButton, boolean isChecked) {
                if (getMachine() == null)
                    return;
                notifyFieldChange(MachineProperty.ENABLE_KVM, isChecked);
                // KVM and Henge both own the vCPU threads. The executor lets
                // KVM win while this switch is on, so tell the user instead of
                // leaving a Henge tick that silently does nothing.
                if (isChecked && mEnableHenge != null && mEnableHenge.isChecked()) {
                    ToastUtils.toastLong(LimboActivity.this,
                            getString(R.string.kvmOverridesHenge));
                }
            }
        });
        mEnableMTTCG.setOnCheckedChangeListener(new OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton viewButton, boolean isChecked) {
                if (getMachine() == null)
                    return;
                if (isChecked) {
                    promptEnableMTTCG();
                } else {
                    notifyFieldChange(MachineProperty.ENABLE_MTTCG, isChecked);
                }
            }
        });

        // Henge brings its own vCPU threads and its own GIC, so it replaces
        // TCG entirely. The two switches are kept mutually exclusive here; the
        // executor also treats Henge as the higher priority as a backstop.
        mEnableHenge.setOnCheckedChangeListener(new OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton viewButton, boolean isChecked) {
                if (getMachine() == null)
                    return;
                if (isChecked) {
                    promptEnableHenge();
                } else {
                    notifyFieldChange(MachineProperty.ENABLE_HENGE, isChecked);
                }
            }
        });

        mKeyboard.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;
                String keyboardCfg = (String) ((ArrayAdapter<?>) mKeyboard.getAdapter()).getItem(position);
                notifyFieldChange(MachineProperty.KEYBOARD, keyboardCfg);
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });

        mMouse.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                String mouseCfg = (String) ((ArrayAdapter<?>) mMouse.getAdapter()).getItem(position);
                notifyFieldChange(MachineProperty.MOUSE, mouseCfg);
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });

        mKeyboardDevice.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;
                String device = (String) ((ArrayAdapter<?>) mKeyboardDevice.getAdapter()).getItem(position);
                notifyFieldChange(MachineProperty.KEYBOARD_DEVICE, device);
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });

        mUsbController.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;
                String controller = (String) ((ArrayAdapter<?>) mUsbController.getAdapter()).getItem(position);
                // "Default" is just a friendlier name for the stored value
                // "none": no -device, the machine type keeps its own controller.
                if ("Default".equals(controller))
                    controller = "none";
                notifyFieldChange(MachineProperty.USB_CONTROLLER, controller);
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });
    }

    private void setCPUOptions() {
        if (MachineController.getInstance().getCurrStatus() != MachineStatus.Running &&
                (LimboApplication.arch == Config.Arch.x86 || LimboApplication.arch == Config.Arch.x86_64)) {
            mDisableACPI.setEnabled(true);
            mDisableHPET.setEnabled(true);
        } else {
            mDisableACPI.setEnabled(false);
            mDisableHPET.setEnabled(false);
        }
    }

    private void setArchOptions() {
        if (!machineLoaded) {
            populateMachineType(getMachine().getMachineType());
            populateCPUs(getMachine().getCpu());
            populateNetDevices(getMachine().getNetworkCard());
        }
    }

    private void promptEnableMTTCG() {
        DialogInterface.OnClickListener okListener = new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface dialog, int which) {
                // MTTCG and Henge are two different vCPU-thread providers:
                // keep exactly one of them on.
                if (mEnableHenge.isChecked())
                    mEnableHenge.setChecked(false);
                notifyFieldChange(MachineProperty.ENABLE_MTTCG, true);
            }
        };
        DialogInterface.OnClickListener cancelListener =
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        notifyFieldChange(MachineProperty.ENABLE_MTTCG, false);
                        mEnableMTTCG.setChecked(false);
                    }
                };
        DialogInterface.OnClickListener helpListener =
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        mEnableMTTCG.setChecked(false);
                        notifyFieldChange(MachineProperty.ENABLE_MTTCG, false);
                        LimboActivityCommon.goToURL(LimboActivity.this, Config.faqLink);
                    }
                };
        DialogUtils.UIAlert(LimboActivity.this, getString(R.string.enableMTTCG),
                getString(R.string.enableMTTCGWarning),
                16, false, getString(android.R.string.ok), okListener,
                getString(android.R.string.cancel)
                , cancelListener, getString(R.string.mttcgHelp), helpListener);
    }

    private void promptEnableHenge() {
        DialogInterface.OnClickListener okListener = new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface dialog, int which) {
                // Henge owns a GICv3 and models EL0/EL1 only: it can drive
                // virt and nothing else. Say so instead of starting a VM that
                // QEMU would abort on.
                String machineType = getMachine().getMachineType();
                if (machineType != null && !machineType.equals("Default")
                        && !machineType.startsWith("virt")) {
                    ToastUtils.toastLong(LimboActivity.this, getString(R.string.hengeNeedsVirt));
                    mEnableHenge.setChecked(false);
                    return;
                }
                // Henge is a replacement for TCG, not an addition to it.
                if (mEnableMTTCG.isChecked())
                    mEnableMTTCG.setChecked(false);
                notifyFieldChange(MachineProperty.ENABLE_HENGE, true);
            }
        };
        DialogInterface.OnClickListener cancelListener =
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        notifyFieldChange(MachineProperty.ENABLE_HENGE, false);
                        mEnableHenge.setChecked(false);
                    }
                };
        DialogInterface.OnClickListener helpListener =
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        mEnableHenge.setChecked(false);
                        notifyFieldChange(MachineProperty.ENABLE_HENGE, false);
                        LimboActivityCommon.goToURL(LimboActivity.this, Config.faqLink);
                    }
                };
        DialogUtils.UIAlert(LimboActivity.this, getString(R.string.enableHenge),
                getString(R.string.enableHengeWarning),
                16, false, getString(android.R.string.ok), okListener,
                getString(android.R.string.cancel)
                , cancelListener, getString(R.string.hengeHelp), helpListener);
    }

    private void promptMultiCPU(final String cpuNum) {
        DialogInterface.OnClickListener okListener = new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface dialog, int which) {
                notifyFieldChange(MachineProperty.CPUNUM, cpuNum);
            }
        };
        DialogInterface.OnClickListener cancelListener =
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        mCPUNum.setSelection(0);
                    }
                };
        DialogInterface.OnClickListener helpListener =
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        mCPUNum.setSelection(0);
                        LimboActivityCommon.goToURL(LimboActivity.this, Config.faqLink);
                    }
                };
        DialogUtils.UIAlert(LimboActivity.this, getString(R.string.multipleVCPU),
                getString(R.string.multipleVCPUWarning)
                        + " " + getString(R.string.DoYouWantToContinue),
                16, false, getString(android.R.string.ok), okListener,
                getString(android.R.string.cancel), cancelListener, getString(R.string.vCPUHelp), helpListener);
    }

    private void setupNonRemovableDiskListeners() {
        setupNonRemovableDiskListener(mHDA, mHDAOptions, MachineProperty.HDA, FileType.HDA);
        setupNonRemovableDiskListener(mHDB, mHDBOptions, MachineProperty.HDB, FileType.HDB);
        setupNonRemovableDiskListener(mHDC, mHDCOptions, MachineProperty.HDC, FileType.HDC);
        setupNonRemovableDiskListener(mHDD, mHDDOptions, MachineProperty.HDD, FileType.HDD);
        setupSharedFolderDisk();
    }

    private void setupNonRemovableDiskListener(final Spinner diskSpinner, final ImageView diskImage,
                                               final MachineProperty machineDriveName,
                                               final FileType diskFileType) {
        diskSpinner.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null)
                    return;

                String hdName = (String) ((ArrayAdapter<?>) diskSpinner.getAdapter()).getItem(position);
                if (position == 1) {
                    promptImageName(LimboActivity.this, diskFileType);
                    diskSpinner.setSelection(0);
                } else if (position == 2) {
                    browseFileType = diskFileType;
                    LimboFileManager.browse(LimboActivity.this, browseFileType, Config.OPEN_IMAGE_FILE_REQUEST_CODE);
                    diskSpinner.setSelection(0);
                } else {
                    notifyFieldChange(MachineProperty.NON_REMOVABLE_DRIVE, new Object[]{machineDriveName, hdName});
                }
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });

        diskImage.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                promptDriveInterface(machineDriveName);
            }
        });
    }

    /**
     * Two level picker: the first dialog lists the buses, and SCSI opens a
     * second one with the host adapters QEMU can emulate. Every other bus has
     * exactly one controller, so there is nothing to choose there.
     */
    private void promptDriveInterface(final MachineProperty machineDriveName) {
        if (getMachine() == null)
            return;

        final boolean cdrom = machineDriveName == MachineProperty.CDROM
                || machineDriveName == MachineProperty.CDROM2;
        final MachineInterface.Bus[] buses = MachineInterface.getBuses(cdrom);
        final String current = getMachineInterfaceValue(machineDriveName);
        final String currentBus = MachineInterface.busOf(current);

        String[] labels = new String[buses.length];
        int selected = 0;
        for (int i = 0; i < buses.length; i++) {
            labels[i] = buses[i].label;
            if (MachineInterface.busOf(buses[i].id).equals(currentBus))
                selected = i;
        }

        AlertDialog.Builder mBuilder = new AlertDialog.Builder(this);
        mBuilder.setTitle(machineDriveName + " " + getString(R.string.Interface));
        mBuilder.setSingleChoiceItems(labels, selected, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                dialog.dismiss();
                MachineInterface.Bus bus = buses[which];
                if (MachineInterface.isScsi(bus.id)) {
                    promptScsiController(machineDriveName,
                            MachineInterface.scsiController(current));
                } else {
                    notifyFieldChange(MachineProperty.MEDIA_INTERFACE,
                            new Object[]{machineDriveName, bus.id});
                }
            }
        });
        mBuilder.show();
    }

    private void promptScsiController(final MachineProperty machineDriveName, String current) {
        final MachineInterface.Controller[] controllers = MachineInterface.getScsiControllers();
        String[] items = new String[controllers.length];
        for (int i = 0; i < controllers.length; i++) {
            // A plain single-choice row is one line only, so the note goes on
            // a second line of the same string and a dot marks the current one.
            String mark = controllers[i].device.equals(current) ? "● " : "○ ";
            items[i] = mark + controllers[i].device + "\n" + controllers[i].note;
        }

        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                R.layout.dialog_interface_item, items);
        AlertDialog.Builder mBuilder = new AlertDialog.Builder(this);
        mBuilder.setTitle(getString(R.string.scsi_controller));
        mBuilder.setAdapter(adapter, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                notifyFieldChange(MachineProperty.MEDIA_INTERFACE,
                        new Object[]{machineDriveName,
                                MachineInterface.scsi(controllers[which].device)});
                dialog.dismiss();
            }
        });
        mBuilder.show();
    }

    private String getMachineInterfaceValue(MachineProperty machineDriveName) {
        String value = null;
        switch (machineDriveName) {
            case HDA:
                value = getMachine().getHdaInterface();
                break;
            case HDB:
                value = getMachine().getHdbInterface();
                break;
            case HDC:
                value = getMachine().getHdcInterface();
                break;
            case HDD:
                value = getMachine().getHddInterface();
                break;
            case CDROM:
                value = getMachine().getCDInterface();
                break;
            case CDROM2:
                value = getMachine().getCD2Interface();
                break;
        }
        return value == null || value.isEmpty() ? MachineInterface.IDE : value;
    }

    public void setupSharedFolderDisk() {
        mSharedFolder.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {

                if (getMachine() == null)
                    return;

                String shared_folder = (String) ((ArrayAdapter<?>) mSharedFolder.getAdapter()).getItem(position);
                if (position == 0) {
                    notifyFieldChange(MachineProperty.SHARED_FOLDER, shared_folder);
                } else if (position == 1) {
                    browseFileType = FileType.SHARED_DIR;
                    LimboFileManager.browse(LimboActivity.this, browseFileType, Config.OPEN_SHARED_DIR_REQUEST_CODE);
                    mSharedFolder.setSelection(0);
                } else if (position > 1) {
                    notifyFieldChange(MachineProperty.SHARED_FOLDER, shared_folder);
                }
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });
    }

    protected synchronized void setDNSServer(String string) {

        File resolvConf = new File(LimboApplication.getBasefileDir() + "/etc/resolv.conf");
        FileOutputStream fileStream = null;
        try {
            fileStream = new FileOutputStream(resolvConf);
            String str = "nameserver " + string + "\n\n";
            byte[] data = str.getBytes();
            fileStream.write(data);
        } catch (Exception ex) {
            Log.e(TAG, "Could not write DNS to file: " + ex);
        } finally {
            if (fileStream != null)
                try {
                    fileStream.close();
                } catch (IOException e) {

                    e.printStackTrace();
                }
        }
    }

    private void disableListeners() {
        if (mMachine == null)
            return;
        mUI.setOnItemSelectedListener(null);
        mKeyboard.setOnItemSelectedListener(null);
        mKeyboardDevice.setOnItemSelectedListener(null);
        mMouse.setOnItemSelectedListener(null);
        if (mUsbController != null)
            mUsbController.setOnItemSelectedListener(null);
        mMachineType.setOnItemSelectedListener(null);
        mCPU.setOnItemSelectedListener(null);
        mCPUNum.setOnItemSelectedListener(null);
        mRamSize.setOnItemSelectedListener(null);
        mDisableACPI.setOnCheckedChangeListener(null);
        mDisableHPET.setOnCheckedChangeListener(null);
        mEnableMTTCG.setOnCheckedChangeListener(null);
        mEnableHenge.setOnCheckedChangeListener(null);
        mHDA.setOnItemSelectedListener(null);
        mHDB.setOnItemSelectedListener(null);
        mHDC.setOnItemSelectedListener(null);
        mHDD.setOnItemSelectedListener(null);
        mSharedFolder.setOnItemSelectedListener(null);
        mBootDevices.setOnItemSelectedListener(null);
        mKernel.setOnItemSelectedListener(null);
        mInitrd.setOnItemSelectedListener(null);
        mAppend.setOnFocusChangeListener(null);
        mVGAConfig.setOnItemSelectedListener(null);
        if (mEnableKvm != null)
            mEnableKvm.setOnCheckedChangeListener(null);
        if (mVmvgaVgpu != null)
            mVmvgaVgpu.setOnItemSelectedListener(null);
        mSoundCard.setOnItemSelectedListener(null);
        mMicrophone.setOnCheckedChangeListener(null);
        mNetConfig.setOnItemSelectedListener(null);
        mNetworkCard.setOnItemSelectedListener(null);
        mDNS.setOnFocusChangeListener(null);
        mHOSTFWD.setOnFocusChangeListener(null);
        mExtraParams.setOnFocusChangeListener(null);
    }

    /**
     * Called when the activity is first created.
     */
    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            // 旋转/重建后回到原来那一页，而不是每次都跳回"虚拟机"
            mPendingPage = savedInstanceState.getInt(STATE_PAGE, R.id.nav_vm);
        }
        setupAppEnvironment();
        clearNotifications();
        setupStrictMode();
        setContentView(R.layout.limbo_main);
        setupWidgets();
        setupController();
        setupDiskMapping();
        createListeners();
        populateAttributesUI();
        checkFirstLaunch();
        setupToolbar();
        setupBottomNav();
        setupAboutPage();
        checkUpdate();
        FileUtils.startLogging();
        checkLog();
        checkAndLoadLibs();
        restore();
        setupListeners();
        addGenericOperatingSystems();
        // 首屏入场：12 个卡片按 24ms 的节奏逐条浮入，而不是一次性画出来
        ViewGroup content = findViewById(R.id.scroll_content);
        if (content != null) {
            Motion.staggerIn(content);
        }
    }

    private void setupAppEnvironment() {
        LimboApplication.setupEnv(this);
    }

    private void setupController() {
        setViewListener(LimboApplication.getViewListener());
    }

    public void setViewListener(ViewListener viewListener) {
        this.viewListener = viewListener;
    }

    private void setupListeners() {
        MachineController.getInstance().addOnStatusChangeListener(this);
        MachineController.getInstance().addOnEventListener(this);
    }

    private void restoreUI(final String machine) {
        int position = SpinnerAdapter.getItemPosition(mMachine, machine);
        mMachine.setSelection(position);
    }

    private void restore() {
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                if (MachineController.getInstance().isRunning()) {
                    restoreUI(MachineController.getInstance().getMachineName());
                }
            }
        }, 1000);
    }

    private void checkAndLoadLibs() {
        if (Config.loadNativeLibsEarly)
            if (Config.loadNativeLibsMainThread)
                setupNativeLibs();
            else
                setupNativeLibsAsync();
    }

    private void clearNotifications() {
        NotificationManager notificationManager = (NotificationManager) getApplicationContext().getSystemService(Context.NOTIFICATION_SERVICE);
        notificationManager.cancelAll();
    }

    private void setupDiskMapping() {
        diskMapping.clear();
        addDiskMapping(FileType.HDA, mHDA, null, MachineProperty.HDA);
        addDiskMapping(FileType.HDB, mHDB, null, MachineProperty.HDB);
        addDiskMapping(FileType.HDC, mHDC, null, MachineProperty.HDC);
        addDiskMapping(FileType.HDD, mHDD, null, MachineProperty.HDD);
        addDiskMapping(FileType.SHARED_DIR, mSharedFolder, null, MachineProperty.SHARED_FOLDER);

        addDiskMapping(FileType.CDROM, mCD, mCDenable, MachineProperty.CDROM);
        addDiskMapping(FileType.CDROM2, mCD2, mCD2enable, MachineProperty.CDROM2);
        addDiskMapping(FileType.FDA, mFDA, mFDAenable, MachineProperty.FDA);
        addDiskMapping(FileType.FDB, mFDB, mFDBenable, MachineProperty.FDB);
        addDiskMapping(FileType.SD, mSD, mSDenable, MachineProperty.SD);

        addDiskMapping(FileType.KERNEL, mKernel, null, MachineProperty.KERNEL);
        addDiskMapping(FileType.INITRD, mInitrd, null, MachineProperty.INITRD);
    }

    private void addDiskMapping(FileType fileType, Spinner spinner,
                                CheckBox enableCheckBox, MachineProperty dbColName) {
        spinner.setTag(fileType);

        diskMapping.put(fileType, new DiskInfo(spinner, enableCheckBox, dbColName));
    }

    private void setupNativeLibsAsync() {

        Thread thread = new Thread(new Runnable() {
            public void run() {
                setupNativeLibs();
            }
        });
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();

    }

    private void createListeners() {

        mMachine.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {

                if (position == 0) {
                    enableNonRemovableDeviceOptions(false);
                    enableRemovableDeviceOptions(false);
                    if (!MachineController.getInstance().isRunning())
                        notifyAction(MachineAction.LOAD_VM, null);
                } else if (position == 1) {
                    mMachine.setSelection(0);
                    promptMachineName(LimboActivity.this);
                } else {
                    final String machine = (String) ((ArrayAdapter<?>) mMachine.getAdapter()).getItem(position);
                    setUserPressed(false);
                    machineLoaded = true;
                    notifyAction(MachineAction.LOAD_VM, machine);
                }
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });

        mScrollView.setOnScrollChangeListener(new NestedScrollView.OnScrollChangeListener() {
            @Override
            public void onScrollChange(NestedScrollView v, int scrollX, int scrollY, int oldScrollX, int oldScrollY) {
                savePendingEditText();
            }
        });

        mStart.setOnClickListener(new OnClickListener() {
            public void onClick(View view) {
                /* No permission prompt here on purpose: a microphone is opt-in
                 * through the audio settings row, and asking on every start
                 * interrupted devices that never record anyway. */
                startVMThread();
            }
        });
        mPause.setOnClickListener(new OnClickListener() {
            public void onClick(View view) {
                onPauseButton();
            }
        });
        mStop.setOnClickListener(new OnClickListener() {
            public void onClick(View view) {
                onStopButton(false);
            }
        });
        mRestart.setOnClickListener(new OnClickListener() {
            public void onClick(View view) {
                onRestartButton();
            }
        });
    }

    private boolean hasSoundCard() {
        if (getMachine() == null)
            return false;
        String card = getMachine().getSoundCard();
        return card != null && !card.isEmpty() && !card.equalsIgnoreCase("None");
    }

    private void onPauseButton() {
        // "Save VM" no longer needs to enter the SDL activity: QMP is reachable
        // while the VM is running in the background.
        if (MachineController.getInstance().isRunning())
            LimboActivityCommon.promptSaveVM(this, viewListener);
    }

    private void savePendingEditText() {
        View currentView = getCurrentFocus();
        if (currentView instanceof EditText) {
            currentView.setFocusable(false);
        }
    }

    private void checkFirstLaunch() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                if (LimboSettingsManager.isFirstLaunch(LimboActivity.this)) {
                    onFirstLaunch();
                }
            }
        });
        t.start();
    }

    private void checkLog() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                if (LimboSettingsManager.getExitCode(LimboActivity.this) == Config.EXIT_SUCCESS) {
                    return;
                }
                /* The "unknown" code is set right before QEMU starts and is
                 * only replaced once QEMU has really stopped.  Popping up
                 * "last run failed" while the machine is still alive is a
                 * false alarm - and it fired every single time a guest
                 * shutdown brought the user back to this activity, because
                 * the VM was still tearing down at that point. */
                if (MachineController.getInstance().isRunning()) {
                    return;
                }
                LimboSettingsManager.setExitCode(LimboActivity.this, Config.EXIT_SUCCESS);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        com.max2idea.android.limbo.log.Logger.promptShowLog(LimboActivity.this);
                    }
                });
            }
        });
        t.start();
    }

    //XXX: this needs to be called from the main thread otherwise
    //  qemu crashes when it is started later
    public void setupNativeLibs() {
        // UI-only build: native libraries are not packaged in this APK.
        if (Config.UI_ONLY)
            return;
        if (libLoaded)
            return;
        //Compatibility lib
        System.loadLibrary("compat-limbo");

        //Glib deps
        System.loadLibrary("compat-musl");

        //Glib
        System.loadLibrary("glib-2.0");

        //Pixman for qemu
        System.loadLibrary("pixman-1");

        // SDL library
        if (Config.enable_SDL) {
            if (Build.VERSION.SDK_INT >= 26)
                System.loadLibrary("compat-SDL2-addons");
            System.loadLibrary("SDL2");
        }

        System.loadLibrary("compat-SDL2-ext");

        //Limbo needed for vmexecutor
        System.loadLibrary("limbo");

        // qemu arch specific lib
        loadQEMULib();

        libLoaded = true;
    }

    protected void loadQEMULib() {

    }

    public void setupToolbar() {
        Toolbar tb = findViewById(R.id.toolbar);
        setSupportActionBar(tb);

        final ActionBar ab = getSupportActionBar();
        if (ab != null) {
            // 底部导航接管了"我在哪"和"怎么回去"，左上角再挂一个返回箭头就是假的：
            // 它没有上一级可回。保留图标当 logo，把 up 关掉。
            ab.setLogo(R.drawable.limbo);
            ab.setDisplayShowHomeEnabled(true);
            ab.setDisplayHomeAsUpEnabled(false);
            ab.setDisplayShowTitleEnabled(true);
            ab.setTitle(R.string.app_name);
        }
    }

    // ---------------------------------------------------------------------
    // 底部导航：虚拟机 / 选项 / 关于
    // ---------------------------------------------------------------------

    private void setupBottomNav() {
        mBottomNav = findViewById(R.id.bottom_nav);
        if (mBottomNav == null) {
            return;
        }
        mBottomNav.setOnItemSelectedListener(new BottomNavigationView.OnItemSelectedListener() {
            @Override
            public boolean onNavigationItemSelected(MenuItem item) {
                showPage(item.getItemId(), true);
                return true;
            }
        });
        // 先把页铺好再选中：setSelectedItemId 在值没变时不会回调监听器
        // （首次进来恒为 nav_vm），只靠它会让另外两页留在初始可见状态叠在下面。
        showPage(mPendingPage, false);
        mBottomNav.setSelectedItemId(mPendingPage);
    }

    /**
     * 切到某一页，其余两页设 GONE。
     *
     * <p>三页都在同一棵视图树里，GONE 的页不参与测量和绘制，所以切换没有额外开销；
     * 反过来，LimboActivity 那四百多个 findViewById 全都不用改。</p>
     */
    private void showPage(int itemId, boolean animate) {
        // 切页前把正在编辑的输入框收起来，否则它一路 GONE 下去，
        // 失焦回调不一定来得及把文本写回 Machine
        savePendingEditText();
        View[] pages = {findViewById(R.id.scroll_view),
                findViewById(R.id.options_scroll),
                findViewById(R.id.about_scroll)};
        int target = 0;
        int title = R.string.app_name;
        if (itemId == R.id.nav_options) {
            target = 1;
            title = R.string.nav_options;
            // 选项页的状态跟着虚拟机走，每次进来重铺一遍最省心
            refreshOptionsPage();
        } else if (itemId == R.id.nav_about) {
            target = 2;
            title = R.string.nav_about;
        }
        for (int i = 0; i < pages.length; i++) {
            View page = pages[i];
            if (page == null) {
                continue;
            }
            boolean visible = i == target;
            int was = page.getVisibility();
            page.setVisibility(visible ? View.VISIBLE : View.GONE);
            if (visible && was != View.VISIBLE && animate) {
                Motion.pageIn(page);
            }
        }
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle(title);
        }
        mPendingPage = itemId;
    }

    // ---------------------------------------------------------------------
    // 选项页：原标题栏右上角三点菜单的列表版
    // ---------------------------------------------------------------------

    /**
     * 按当前运行状态重建选项页。
     *
     * <p>三点菜单是每次展开时由 onPrepareOptionsMenu 现搭的，菜单项随运行状态
     * 增删；换成页面之后没有"展开"这个时机了，所以在切页和状态变化时主动重建：
     * 运行中把创建/删除/导入/导出置灰，没有存盘状态就不显示"丢弃已保存状态"。</p>
     */
    private void refreshOptionsPage() {
        LinearLayout content = findViewById(R.id.options_content);
        if (content == null) {
            return;
        }
        content.removeAllViews();

        boolean running = MachineController.getInstance().isRunning();
        Machine machine = getMachine();
        boolean paused = machine != null && machine.getPaused() == 1;

        LinearLayout vm = addOptionGroup(content, R.string.options_group_machine);
        addOptionRow(vm, CREATE, R.string.CreateMachine, running);
        addOptionRow(vm, DELETE, R.string.DeleteMachine, running);
        addOptionRow(vm, EXPORT, R.string.ExportMachines, running);
        addOptionRow(vm, IMPORT, R.string.ImportMachines, running);
        if (paused && !running) {
            addOptionRow(vm, DISCARD_VM_STATE, R.string.DiscardSavedState, false);
        }

        LinearLayout image = addOptionGroup(content, R.string.options_group_image);
        addOptionRow(image, INSTALL, R.string.InstallRoms, false);
        addOptionRow(image, IMPORT_BIOS_FILE, R.string.ImportBIOSFile, false);

        LinearLayout app = addOptionGroup(content, R.string.options_group_app);
        addOptionRow(app, SETTINGS, R.string.app_settings, false);
        addOptionRow(app, QEMU_VERSION_MENU, R.string.qemuVersion,
                QemuVersions.current(), false);
        addOptionRow(app, SHOW_CPU_FREQ, R.string.show_cpu_freq,
                getString(LimboSettingsManager.getShowCpuFreq(this)
                        ? R.string.on : R.string.off), false);

        LinearLayout info = addOptionGroup(content, R.string.options_group_info);
        addOptionRow(info, TOOLS, R.string.advancedTools, false);
        addOptionRow(info, VIEWLOG, R.string.ViewLog, false);
        addOptionRow(info, HELP, R.string.help, false);
        addOptionRow(info, CHANGELOG, R.string.Changelog, false);
        addOptionRow(info, LICENSE, R.string.License, false);

        // 退出单独一张卡：它会直接结束进程，不该跟"查看日志"挨着
        LinearLayout quit = addOptionGroup(content, 0);
        View quitRow = addOptionRow(quit, QUIT, R.string.Exit, false);
        TextView quitTitle = quitRow.findViewById(R.id.option_row_title);
        if (quitTitle != null) {
            quitTitle.setTextColor(getResources().getColor(R.color.md_error));
        }
    }

    /** 一组选项：卡片 + 可选的小标题。titleRes 传 0 表示不加标题。 */
    private LinearLayout addOptionGroup(LinearLayout content, int titleRes) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.border);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);

        if (titleRes != 0) {
            TextView header = new TextView(this);
            header.setText(titleRes);
            header.setTextSize(12);
            header.setTextColor(getResources().getColor(R.color.md_on_surface_variant));
            header.setPadding(dp(12), dp(12), dp(12), dp(2));
            card.addView(header);
        }
        content.addView(card);
        return card;
    }

    private View addOptionRow(LinearLayout group, int action, int titleRes, boolean locked) {
        return addOptionRow(group, action, titleRes, null, locked);
    }

    /**
     * 选项页的一行。
     *
     * @param action 菜单动作常量（CREATE/DELETE/...），点击时交给 {@link #handleMenuAction}
     * @param value  右侧灰字，比如 QEMU 版本号的当前值
     * @param locked 运行中不可用的动作：置灰，右侧标明"需先停止"
     */
    private View addOptionRow(LinearLayout group, int action, int titleRes,
                              CharSequence value, boolean locked) {
        // 同一张卡片里，行与行之间画一条浅分隔线
        if (group.getChildCount() > 1) {
            View divider = new View(this);
            divider.setBackgroundColor(getResources().getColor(R.color.md_card_stroke));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
            dlp.leftMargin = dp(16);
            dlp.rightMargin = dp(16);
            divider.setLayoutParams(dlp);
            group.addView(divider);
        }

        View row = getLayoutInflater().inflate(R.layout.option_row, group, false);
        TextView title = row.findViewById(R.id.option_row_title);
        if (title != null) {
            title.setText(titleRes);
        }
        TextView valueView = row.findViewById(R.id.option_row_value);
        if (valueView != null) {
            if (value != null) {
                valueView.setText(value);
            }
            if (locked) {
                valueView.setText(R.string.options_need_stop);
            }
        }
        row.setEnabled(!locked);
        row.setAlpha(locked ? 0.45f : 1f);
        final int target = action;
        row.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                handleMenuAction(target);
            }
        });
        group.addView(row);
        return row;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 原三点菜单的动作分发，现在由选项页的行调用。 */
    private void handleMenuAction(int action) {
        if (action == INSTALL) {
            Installer.installFiles(this, true);
        } else if (action == DELETE) {
            promptDeleteMachine();
        } else if (action == DISCARD_VM_STATE) {
            promptDiscardVMState();
        } else if (action == CREATE) {
            promptMachineName(this);
        } else if (action == SETTINGS) {
            showSettings();
        } else if (action == QEMU_VERSION_MENU) {
            promptQemuVersion();
        } else if (action == SHOW_CPU_FREQ) {
            LimboSettingsManager.setShowCpuFreq(this,
                    !LimboSettingsManager.getShowCpuFreq(this));
            refreshOptionsPage();
        } else if (action == TOOLS) {
            LimboActivityCommon.goToURL(this, Config.toolsLink);
        } else if (action == EXPORT) {
            MachineExporter.promptExport(this);
        } else if (action == IMPORT) {
            MachineImporter.promptImportMachines(this);
        } else if (action == IMPORT_BIOS_FILE) {
            BIOSImporter.promptImportBIOSFile(this);
        } else if (action == HELP) {
            Help.showHelp(this);
        } else if (action == VIEWLOG) {
            Logger.viewLimboLog(LimboActivity.this);
        } else if (action == CHANGELOG) {
            LimboActivityCommon.showChangelog(LimboActivity.this);
        } else if (action == LICENSE) {
            promptLicense();
        } else if (action == QUIT) {
            exit();
        }
    }

    /** QEMU 后端二选一。两个 native 库都在进程里映射着，切换必须重启进程。 */
    private void promptQemuVersion() {
        // 2.9.1 only ships qemu-system-x86_64, so an ARM front end has exactly
        // one choice.  Offering the other one here would only produce a dead
        // library load at start time.
        final String[] versions = QemuVersions.supportsArch(LimboApplication.arch)
                ? new String[]{Config.QEMU_VERSION_11, Config.QEMU_VERSION_29}
                : new String[]{Config.QEMU_VERSION_11};
        int checked = QemuVersions.isLegacy() ? 1 : 0;
        new AlertDialog.Builder(this)
                .setTitle(R.string.options_qemu_pick)
                .setSingleChoiceItems(versions, checked, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        dialog.dismiss();
                        switchQemuVersion(versions[which]);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void setupAboutPage() {
        TextView version = findViewById(R.id.about_version);
        if (version != null) {
            String name = LimboApplication.getLimboVersionString();
            version.setText(name == null ? "" : name);
        }
        TextView backend = findViewById(R.id.about_backend);
        if (backend != null) {
            backend.setText(QemuVersions.current());
        }
        TextView abi = findViewById(R.id.about_abi);
        if (abi != null) {
            String[] abis = Build.SUPPORTED_64_BIT_ABIS;
            abi.setText(abis != null && abis.length > 0 ? abis[0] : Build.CPU_ABI);
        }
        TextView android = findViewById(R.id.about_android);
        if (android != null) {
            android.setText(Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
        }

        bindAboutRow(R.id.about_row_source, R.string.about_source, "Diode-Mini/limbo",
                Config.sourceLink);
        bindAboutRow(R.id.about_row_upstream, R.string.about_upstream, "limboemu/limbo",
                Config.upstreamLink);
        bindAboutRow(R.id.about_row_issues, R.string.about_issues, null, Config.issuesLink);
        bindAboutRow(R.id.about_row_changelog, R.string.about_changelog, null, null);
        bindAboutRow(R.id.about_row_license, R.string.about_license, "GPLv2", null);
        bindAboutRow(R.id.about_row_help, R.string.about_help, null, null);
    }

    /**
     * 绑定关于页的一行：标题、右侧灰字、点击动作。
     *
     * @param url 非空时打开浏览器；为空则按 rowId 走本地动作
     */
    private void bindAboutRow(int rowId, int titleRes, String value, final String url) {
        View row = findViewById(rowId);
        if (row == null) {
            return;
        }
        TextView title = row.findViewById(R.id.about_row_title);
        if (title != null) {
            title.setText(titleRes);
        }
        TextView valueView = row.findViewById(R.id.about_row_value);
        if (valueView != null) {
            if (value != null) {
                valueView.setText(value);
            } else {
                valueView.setVisibility(View.GONE);
            }
        }
        row.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (url != null) {
                    LimboActivityCommon.goToURL(LimboActivity.this, url);
                    return;
                }
                if (rowId == R.id.about_row_changelog) {
                    LimboActivityCommon.showChangelog(LimboActivity.this);
                } else if (rowId == R.id.about_row_license) {
                    promptLicense();
                } else if (rowId == R.id.about_row_help) {
                    Help.showHelp(LimboActivity.this);
                }
            }
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_PAGE, mPendingPage);
    }

    public void checkUpdate() {
        Thread tsdl = new Thread(new Runnable() {
            public void run() {
                UpdateChecker.checkNewVersion(LimboActivity.this);
            }
        });
        tsdl.start();
    }

    private void setupStrictMode() {
        if (Config.debugStrictMode) {
            StrictMode.setThreadPolicy(
                    new StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork()
                            .penaltyLog().build());
            StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder().detectLeakedSqlLiteObjects()
                    .detectLeakedClosableObjects().penaltyLog()
                    .build());
        }
    }

    private void populateAttributesUI() {
        populateMachines(null);
        populateMachineType(null);
        populateCPUs(null);
        populateCPUNum();
        populateRAM();
        populateDisks();
        populateBootDevices();
        populateBios();
        populateNet();
        populateNetDevices(null);
        populateVGA();
        populateSoundcardConfig();
        populateUI();
        populateKeyboardLayout();
        populateKeyboardDevice();
        populateMouse();
        populateUsbControllers();
    }

    private void populateDisks() {

        //disks
        populateDiskAdapter(mHDA, FileType.HDA, true);
        populateDiskAdapter(mHDB, FileType.HDB, true);
        populateDiskAdapter(mHDC, FileType.HDC, true);
        populateDiskAdapter(mHDD, FileType.HDD, true);
        populateDiskAdapter(mSharedFolder, FileType.SHARED_DIR, false);

        //removables drives
        populateDiskAdapter(mCD, FileType.CDROM, false);
        populateDiskAdapter(mCD2, FileType.CDROM2, false);
        populateDiskAdapter(mFDA, FileType.FDA, false);
        populateDiskAdapter(mFDB, FileType.FDB, false);
        populateDiskAdapter(mSD, FileType.SD, false);

        //boot
        populateDiskAdapter(mKernel, FileType.KERNEL, false);
        populateDiskAdapter(mInitrd, FileType.INITRD, false);

    }

    public void onFirstLaunch() {
        promptLicense();
    }

    private void createMachine(String machineName) {
        // Machines live in a per-runtime namespace: the name carries the
        // version suffix so "abc" can exist in both 11.1.1 and 2.9.1.
        notifyAction(MachineAction.CREATE_VM, QemuVersions.withSuffix(machineName));
    }

    private void machineCreated() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                showOperatingSystems();
                populateMachines(getMachine().getName());
                enableNonRemovableDeviceOptions(true);
                enableRemovableDeviceOptions(true);
                setArchOptions();
            }
        });
    }

    protected void showOperatingSystems() {
        if (!Config.osImages.isEmpty()) {
            LinksManager manager = new LinksManager(this);
            manager.show();
        }
    }

    private void onDeleteMachine() {
        if (getMachine() == null) {
            ToastUtils.toastShort(this, getString(R.string.SelectAMachineFirst));
            return;
        }
        Thread t = new Thread(new Runnable() {
            public void run() {
                final String name = getMachine().getName();
                notifyAction(MachineAction.DELETE_VM, getMachine());
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        disableListeners();
                        disableRemovableDiskListeners();
                        mMachine.setSelection(0);
                        notifyAction(MachineAction.LOAD_VM, null);
                        populateAttributesUI();
                        ToastUtils.toastShort(LimboActivity.this, getString(R.string.MachineDeleted) + ": " + QemuVersions.displayName(name));
                        setupMiscOptions();
                        setupNonRemovableDiskListeners();
                        enableRemovableDiskListeners();
                    }
                });
            }
        });
        t.start();

    }

    public void importMachines(String importFilePath) {
        disableListeners();
        disableRemovableDiskListeners();
        mMachine.setSelection(0);
        notifyAction(MachineAction.IMPORT_VMS, importFilePath);
    }


    private void promptLicense() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    LimboActivityCommon.promptLicense(LimboActivity.this,
                            Config.APP_NAME + " " + LimboApplication.getLimboVersionString()
                            + " " + "QEMU" + " " + LimboApplication.getQemuVersionString() ,
                            FileUtils.LoadFile(LimboActivity.this, "LICENSE", false));
                } catch (IOException e) {

                    e.printStackTrace();
                }
            }
        });

    }

    public void exit() {
        if (MachineController.getInstance().isRunning())
            onStopButton(true);
        else
            System.exit(0);
    }

    private void unlockRemovableDevices(boolean flag) {
        mCDenable.setEnabled(flag);
        mCD2enable.setEnabled(flag);
        mFDAenable.setEnabled(flag);
        mFDBenable.setEnabled(flag);
        mSDenable.setEnabled(flag);
    }

    private void enableRemovableDeviceOptions(boolean flag) {
        unlockRemovableDevices(flag);
        enableRemovableDiskValues(flag);
    }

    private void enableRemovableDiskValues(boolean flag) {
        mCD.setEnabled(flag && mCDenable.isChecked());
        mCD2.setEnabled(flag && mCD2enable.isChecked());
        mFDA.setEnabled(flag && mFDAenable.isChecked());
        mFDB.setEnabled(flag && mFDBenable.isChecked());
        mSD.setEnabled(flag && mSDenable.isChecked());
    }

    private void enableNonRemovableDeviceOptions(boolean flag) {
        // A saved migration stream is tied to the exact hardware configuration;
        // changing it would make -incoming fail. Lock it like a running VM, but
        // leave removable media (CD/floppy/SD) editable.
        if (MachineController.getInstance().isRunning()
                || (getMachine() != null
                    && com.max2idea.android.limbo.machine.VmStateManager.isSaved(getMachine().getName())))
            flag = false;

        //ui
        mUI.setEnabled(flag);
        mKeyboard.setEnabled(Config.enableKeyboardLayoutOption && flag);
        if (mKeyboardDevice != null)
            mKeyboardDevice.setEnabled(flag);
        mMouse.setEnabled(Config.enableMouseOption && flag);

        // Enable everything except removable devices
        mMachineType.setEnabled(flag);
        mCPU.setEnabled(flag);
        mCPUNum.setEnabled(flag);
        mRamSize.setEnabled(flag);
        mEnableMTTCG.setEnabled(flag && Config.enableMTTCG);
        // KVM, MTTCG and Henge are three different vCPU-thread providers. KVM
        // wins when it is left on, but the switches stay usable so the user can
        // turn KVM off and pick Henge instead.
        if (mEnableKvm != null)
            mEnableKvm.setEnabled(flag && Config.isKvmUsable());
        // Henge only lives in the aarch64 build; unlike before it no longer
        // greys out merely because /dev/kvm exists -- the executor gives KVM
        // priority only while the KVM switch is on.
        if (mEnableHenge != null)
            mEnableHenge.setEnabled(flag
                    && LimboApplication.arch == Config.Arch.arm64
                    && !QemuVersions.isLegacy());

        //drives
        mHDA.setEnabled(flag);
        mHDAOptions.setEnabled(flag);
        mHDB.setEnabled(flag);
        mHDBOptions.setEnabled(flag);
        mHDC.setEnabled(flag);
        mHDCOptions.setEnabled(flag);
        mHDD.setEnabled(flag);
        mHDDOptions.setEnabled(flag);
        mSharedFolder.setEnabled(flag);

        //boot
        mBootDevices.setEnabled(flag);
        if (mBios != null)
            mBios.setEnabled(flag);
        mKernel.setEnabled(flag);
        mInitrd.setEnabled(flag);
        mAppend.setEnabled(flag);

        //graphics
        mVGAConfig.setEnabled(flag);
        if (mVgaMem != null)
            mVgaMem.setEnabled(flag);
        if (mVmvgaVgpu != null)
            mVmvgaVgpu.setEnabled(flag);
        if (mVmvgaSoft != null)
            mVmvgaSoft.setEnabled(flag);

        //audio
        if (Config.enableSDLSound && getMachine() != null
                && getMachine().getEnableVNC() != 1
                && getMachine().getPaused() == 0) {
            mSoundCard.setEnabled(flag);
            mMicrophone.setEnabled(flag && hasSoundCard());
        } else {
            mSoundCard.setEnabled(false);
            mMicrophone.setEnabled(false);
        }

        //net
        mNetConfig.setEnabled(flag);
        mNetworkCard.setEnabled(flag && mNetConfig.getSelectedItemPosition() > 0);
        mDNS.setEnabled(flag && mNetConfig.getSelectedItemPosition() > 0);
        mHOSTFWD.setEnabled(flag && mNetConfig.getSelectedItemPosition() > 0);

        //advanced
        mDisableACPI.setEnabled(flag);
        mDisableHPET.setEnabled(flag);
        if (mUsbController != null)
            mUsbController.setEnabled(flag);
        mExtraParams.setEnabled(flag);

    }

    // Main event function
    // Retrives values from saved preferences
    private void startVMThread() {
        if (!Config.loadNativeLibsEarly && Config.loadNativeLibsMainThread) {
            setupNativeLibs();
        }
        Thread thread = new Thread(new Runnable() {
            public void run() {
                if (!Config.loadNativeLibsEarly && !Config.loadNativeLibsMainThread) {
                    setupNativeLibs();
                }
                onStartButton();
            }
        });
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private static final int REQUEST_RECORD_AUDIO = 3001;

    private boolean needsRecordAudioPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M)
            return false;
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_RECORD_AUDIO) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (mMicrophone != null)
                mMicrophone.setChecked(granted);
            if (!granted) {
                notifyFieldChange(MachineProperty.MICROPHONE, false);
                ToastUtils.toastShort(this, getString(R.string.microphone_permission_denied));
            }
        }
    }

    private void onStartButton() {

        if (mMachine.getSelectedItemPosition() == 0 || getMachine() == null) {
            ToastUtils.toastShort(LimboActivity.this, getString(R.string.SelectOrCreateVirtualMachineFirst));
            return;
        }
        // focus out of edit texts to make sure they are applied to the db
        mStart.requestFocus();

        if (!validateFiles()) {
            return;
        }

        try {
            createMachineDir(MachineController.getInstance().getMachineSaveDir());
        } catch (Exception ex) {
            ToastUtils.toastLong(LimboActivity.this, getString(R.string.Error) + ": " + ex);
            return;
        }

        // XXX: save the user defined dns server before we start the vm
        LimboSettingsManager.setDNSServer(this, mDNS.getText().toString());

        /* The permission can be revoked in Android settings while the machine
         * keeps microphone=1, and a capture stream that cannot open would stall
         * the VM. Drop the flag instead of starting with a doomed voice. */
        if (getMachine().getMicrophone() && needsRecordAudioPermission()) {
            notifyFieldChange(MachineProperty.MICROPHONE, false);
            if (mMicrophone != null)
                mMicrophone.setChecked(false);
        }

        //XXX: make sure that bios files are installed in case we ran out of space in the last run
        FileInstaller.installFiles(LimboActivity.this, false);

        if (getMachine().getEnableVNC() == 1) {
            startVNC();
        } else {
            startSDL();
        }
    }

    private void createMachineDir(String dir) throws Exception {
        File destDir = new File(dir);
        if (!destDir.exists()) {
            if (!destDir.mkdirs())
                throw new Exception(getString(R.string.failToCreateMachineDirError));
        }
    }

    /**
     * Starts the Activity that owns the display Surface and later starts the
     * native process via the service.
     *
     * <p>ldsp 是 Limbo 自己的 EGL/GLES 后端，只在 11.x 引擎里有，所以 2.9.1
     * 无论设置成什么都回落到 SDL。</p>
     */
    public void startSDL() {
        // Both display backends run inside LimboSDLActivity: SDL draws the
        // Surface itself, ldsp hands the very same Surface to QEMU's own EGL
        // backend.  Since the window, the toolbar, the menus and the log
        // viewer all live in that activity, the two backends share one UI
        // instead of shipping a second, feature-less screen.
        Intent intent = new Intent(LimboActivity.this, LimboSDLActivity.class);
        startActivityForResult(intent, Config.SDL_REQUEST_CODE);
    }

    /**
     * Start the vm with VNC Suport via the Controller which will later call the native process
     * via the service. We do this since we don't have a built-in VNC client anymore.
     */
    public void startVNC() {
        if (LimboSettingsManager.getEnableExternalVNC(this)) {
            // VNC external connections
            LimboActivityCommon.promptVNCServer(this,
                    getString(R.string.ExternalVNCEnabledWarning), viewListener);
        } else if (!LimboSettingsManager.getVNCEnablePassword(this)) {
            // VNC Password is not enabled
            LimboActivityCommon.promptVNCServer(this,
                    getString(R.string.VNCPasswordNotEnabledWarning), viewListener);
        } else if (LimboSettingsManager.getVNCEnablePassword(this)
                && LimboSettingsManager.getVNCPass(this) == null) {
            // VNC Password is missing
            ToastUtils.toastShort(this, getString(R.string.VNCPasswordMissing));
        } else {
            notifyAction(MachineAction.START_VM, null);
        }
    }

    private boolean validateFiles() {
        return FileUtils.fileValid(getMachine().getHdaImagePath())
                && FileUtils.fileValid(getMachine().getHdbImagePath())
                && FileUtils.fileValid(getMachine().getHdcImagePath())
                && FileUtils.fileValid(getMachine().getHddImagePath())
                && FileUtils.fileValid(getMachine().getFdaImagePath())
                && FileUtils.fileValid(getMachine().getFdbImagePath())
                && FileUtils.fileValid(getMachine().getSdImagePath())
                && FileUtils.fileValid(getMachine().getCdImagePath())
                && FileUtils.fileValid(getMachine().getKernel())
                && FileUtils.fileValid(getMachine().getInitRd());
    }

    private void onStopButton(boolean exitApp) {
        KeyboardUtils.hideKeyboard(this, mScrollView);
        if (MachineController.getInstance().isRunning()) {
            if (MachineController.getInstance().isVNCEnabled())
                LimboActivityCommon.promptStopVM(this, viewListener);
            else if (!QemuVersions.isLegacy()
                    && LimboSettingsManager.useLimboDisplay(this)) {
                // ldsp 后端没有 SDL Activity 可以借道，直接走停止流程
                notifyAction(MachineAction.STOP_VM, null);
            } else {
                LimboSDLActivity.pendingStop = true;
                startSDL();
            }
        } else {
            if (getMachine() != null
                    && MachineController.getInstance().isPaused() && !exitApp) {
                promptDiscardVMState();
            } else {
                ToastUtils.toastShort(LimboActivity.this, getString(R.string.vmNotRunning));
            }
        }
    }

    private void onRestartButton() {
        if (!MachineController.getInstance().isRunning()) {
            if (getMachine() != null && getMachine().getPaused() == 1) {
                promptDiscardVMState();
            } else {
                ToastUtils.toastShort(LimboActivity.this, getString(R.string.VMNotRunning));
            }
        }
        LimboActivityCommon.promptResetVM(this, viewListener);
    }

    public void toggleSectionVisibility(View view) {
        // 原来直接 setVisibility 硬切；改成高度+透明度一起走贝塞尔曲线，
        // 连点时会从当前高度接着走而不是跳回 0（见 Motion.toggleSection）
        Motion.toggleSection(view);
    }

    public void setupWidgets() {
        setupSections();
        mScrollView = findViewById(R.id.scroll_view);
        mStatus = findViewById(R.id.statusVal);
        mStatus.setImageResource(R.drawable.off);
        mLastStatusIcon = R.drawable.off;
        mStatusText = findViewById(R.id.statusStr);

        mStart = findViewById(R.id.startvm);
        mPause = findViewById(R.id.pausevm);
        mStop = findViewById(R.id.stopvm);
        mRestart = findViewById(R.id.restartvm);
        // 按下缩到 0.92，松手用回弹曲线弹回——四个按钮共用同一段手感
        Motion.pressFeedback(mStart, mPause, mStop, mRestart);

        //Machine
        mMachine = findViewById(R.id.machineval);
        if (MachineController.getInstance().isRunning())
            mMachine.setEnabled(false);

        //ui
        if (!Config.enable_SDL)
            mUI.setEnabled(false);

        mKeyboard = findViewById(R.id.keyboardval);
        mKeyboardDevice = findViewById(R.id.keyboarddeviceval);
        mMouse = findViewById(R.id.mouseval);

        //cpu/board
        mCPU = findViewById(R.id.cpuval);
        mMachineType = findViewById(R.id.machinetypeval);
        mCPUNum = findViewById(R.id.cpunumval);
        mUI = findViewById(R.id.uival);
        mRamSize = findViewById(R.id.rammemval);
        mEnableMTTCG = findViewById(R.id.enablemttcgval);
        mEnableHenge = findViewById(R.id.enablehengeval);
        mHengeLayout = findViewById(R.id.hengel);
        mEnableKvm = findViewById(R.id.enablekvmval);
        mKvmLayout = findViewById(R.id.kvml);
        // Henge only exists in the aarch64 engine: the x86 APK and the 2.9.1
        // runtime have no -accel henge at all, so do not offer it there.
        if (mHengeLayout != null && (LimboApplication.arch != Config.Arch.arm64
                || QemuVersions.isLegacy()))
            mHengeLayout.setVisibility(View.GONE);
        // The KVM switch only means something when the kernel actually exposes
        // /dev/kvm; everywhere else the row is hidden instead of offering a
        // toggle that QEMU would silently ignore.
        if (mKvmLayout != null && !Config.isKvmUsable())
            mKvmLayout.setVisibility(View.GONE);
        mDisableACPI = findViewById(R.id.acpival);
        mDisableHPET = findViewById(R.id.hpetval);

        //disks
        mHDA = findViewById(R.id.hdaimgval);
        mHDAOptions = findViewById(R.id.hdaoptions);
        mHDB = findViewById(R.id.hdbimgval);
        mHDBOptions = findViewById(R.id.hdboptions);
        mHDC = findViewById(R.id.hdcimgval);
        mHDCOptions = findViewById(R.id.hdcoptions);
        mHDD = findViewById(R.id.hddimgval);
        mHDDOptions = findViewById(R.id.hddoptions);

        LinearLayout sharedFolderLayout = findViewById(R.id.sharedfolderl);
        if (!Config.enableSharedFolder)
            sharedFolderLayout.setVisibility(View.GONE);
        mSharedFolder = findViewById(R.id.sharedfolderval);

        //Removable storage
        mCD = findViewById(R.id.cdromimgval);
        mCD2 = findViewById(R.id.cdrom2imgval);
        mFDA = findViewById(R.id.floppyimgval);
        mFDB = findViewById(R.id.floppybimgval);
        mCDOptions = findViewById(R.id.cdromoptions);
        mCD2Options = findViewById(R.id.cdrom2options);
        if (!Config.enableEmulatedFloppy) {
            LinearLayout mFDALayout = findViewById(R.id.floppyimgl);
            mFDALayout.setVisibility(View.GONE);
            LinearLayout mFDBLayout = findViewById(R.id.floppybimgl);
            mFDBLayout.setVisibility(View.GONE);
        }
        mSD = findViewById(R.id.sdcardimgval);
        if (!Config.enableEmulatedSDCard) {
            LinearLayout mSDCardLayout = findViewById(R.id.sdcardimgl);
            mSDCardLayout.setVisibility(View.GONE);
        }
        mCDenable = findViewById(R.id.cdromimgcheck);
        mCD2enable = findViewById(R.id.cdrom2imgcheck);
        mFDAenable = findViewById(R.id.floppyimgcheck);
        mFDBenable = findViewById(R.id.floppybimgcheck);
        mSDenable = findViewById(R.id.sdcardimgcheck);

        //boot
        mBootDevices = findViewById(R.id.bootfromval);
        mBios = findViewById(R.id.biosval);
        mKernel = findViewById(R.id.kernelval);
        mInitrd = findViewById(R.id.initrdval);
        mAppend = findViewById(R.id.appendval);

        //display
        mVGAConfig = findViewById(R.id.vgacfgval);
        mVgaMem = findViewById(R.id.vgamemval);
        mVgaMemRow = findViewById(R.id.vgameml);
        mVmvgaVgpu = findViewById(R.id.vmvgavgpuval);
        mVmvgaVgpuRow = findViewById(R.id.vmvgavgpul);
        mVmvgaSoft = findViewById(R.id.vmvgasoftcheck);
        mVmvgaSoftRow = findViewById(R.id.vmvgasoftl);

        //sound
        mSoundCard = findViewById(R.id.soundcfgval);
        mMicrophone = findViewById(R.id.miccfgcheck);

        //network
        mNetConfig = findViewById(R.id.netcfgval);
        mNetworkCard = findViewById(R.id.netDevicesVal);
        mDNS = findViewById(R.id.dnsval);
        setDefaultDNServer();
        mHOSTFWD = findViewById(R.id.hostfwdval);

        // advanced
        mUsbController = findViewById(R.id.usbctrlval);
        mExtraParams = findViewById(R.id.extraparamsval);

        disableFeatures();
        enableRemovableDeviceOptions(false);
        enableNonRemovableDeviceOptions(false);
    }

    private void disableFeatures() {

        LinearLayout mAudioSectionLayout = findViewById(R.id.audiosectionl);
        if (!Config.enableSDLSound) {
            mAudioSectionLayout.setVisibility(View.GONE);
        }

        LinearLayout mDisableACPILayout = findViewById(R.id.acpil);
        LinearLayout mDisableHPETLayout = findViewById(R.id.hpetl);

        if (LimboApplication.arch != Config.Arch.x86 && LimboApplication.arch != Config.Arch.x86_64) {
            mDisableACPILayout.setVisibility(View.GONE);
            mDisableHPETLayout.setVisibility(View.GONE);
            // The firmware row stays visible for ARM: it selects between the
            // ARM64/ARM32 EFI images and "None" for a direct kernel boot.
            if (!ArchDefinitions.isArm()) {
                LinearLayout mBiosLayout = findViewById(R.id.biosl);
                if (mBiosLayout != null)
                    mBiosLayout.setVisibility(View.GONE);
            }
        }
    }

    private void setDefaultDNServer() {

        Thread thread = new Thread(new Runnable() {
            public void run() {
                final String defaultDNSServer = LimboSettingsManager.getDNSServer(LimboActivity.this);
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    public void run() {
                        // Code here will run in UI thread
                        mDNS.setText(defaultDNSServer);
                    }
                });
            }
        });
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();

    }

    private void setupSections() {

        if (Config.collapseSections) {
            mCPUSectionDetails = findViewById(R.id.cpusectionDetails);
            mCPUSectionDetails.setVisibility(View.GONE);
            mCPUSectionSummary = findViewById(R.id.cpusectionsummaryStr);
            LinearLayout mCPUSectionHeader = findViewById(R.id.cpusectionheaderl);
            mCPUSectionHeader.setOnClickListener(new OnClickListener() {
                public void onClick(View view) {
                    disableListeners();
                    disableRemovableDiskListeners();
                    toggleSectionVisibility(mCPUSectionDetails);
                    enableListenersDelayed();
                }
            });

            mStorageSectionDetails = findViewById(R.id.storagesectionDetails);
            mStorageSectionDetails.setVisibility(View.GONE);
            mStorageSectionSummary = findViewById(R.id.storagesectionsummaryStr);
            LinearLayout mStorageSectionHeader = findViewById(R.id.storageheaderl);
            mStorageSectionHeader.setOnClickListener(new OnClickListener() {
                public void onClick(View view) {
                    disableListeners();
                    disableRemovableDiskListeners();
                    toggleSectionVisibility(mStorageSectionDetails);
                    enableListenersDelayed();
                }
            });

            mUserInterfaceSectionDetails = findViewById(R.id.userInterfaceDetails);
            mUserInterfaceSectionDetails.setVisibility(View.GONE);
            mUISectionSummary = findViewById(R.id.uisectionsummaryStr);
            LinearLayout mUserInterfaceSectionHeader = findViewById(R.id.userinterfaceheaderl);
            mUserInterfaceSectionHeader.setOnClickListener(new OnClickListener() {
                public void onClick(View view) {
                    disableListeners();
                    disableRemovableDiskListeners();
                    toggleSectionVisibility(mUserInterfaceSectionDetails);
                    enableListenersDelayed();
                }
            });


            mRemovableStorageSectionDetails = findViewById(R.id.removableStoragesectionDetails);
            mRemovableStorageSectionDetails.setVisibility(View.GONE);
            mRemovableStorageSectionSummary = findViewById(R.id.removablesectionsummaryStr);
            LinearLayout mRemovableStorageSectionHeader = findViewById(R.id.removablestorageheaderl);
            mRemovableStorageSectionHeader.setOnClickListener(new OnClickListener() {
                public void onClick(View view) {
                    disableListeners();
                    disableRemovableDiskListeners();
                    toggleSectionVisibility(mRemovableStorageSectionDetails);
                    enableListenersDelayed();
                }
            });

            mGraphicsSectionDetails = findViewById(R.id.graphicssectionDetails);
            mGraphicsSectionDetails.setVisibility(View.GONE);
            mGraphicsSectionSummary = findViewById(R.id.graphicssectionsummaryStr);
            LinearLayout mGraphicsSectionHeader = findViewById(R.id.graphicsheaderl);
            mGraphicsSectionHeader.setOnClickListener(new OnClickListener() {
                public void onClick(View view) {
                    disableListeners();
                    disableRemovableDiskListeners();
                    toggleSectionVisibility(mGraphicsSectionDetails);
                    enableListenersDelayed();
                }
            });
            mAudioSectionDetails = findViewById(R.id.audiosectionDetails);
            mAudioSectionDetails.setVisibility(View.GONE);
            mAudioSectionSummary = findViewById(R.id.audiosectionsummaryStr);
            LinearLayout mAudioSectionHeader = findViewById(R.id.audioheaderl);
            mAudioSectionHeader.setOnClickListener(new OnClickListener() {
                public void onClick(View view) {
                    disableListeners();
                    disableRemovableDiskListeners();
                    toggleSectionVisibility(mAudioSectionDetails);
                    enableListenersDelayed();
                }
            });

            mNetworkSectionDetails = findViewById(R.id.networksectionDetails);
            mNetworkSectionDetails.setVisibility(View.GONE);
            mNetworkSectionSummary = findViewById(R.id.networksectionsummaryStr);
            View mNetworkSectionHeader = findViewById(R.id.networkheaderl);
            mNetworkSectionHeader.setOnClickListener(new OnClickListener() {
                public void onClick(View view) {
                    disableListeners();
                    disableRemovableDiskListeners();
                    toggleSectionVisibility(mNetworkSectionDetails);
                    enableListenersDelayed();
                }
            });

            mBootSectionDetails = findViewById(R.id.bootsectionDetails);
            mBootSectionDetails.setVisibility(View.GONE);
            mBootSectionSummary = findViewById(R.id.bootsectionsummaryStr);
            View mBootSectionHeader = findViewById(R.id.bootheaderl);
            mBootSectionHeader.setOnClickListener(new OnClickListener() {
                public void onClick(View view) {
                    disableListeners();
                    disableRemovableDiskListeners();
                    toggleSectionVisibility(mBootSectionDetails);
                    enableListenersDelayed();
                }
            });

            mAdvancedSectionDetails = findViewById(R.id.advancedSectionDetails);
            mAdvancedSectionDetails.setVisibility(View.GONE);
            mAdvancedSectionSummary = findViewById(R.id.advancedsectionsummaryStr);
            LinearLayout mAdvancedSectionHeader = findViewById(R.id.advancedheaderl);
            mAdvancedSectionHeader.setOnClickListener(new OnClickListener() {
                public void onClick(View view) {
                    disableListeners();
                    disableRemovableDiskListeners();
                    toggleSectionVisibility(mAdvancedSectionDetails);
                    enableListenersDelayed();
                }
            });
        }
    }

    private void enableListenersDelayed() {
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                setupMiscOptions();
                setupNonRemovableDiskListeners();
                enableRemovableDiskListeners();
            }
        }, 500);
    }

    /**
     * 「显示」下拉当前该落在哪一项。
     *
     * <p>VNC 和 SDL 存在机器上（enableVNC），Limbo GL 是全局设置里的显示后端
     * （和「设置 → 屏幕 → 显示后端」共用一个键）；三个取值合起来才和启动时
     * 实际走的那条路一致。</p>
     */
    private String currentUiValue() {
        if (getMachine() == null) {
            return "SDL";
        }
        if (getMachine().getEnableVNC() == 1) {
            return "VNC";
        }
        return LimboSettingsManager.useLimboDisplay(this) ? Config.UI_LIMBO_GL : "SDL";
    }

    public void updateUISummary(boolean clear) {
        if (clear || getMachine() == null || mMachine.getSelectedItemPosition() < 2)
            mUISectionSummary.setText("");
        else {
            String text = getString(R.string.display) + ": " + currentUiValue();
            if (getMachine().getEnableVNC() == 1) {
                text += ", " + getString(R.string.server);
                text += ": " + NetworkUtils.getVNCAddress(this) + ":" + Config.defaultVNCPort;
            }
            if (getMachine().getKeyboard() != null) {
                text += ", " + getString(R.string.keyboard) + ": " + getMachine().getKeyboard();
            }
            if (getMachine().getMouse() != null) {
                text += ", " + getString(R.string.mouse) + ": " + getMachine().getMouse();
            }
            mUISectionSummary.setText(text);
        }
    }

    private Machine getMachine() {
        return MachineController.getInstance().getMachine();
    }

    public void updateCPUSummary(boolean clear) {
        if (clear || getMachine() == null || mMachine.getSelectedItemPosition() < 2)
            mCPUSectionSummary.setText("");
        else {
            String text = getString(R.string.label_machine_type) + getMachine().getMachineType()
                    + ", " + getString(R.string.label_cpu_model) + getMachine().getCpu()
                    + ", " + getMachine().getCpuNum() + getString(R.string.cpu_cores_suffix)
                    + ", " + getMachine().getMemory() + " MB";
            if (mEnableMTTCG.isChecked())
                text = appendOption(getString(R.string.enableMTTCG), text);
            if (mEnableHenge != null && mEnableHenge.isChecked())
                text = appendOption(getString(R.string.enableHenge), text);
            if (mDisableACPI.isChecked())
                text = appendOption(getString(R.string.disable_acpi), text);
            if (mDisableHPET.isChecked())
                text = appendOption(getString(R.string.disable_hpet), text);
            mCPUSectionSummary.setText(text);
        }
    }

    public void updateStorageSummary(boolean clear) {
        if (clear || getMachine() == null || mMachine.getSelectedItemPosition() < 2)
            mStorageSectionSummary.setText("");
        else {
            String text = null;
            text = appendDriveFilename(getMachine().getHdaImagePath(), text, "HDA", false);
            text = appendDriveFilename(getMachine().getHdbImagePath(), text, "HDB", false);
            text = appendDriveFilename(getMachine().getHdcImagePath(), text, "HDC", false);
            text = appendDriveFilename(getMachine().getHddImagePath(), text, "HDD", false);

            if (Config.enableSharedFolder)
                text = appendDriveFilename(getMachine().getSharedFolderPath(), text,
                        getString(R.string.SharedFolder), false);

            if (text == null || text.equals("'"))
                text = getString(R.string.none);
            mStorageSectionSummary.setText(text);
        }
    }

    public void updateRemovableStorageSummary(boolean clear) {
        if (clear || getMachine() == null || mMachine.getSelectedItemPosition() < 2)
            mRemovableStorageSectionSummary.setText("");
        else {
            String text = null;

            text = appendDriveFilename(getMachine().getCdImagePath(), text, "CDROM", true);
            text = appendDriveFilename(getMachine().getCd2ImagePath(), text, "CDROM 2", true);
            text = appendDriveFilename(getMachine().getFdaImagePath(), text, "FDA", true);
            text = appendDriveFilename(getMachine().getFdbImagePath(), text, "FDB", true);
            text = appendDriveFilename(getMachine().getSdImagePath(), text, "SD", true);


            if (text == null || text.equals(""))
                text = getString(R.string.none);

            mRemovableStorageSectionSummary.setText(text);
        }
    }

    public void updateBootSummary(boolean clear) {
        if (clear || getMachine() == null || mMachine.getSelectedItemPosition() < 2)
            mBootSectionSummary.setText("");
        else {
            String text = getString(R.string.label_boot_summary) + getMachine().getBootDevice();
            text = appendDriveFilename(getMachine().getKernel(), text, "kernel", false);
            text = appendDriveFilename(getMachine().getInitRd(), text, "initrd", false);
            text = appendDriveFilename(getMachine().getAppend(), text, "append", false);
            mBootSectionSummary.setText(text);
        }
    }

    private String appendDriveFilename(String driveFile, String text, String drive, boolean allowEmptyDrive) {

        String file = null;
        if (driveFile != null) {
            if ((driveFile.equals("") || driveFile.equals("None")) && allowEmptyDrive) {
                file = drive + ": " + getString(R.string.empty_label);
            } else if (!driveFile.equals("") && !driveFile.equals("None"))
                file = drive + ": " + FileUtils.getFilenameFromPath(driveFile);
        }
        if (text == null && file != null)
            text = file;
        else if (file != null)
            text += (", " + file);
        return text;
    }

    public void updateGraphicsSummary(boolean clear) {
        if (clear || getMachine() == null || mMachine.getSelectedItemPosition() < 2)
            mGraphicsSectionSummary.setText("");
        else {
            String text = getString(R.string.label_video_card)
                    + ArchDefinitions.vgaDisplayName(getMachine().getVga());
            int vgaMemory = getMachine().getVgaMemory();
            if (vgaMemory > 0)
                text += " (" + vgaMemory + " MB)";
            mGraphicsSectionSummary.setText(text);
        }
    }

    public void updateAudioSummary(boolean clear) {
        if (clear || getMachine() == null
                || mMachine.getSelectedItemPosition() < 2)
            mAudioSectionSummary.setText("");
        else {
            String soundCard = getMachine().getSoundCard();
            String text = getString(R.string.AudioCard) + ": " + (soundCard != null ? soundCard : getString(R.string.none));
            mAudioSectionSummary.setText(text);
        }
    }

    public void updateNetworkSummary(boolean clear) {
        if (clear || getMachine() == null
                || mMachine.getSelectedItemPosition() < 2)
            mNetworkSectionSummary.setText("");
        else {
            String netCfg = getMachine().getNetwork();
            String text = getString(R.string.Network) + ": " + (netCfg != null ? netCfg : getString(R.string.none));
            if (netCfg != null && !netCfg.equals("None")) {
                String nicCard = getMachine().getNetworkCard();
                text += ", " + getString(R.string.NicCard) + ": " + (nicCard != null ? nicCard : getString(R.string.none));
                text += ", " + getString(R.string.DNSServer) + ": " + mDNS.getText();
                String hostFWD = getMachine().getHostFwd();
                if (hostFWD != null && !hostFWD.equals(""))
                    text += ", " + getString(R.string.HostForward) + ": " + hostFWD;
            }
            mNetworkSectionSummary.setText(text);
        }
    }

    public void updateAdvancedSummary(boolean clear) {
        if (clear || getMachine() == null || mMachine.getSelectedItemPosition() < 2)
            mAdvancedSectionSummary.setText("");
        else {
            String text = "";
            String usb = getMachine().getUsbController();
            if (usb != null) {
                text = getString(R.string.usb_controller) + ": "
                        + (usb.equals("none") ? "Default" : usb);
            }
            if (getMachine().getExtraParams() != null
                    && !getMachine().getExtraParams().equals("")) {
                if (!text.isEmpty())
                    text += ", ";
                text += getString(R.string.ExtraParams) + ": " + getMachine().getExtraParams();
            }
            mAdvancedSectionSummary.setText(text);
        }
    }

    private String appendOption(String option, String text) {

        if (text == null && option != null)
            text = option;
        else if (option != null)
            text += (", " + option);
        return text;
    }

    private void triggerUpdateSpinner(final Spinner spinner) {

        final int position = (int) spinner.getSelectedItemId();
        spinner.setSelection(0);

        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                spinner.setSelection(position);
            }
        }, 100);
    }

    private void loadMachine() {

        setUserPressed(false);
        if (getMachine() == null) {
            return;
        }
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            public void run() {
                loadMachineUI();
                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        postLoadMachineUI();
                    }
                }, 1000);
                setCPUOptions();
                getMachine().addObserver(LimboActivity.this);
            }
        });
    }

    private void postLoadMachineUI() {

        mFDAenable.setChecked(getMachine().getFdaImagePath() != null);
        mFDBenable.setChecked(getMachine().getFdbImagePath() != null);
        mCDenable.setChecked(getMachine().getCdImagePath() != null);
        mCD2enable.setChecked(getMachine().getCd2ImagePath() != null);
        mSDenable.setChecked(getMachine().getSdImagePath() != null);

        changeStatus(MachineController.getInstance().getCurrStatus());
        // A saved state keeps hardware settings locked but leaves removable
        // media editable. The old PAUSED flag is no longer written, so it must
        // not decide this any more.
        enableNonRemovableDeviceOptions(true);
        enableRemovableDeviceOptions(true);
        setUserPressed(true);
        machineLoaded = false;
        mMachine.setEnabled(!MachineController.getInstance().isRunning());
    }

    private void loadMachineUI() {
        populateMachineType(getMachine().getMachineType());
        populateCPUs(getMachine().getCpu());
        populateNetDevices(getMachine().getNetworkCard());
        SpinnerAdapter.setDiskAdapterValue(mCPUNum, getMachine().getCpuNum() + "");
        SpinnerAdapter.setDiskAdapterValue(mRamSize, getMachine().getMemory() + "");
        seMachineDriveValue(FileType.KERNEL, getMachine().getKernel());
        seMachineDriveValue(FileType.INITRD, getMachine().getInitRd());
        if (getMachine().getAppend() != null)
            mAppend.setText(getMachine().getAppend());
        else
            mAppend.setText("");

        if (getMachine().getHostFwd() != null)
            mHOSTFWD.setText(getMachine().getHostFwd());
        else
            mHOSTFWD.setText("");

        if (getMachine().getExtraParams() != null)
            mExtraParams.setText(getMachine().getExtraParams());
        else
            mExtraParams.setText("");

        // CDROM
        seMachineDriveValue(FileType.CDROM, getMachine().getCdImagePath());
        seMachineDriveValue(FileType.CDROM2, getMachine().getCd2ImagePath());

        // Floppy
        seMachineDriveValue(FileType.FDA, getMachine().getFdaImagePath());
        seMachineDriveValue(FileType.FDB, getMachine().getFdbImagePath());

        // SD Card
        seMachineDriveValue(FileType.SD, getMachine().getSdImagePath());

        // HDD
        seMachineDriveValue(FileType.HDA, getMachine().getHdaImagePath());
        seMachineDriveValue(FileType.HDB, getMachine().getHdbImagePath());
        seMachineDriveValue(FileType.HDC, getMachine().getHdcImagePath());
        seMachineDriveValue(FileType.HDD, getMachine().getHddImagePath());

        //sharedfolder
        seMachineDriveValue(FileType.SHARED_DIR, getMachine().getSharedFolderPath());

        // Advance
        SpinnerAdapter.setDiskAdapterValue(mBootDevices, getMachine().getBootDevice());
        SpinnerAdapter.setDiskAdapterValue(mBios, getMachine().getBios());
        SpinnerAdapter.setDiskAdapterValue(mNetConfig, getMachine().getNetwork());
        SpinnerAdapter.setDiskAdapterValue(mVGAConfig,
                ArchDefinitions.vgaDisplayName(fixVGAValue(getMachine().getVga())));
        setupVgaMemory(fixVGAValue(getMachine().getVga()), getMachine().getVgaMemory());
        setupVmvgaRows(fixVGAValue(getMachine().getVga()));
        SpinnerAdapter.setDiskAdapterValue(mSoundCard, getMachine().getSoundCard());
        mMicrophone.setChecked(getMachine().getMicrophone());
        SpinnerAdapter.setDiskAdapterValue(mUI, currentUiValue());
        SpinnerAdapter.setDiskAdapterValue(mMouse, fixMouseValue(getMachine().getMouse()));
        SpinnerAdapter.setDiskAdapterValue(mKeyboard, getMachine().getKeyboard());
        SpinnerAdapter.setDiskAdapterValue(mKeyboardDevice, getMachine().getKeyboardDevice());
        String usbController = getMachine().getUsbController();
        SpinnerAdapter.setDiskAdapterValue(mUsbController,
                (usbController == null || usbController.equals("none")) ? "Default" : usbController);

        // motherboard settings
        mDisableACPI.setChecked(getMachine().getDisableAcpi() == 1);
        mDisableHPET.setChecked(getMachine().getDisableHPET() == 1);
        mEnableMTTCG.setChecked(getMachine().getEnableMTTCG() == 1);
        if (mEnableHenge != null)
            mEnableHenge.setChecked(getMachine().getEnableHenge() == 1);
        if (mEnableKvm != null)
            mEnableKvm.setChecked(getMachine().getEnableKVM() == 1);
        setupVmvgaRows(getMachine().getVga());

        enableNonRemovableDeviceOptions(true);
        enableRemovableDeviceOptions(!MachineController.getInstance().isRunning());

        if (Config.enableSDLSound) {
            mSoundCard.setEnabled(getMachine().getEnableVNC() != 1 && getMachine().getPaused() == 0);
        } else
            mSoundCard.setEnabled(false);

        mMachine.setEnabled(false);
    }

    /**
     * QEMU 11 splits the old single "ati-vga" entry into its two chipsets via the
     * "model" property. Machines saved before that still carry the bare value, so
     * map it back onto the default model (Rage 128 Pro) to keep the selection.
     */
    private String fixVGAValue(String vga) {
        if (vga != null && vga.equals("ati-vga")) {
            return ArchDefinitions.ATI_VGA_DEFAULT;
        }
        // Machines created before the ARM targets switched to device models
        // carry the PC keyword "std", which the ARM list no longer offers.
        // The same adapter is called "VGA" there.
        if (vga != null && ArchDefinitions.isArm()) {
            if (vga.equals("std") || vga.equals("Default")
                    || vga.equals("qxl") || vga.equals("vmware"))
                return "VGA";
            if (vga.equals("cirrus"))
                return "cirrus-vga";
            if (vga.equals("virtio"))
                return "virtio-gpu-pci";
        }
        return vga;
    }

    private String fixMouseValue(String mouse) {
        if (mouse != null) {
            if (mouse.startsWith("usb-tablet"))
                mouse += " " + getString(R.string.fixesMouseParen);
        }
        return mouse;
    }

    private synchronized void updateSummary() {
        updateUISummary(false);
        updateCPUSummary(false);
        updateStorageSummary(false);
        updateRemovableStorageSummary(false);
        updateGraphicsSummary(false);
        updateAudioSummary(false);
        updateNetworkSummary(false);
        updateBootSummary(false);
        updateAdvancedSummary(false);
    }

    public void promptMachineName(final Activity activity) {
        final AlertDialog alertDialog;
        alertDialog = new AlertDialog.Builder(activity).create();
        alertDialog.setTitle(getString(R.string.NewMachineName));
        final EditText vmNameTextView = new EditText(activity);
        vmNameTextView.setPadding(20, 20, 20, 20);
        vmNameTextView.setEnabled(true);
        vmNameTextView.setVisibility(View.VISIBLE);
        vmNameTextView.setSingleLine();
        alertDialog.setView(vmNameTextView);
        alertDialog.setCanceledOnTouchOutside(false);
        alertDialog.setButton(DialogInterface.BUTTON_POSITIVE, getString(R.string.Create), (DialogInterface.OnClickListener) null);

        alertDialog.show();

        Button button = alertDialog.getButton(DialogInterface.BUTTON_POSITIVE);
        button.setOnClickListener(new View.OnClickListener() {
            public void onClick(View view) {
                if (vmNameTextView.getText().toString().trim().equals(""))
                    ToastUtils.toastShort(activity, getString(R.string.MachineNameCannotBeEmpty));
                else {
                    createMachine(vmNameTextView.getText().toString());
                    alertDialog.dismiss();
                }
            }
        });
        alertDialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
                imm.hideSoftInputFromWindow(vmNameTextView.getWindowToken(), 0);
            }
        });
    }

    public void promptImageName(final Activity activity, final FileType fileType) {

        final AlertDialog alertDialog;
        alertDialog = new AlertDialog.Builder(activity).create();
        alertDialog.setTitle(getString(R.string.newImage));

        LinearLayout mLayout = new LinearLayout(this);
        mLayout.setPadding(20, 20, 20, 20);
        mLayout.setOrientation(LinearLayout.VERTICAL);

        final EditText imageNameView = new EditText(activity);
        imageNameView.setEnabled(true);
        imageNameView.setVisibility(View.VISIBLE);
        imageNameView.setSingleLine();
        imageNameView.setHint(R.string.imageNameHint);
        LinearLayout.LayoutParams imageNameViewParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mLayout.addView(imageNameView, imageNameViewParams);

        /* Size is free-form now: the image is produced by the bundled qemu-img
         * binary, so any size and format works instead of the five pre-made
         * qcow2 templates Limbo used to copy. */
        LinearLayout sizeRow = new LinearLayout(this);
        sizeRow.setOrientation(LinearLayout.HORIZONTAL);

        final EditText sizeView = new EditText(activity);
        sizeView.setSingleLine();
        sizeView.setHint(R.string.imageSizeHint);
        sizeView.setInputType(InputType.TYPE_CLASS_NUMBER);
        sizeView.setText("10");
        LinearLayout.LayoutParams sizeViewParams = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        sizeRow.addView(sizeView, sizeViewParams);

        final Spinner unit = new Spinner(this);
        String[] units = {getString(R.string.unitGB), getString(R.string.unitMB)};
        ArrayAdapter<String> unitAdapter = new ArrayAdapter<>(this, R.layout.custom_spinner_item, units);
        unitAdapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
        unit.setAdapter(unitAdapter);
        sizeRow.addView(unit, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        mLayout.addView(sizeRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final Spinner format = new Spinner(this);
        /* Everything qemu-img knows how to create is compiled into the bundled
         * binary, so the list is only about what is useful on a phone. */
        final String[] formatIds = {"qcow2", "qcow", "vmdk", "vdi", "vpc", "vhdx", "qed", "parallels", "raw"};
        final String[] formatExts = {".qcow2", ".qcow", ".vmdk", ".vdi", ".vhd", ".vhdx", ".qed", ".hds", ".img"};
        String[] formatLabels = {
                "qcow2 (QEMU)",
                "qcow (QEMU, legacy)",
                "vmdk (VMware)",
                "vdi (VirtualBox)",
                "vpc / VHD (Hyper-V)",
                "vhdx (Hyper-V gen2)",
                "qed (QEMU, legacy)",
                "parallels (Parallels)",
                "raw"
        };
        ArrayAdapter<String> formatAdapter = new ArrayAdapter<>(this, R.layout.custom_spinner_item, formatLabels);
        formatAdapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
        format.setAdapter(formatAdapter);
        mLayout.addView(format, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final CheckBox prealloc = new CheckBox(this);
        prealloc.setText(R.string.preallocateMetadata);
        prealloc.setChecked(true);
        mLayout.addView(prealloc, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        format.setOnItemSelectedListener(new OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                prealloc.setEnabled("qcow2".equals(formatIds[position])
                        || "qcow".equals(formatIds[position]));
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        alertDialog.setView(mLayout);

        alertDialog.setButton(DialogInterface.BUTTON_POSITIVE, getString(R.string.Create), (DialogInterface.OnClickListener) null);
        alertDialog.setButton(DialogInterface.BUTTON_NEGATIVE, getString(R.string.ChangeDirectory), (DialogInterface.OnClickListener) null);

        alertDialog.show();

        Button positiveButton = alertDialog.getButton(AlertDialog.BUTTON_POSITIVE);
        positiveButton.setOnClickListener(new View.OnClickListener() {

            @Override
            public void onClick(View view) {
                if (LimboSettingsManager.getImagesDir(LimboActivity.this) == null) {
                    changeImagesDir();
                    return;
                }

                String image = imageNameView.getText().toString().trim();
                if (image.equals("")) {
                    ToastUtils.toastShort(activity, getString(R.string.ImageFilenameCannotBeEmpty));
                    return;
                }

                long amount;
                try {
                    amount = Long.parseLong(sizeView.getText().toString().trim());
                } catch (NumberFormatException e) {
                    ToastUtils.toastShort(activity, getString(R.string.imageSizeInvalid));
                    return;
                }

                boolean megabytes = unit.getSelectedItemPosition() == 1;
                long sizeBytes = megabytes ? amount * 1024L * 1024L
                        : amount * 1024L * 1024L * 1024L;
                if (sizeBytes < 1024L * 1024L
                        || sizeBytes > 2L * 1024L * 1024L * 1024L * 1024L) {
                    ToastUtils.toastShort(activity, getString(R.string.imageSizeTooLarge));
                    return;
                }

                String imagesDir = LimboSettingsManager.getImagesDir(LimboActivity.this);
                String imagesDirPath = imagesDir;
                if (imagesDir != null && imagesDir.startsWith("content://")) {
                    /* QEMU writes the image through the block layer, so it needs
                     * a real path, not a SAF document URI. */
                    imagesDirPath = FileUtils.getFullPathFromDocumentFilePath(imagesDir);
                }
                if (imagesDirPath == null || !imagesDirPath.startsWith("/")) {
                    ToastUtils.toastShort(activity, getString(R.string.imageDirNotLocal));
                    return;
                }

                int fmtSel = format.getSelectedItemPosition();
                String fmt = formatIds[fmtSel];
                if (!image.toLowerCase().endsWith(formatExts[fmtSel])) {
                    image += formatExts[fmtSel];
                }

                final String imagePath = imagesDirPath + "/" + image;
                if (new File(imagePath).exists()) {
                    ToastUtils.toastShort(activity, getString(R.string.imageExists));
                    return;
                }

                final String imageFormat = fmt;
                final long imageSize = sizeBytes;
                final String imageOptions = ("qcow2".equals(fmt) || "qcow".equals(fmt))
                        && prealloc.isChecked() ? "preallocation=metadata" : "";

                ToastUtils.toastShort(activity, getString(R.string.creatingImage));
                /* Creating a large image can take a while; keep the user from
                 * queueing a second one while the first is still running. */
                positiveButton.setEnabled(false);
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final String error = VMExecutor.createDiskImage(
                                imagePath, imageFormat, imageSize, imageOptions);
                        activity.runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                positiveButton.setEnabled(true);
                                if (error == null) {
                                    ToastUtils.toastShort(activity,
                                            getString(R.string.ImageCreated) + ": " + imagePath);
                                    updateDrive(fileType, imagePath);
                                    alertDialog.dismiss();
                                } else {
                                    ToastUtils.toastLong(activity,
                                            getString(R.string.imageCreateFailed, error));
                                }
                            }
                        });
                    }
                }).start();
            }
        });

        Button negativeButton = alertDialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        negativeButton.setOnClickListener(new View.OnClickListener() {

            @Override
            public void onClick(View view) {
                changeImagesDir();

            }
        });
    }

    public void changeImagesDir() {
        ToastUtils.toastLong(LimboActivity.this, getString(R.string.chooseDirToCreateImage));
        LimboFileManager.browse(LimboActivity.this, FileType.IMAGE_DIR, Config.OPEN_IMAGE_DIR_REQUEST_CODE);
    }

    public boolean onKeyDown(int keyCode, KeyEvent event) {

        if (keyCode == KeyEvent.KEYCODE_BACK) {
            moveTaskToBack(true);
            return true; // return
        }

        return false;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (resultCode == Config.SDL_QUIT_RESULT_CODE) {
            if (getParent() != null) {
                getParent().finish();
            }
            finish();
            if (MachineController.getInstance().isRunning()) {
                notifyAction(MachineAction.STOP_VM, null);
            }
        } else if (requestCode == Config.OPEN_IMPORT_FILE_REQUEST_CODE || requestCode == Config.OPEN_IMPORT_FILE_ASF_REQUEST_CODE) {
            String file;
            if (requestCode == Config.OPEN_IMPORT_FILE_ASF_REQUEST_CODE) {
                file = FileUtils.getFileUriFromIntent(this, data, false);
            } else {
                file = FileUtils.getFilePathFromIntent(this, data);
            }
            if (file != null)
                importMachines(file);
        } else if (requestCode == Config.OPEN_EXPORT_DIR_REQUEST_CODE || requestCode == Config.OPEN_EXPORT_DIR_ASF_REQUEST_CODE) {
            String exportDir;
            if (requestCode == Config.OPEN_EXPORT_DIR_ASF_REQUEST_CODE) {
                exportDir = FileUtils.getFileUriFromIntent(this, data, true);
            } else {
                exportDir = FileUtils.getDirPathFromIntent(this, data);
            }
            if (exportDir != null)
                LimboSettingsManager.setExportDir(this, exportDir);
        } else if (requestCode == Config.OPEN_IMAGE_FILE_REQUEST_CODE || requestCode == Config.OPEN_IMAGE_FILE_ASF_REQUEST_CODE) {
            String file;
            if (requestCode == Config.OPEN_IMAGE_FILE_ASF_REQUEST_CODE) {
                file = FileUtils.getFileUriFromIntent(this, data, true);
            } else {
                browseFileType = FileUtils.getFileTypeFromIntent(this, data);
                file = FileUtils.getFilePathFromIntent(this, data);
            }
            if (file != null)
                updateDrive(browseFileType, file);
        } else if (requestCode == Config.OPEN_IMAGE_DIR_REQUEST_CODE || requestCode == Config.OPEN_IMAGE_DIR_ASF_REQUEST_CODE) {
            String imageDir;
            if (requestCode == Config.OPEN_IMAGE_DIR_ASF_REQUEST_CODE) {
                imageDir = FileUtils.getFileUriFromIntent(this, data, true);
            } else {
                imageDir = FileUtils.getDirPathFromIntent(this, data);
            }
            if (imageDir != null)
                LimboSettingsManager.setImagesDir(this, imageDir);

        } else if (requestCode == Config.OPEN_SHARED_DIR_REQUEST_CODE || requestCode == Config.OPEN_SHARED_DIR_ASF_REQUEST_CODE) {
            String file;
            if (requestCode == Config.OPEN_SHARED_DIR_ASF_REQUEST_CODE) {
                file = FileUtils.getFileUriFromIntent(this, data, true);
            } else {
                browseFileType = FileUtils.getFileTypeFromIntent(this, data);
                file = FileUtils.getDirPathFromIntent(this, data);
            }
            if (file != null) {
                updateDrive(browseFileType, file);
                LimboSettingsManager.setSharedDir(this, file);
            }
        } else if (requestCode == Config.OPEN_LOG_FILE_DIR_REQUEST_CODE || requestCode == Config.OPEN_LOG_FILE_DIR_ASF_REQUEST_CODE) {
            String file;
            if (requestCode == Config.OPEN_LOG_FILE_DIR_ASF_REQUEST_CODE) {
                file = FileUtils.getFileUriFromIntent(this, data, true);
            } else {
                file = FileUtils.getDirPathFromIntent(this, data);
            }
            if (file != null) {
                FileUtils.saveLogToFile(LimboActivity.this, file);
            }
        } else if (requestCode == Config.OPEN_IMPORT_BIOS_FILE_REQUEST_CODE || requestCode == Config.OPEN_IMPORT_BIOS_FILE_ASF_REQUEST_CODE) {
            String file;
            if (requestCode == Config.OPEN_IMPORT_BIOS_FILE_ASF_REQUEST_CODE) {
                file = FileUtils.getFileUriFromIntent(this, data, false);
            } else {
                file = FileUtils.getFilePathFromIntent(this, data);
            }
            if (file != null)
                BIOSImporter.importBIOSFile(this, file);
        }
    }

    private void updateDrive(FileType fileType, String diskValue) {
        //FIXME: sometimes the array adapters try to set invalid values
        if (fileType == null || diskValue == null) {
            return;
        }
        Spinner spinner = getSpinner(fileType);
        if (!diskValue.trim().isEmpty()) {
            if (SpinnerAdapter.getPositionFromSpinner(spinner, diskValue) < 0) {
                android.widget.SpinnerAdapter adapter = spinner.getAdapter();
                if (adapter instanceof ArrayAdapter) {
                    SpinnerAdapter.addItem(spinner, diskValue);
                }
            }
            notifyAction(MachineAction.INSERT_FAV, new Object[]{fileType, diskValue});
            seMachineDriveValue(fileType, diskValue);
        }
        int res = spinner.getSelectedItemPosition();
        if (res == 1) {
            spinner.setSelection(0);
        }
    }

    private ArrayAdapter getAdapter(FileType fileType) {
        Spinner spinner = getSpinner(fileType);
        return (ArrayAdapter) spinner.getAdapter();
    }

    private Spinner getSpinner(FileType fileType) {
        if (diskMapping.containsKey(fileType))
            return diskMapping.get(fileType).spinner;
        return null;
    }

    private MachineProperty getProperty(FileType fileType) {
        if (diskMapping.containsKey(fileType))
            return diskMapping.get(fileType).colName;
        return null;
    }

    @Override
    public void onStop() {
        super.onStop();
    }

    @Override
    public void onDestroy() {
        savePendingEditText();
        // LIMBO: setupListeners() registers this Activity as OnEventListener as
        // well; leaving it in MachineController's static HashSet kept the whole
        // Activity (1.1 MB) alive forever.
        MachineController.getInstance().removeOnEventListener(this);
        MachineController.getInstance().removeOnStatusChangeListener(this);
        getMachine().deleteObserver(LimboActivity.this);
        setViewListener(null);
        super.onDestroy();
    }

    private void populateRAM() {
        String[] arraySpinner = new String[4 * 256];
        arraySpinner[0] = 4 + "";
        for (int i = 1; i < arraySpinner.length; i++) {
            arraySpinner[i] = i * 8 + "";
        }
        ArrayAdapter<String> ramAdapter = new ArrayAdapter<>(this, R.layout.custom_spinner_item, arraySpinner);
        ramAdapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
        mRamSize.setAdapter(ramAdapter);
        mRamSize.invalidate();
    }

    private void populateCPUNum() {
        String[] arraySpinner = new String[Config.MAX_CPU_NUM];
        for (int i = 0; i < arraySpinner.length; i++) {
            arraySpinner[i] = (i + 1) + "";
        }
        ArrayAdapter<String> cpuNumAdapter = new ArrayAdapter<>(this, R.layout.custom_spinner_item, arraySpinner);
        cpuNumAdapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
        mCPUNum.setAdapter(cpuNumAdapter);
        mCPUNum.invalidate();
    }

    private void populateBootDevices() {
        ArrayList<String> bootDevicesList = new ArrayList<>();
        bootDevicesList.add("Default");
        bootDevicesList.add("CDROM");
        bootDevicesList.add("Hard Disk");
        if (Config.enableEmulatedFloppy)
            bootDevicesList.add("Floppy");

        String[] arraySpinner = bootDevicesList.toArray(new String[0]);

        ArrayAdapter<String> bootDevAdapter = new ArrayAdapter<>(this, R.layout.custom_spinner_item, arraySpinner);
        bootDevAdapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
        mBootDevices.setAdapter(bootDevAdapter);
        mBootDevices.invalidate();
    }

    private void populateBios() {
        String[] arraySpinner = ArchDefinitions.getBiosValues();
        ArrayAdapter<String> biosAdapter = new ArrayAdapter<>(this, R.layout.custom_spinner_item, arraySpinner);
        biosAdapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
        mBios.setAdapter(biosAdapter);
        mBios.invalidate();
    }

    private void populateNet() {
        String[] arraySpinner = {"None", "User", "TAP"};
        ArrayAdapter<String> netAdapter = new ArrayAdapter<>(this, R.layout.custom_spinner_item, arraySpinner);
        netAdapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
        mNetConfig.setAdapter(netAdapter);
        mNetConfig.invalidate();
    }

    private void populateVGA() {
        ArrayList<String> arrList = ArchDefinitions.getVGADisplayValues(this);
        ArrayAdapter<String> vgaAdapter = new ArrayAdapter<>(this, R.layout.custom_spinner_item, arrList);
        vgaAdapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
        mVGAConfig.setAdapter(vgaAdapter);
        mVGAConfig.invalidate();
    }

    /**
     * Rebuilds the VRAM row for the selected adapter.
     *
     * <p>Adapters with a fixed amount of memory (virtio-vga hard-codes 8 MB,
     * virtio-gpu-pci has none at all) hide the row entirely instead of showing
     * a list that QEMU would reject.
     *
     * @param selectedMb value stored on the machine; 0 means "QEMU default"
     */
    private void setupVgaMemory(String vga, int selectedMb) {
        if (mVgaMem == null || mVgaMemRow == null)
            return;

        VgaMemory.Support support = VgaMemory.of(vga);
        if (support == null) {
            mVgaMem.setOnItemSelectedListener(null);
            mVgaMemRow.setVisibility(View.GONE);
            return;
        }
        mVgaMemRow.setVisibility(View.VISIBLE);

        final int[] values = support.values;
        String[] items = new String[values.length];
        for (int i = 0; i < values.length; i++)
            items[i] = String.valueOf(values[i]);

        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                R.layout.custom_spinner_item, items);
        adapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);

        int target = selectedMb;
        if (target <= 0 || !support.accepts(target))
            target = VgaMemory.defaultMb(vga);
        int index = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == target) {
                index = i;
                break;
            }
        }

        /* setAdapter/setSelection fire onItemSelected, so detach the listener
         * while rebuilding. Otherwise merely opening the settings screen would
         * turn the "QEMU default" state into an explicit value in the database. */
        mVgaMem.setOnItemSelectedListener(null);
        mVgaMem.setAdapter(adapter);
        mVgaMem.setSelection(index);
        mVgaMem.setOnItemSelectedListener(new OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parentView, View selectedItemView, int position, long id) {
                if (getMachine() == null || mVgaMem.getAdapter() == null)
                    return;
                Object item = mVgaMem.getAdapter().getItem(position);
                if (item == null)
                    return;
                try {
                    notifyFieldChange(MachineProperty.VGA_MEMORY,
                            Integer.parseInt(item.toString()));
                } catch (NumberFormatException ignored) {
                }
            }

            public void onNothingSelected(AdapterView<?> parentView) {
            }
        });
        mVgaMem.invalidate();
    }

    /**
     * Shows the Direct3D level row for the VMware SVGA 3D entry.
     *
     * <p>"vmvga,3d=off" is the SVGA II entry: 2D only, VRAM is its only
     * setting. The 3D entry ("vmvga", with an optional vgpu property) exposes
     * the emulated Direct3D level. Rebuilding the row detaches the listener
     * first: setAdapter/setSelection would otherwise fire and rewrite the
     * database merely by opening the settings screen.</p>
     */
    private void setupVmvgaRows(String vga) {
        if (mVmvgaVgpuRow == null)
            return;

        boolean vmvga3d = VmvgaOptions.isVmvga(vga) && VmvgaOptions.is3dOn(vga);
        mVmvgaVgpuRow.setVisibility(vmvga3d ? View.VISIBLE : View.GONE);
        if (mVmvgaSoftRow != null)
            mVmvgaSoftRow.setVisibility(vmvga3d ? View.VISIBLE : View.GONE);

        if (mVmvgaSoft != null) {
            mVmvgaSoft.setOnCheckedChangeListener(null);
            mVmvgaSoft.setChecked(VmvgaOptions.isSoft(vga));
            mVmvgaSoft.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                    if (getMachine() == null)
                        return;
                    notifyFieldChange(MachineProperty.VGA,
                            VmvgaOptions.setSoft(getMachine().getVga(), isChecked));
                }
            });
        }

        if (!vmvga3d)
            return;

        if (mVmvgaVgpu != null) {
            ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                    R.layout.custom_spinner_item, VmvgaOptions.VGPU_LABELS);
            adapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
            mVmvgaVgpu.setOnItemSelectedListener(null);
            mVmvgaVgpu.setAdapter(adapter);
            mVmvgaVgpu.setSelection(VmvgaOptions.vgpuIndex(VmvgaOptions.getVgpu(vga)));
            mVmvgaVgpu.setOnItemSelectedListener(new OnItemSelectedListener() {
                public void onItemSelected(AdapterView<?> parentView, View selectedItemView,
                                           int position, long id) {
                    if (getMachine() == null || position < 0
                            || position >= VmvgaOptions.VGPU_VALUES.length)
                        return;
                    notifyFieldChange(MachineProperty.VGA,
                            VmvgaOptions.setVgpu(getMachine().getVga(),
                                    VmvgaOptions.VGPU_VALUES[position]));
                }

                public void onNothingSelected(AdapterView<?> parentView) {
                }
            });
            mVmvgaVgpu.invalidate();
        }
    }

    private void populateKeyboardLayout() {
        ArrayList<String> arrList = ArchDefinitions.getKeyboardValues(this);
        ArrayAdapter<String> keyboardAdapter = new ArrayAdapter<>(this, R.layout.custom_spinner_item, arrList);
        keyboardAdapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
        mKeyboard.setAdapter(keyboardAdapter);
        mKeyboard.invalidate();
        //TODO: for now we use only English keyboard, add more layouts
        mKeyboard.setSelection(0);
    }

    private void populateKeyboardDevice() {
        ArrayList<String> arrList = ArchDefinitions.getKeyboardDeviceValues(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, R.layout.custom_spinner_item, arrList);
        adapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
        mKeyboardDevice.setAdapter(adapter);
        mKeyboardDevice.invalidate();
    }

    private void populateMouse() {
        ArrayList<String> arrList = ArchDefinitions.getMouseValues(this);
        ArrayAdapter<String> mouseAdapter = new ArrayAdapter<>(this, R.layout.custom_spinner_item, arrList);
        mouseAdapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
        mMouse.setAdapter(mouseAdapter);
        mMouse.invalidate();
    }

    private void populateUsbControllers() {
        if (mUsbController == null)
            return;
        // The UHCI pair is part of the PC southbridges (PIIX3/PIIX4) and does
        // not exist in the aarch64 build; offering it there only produced a
        // "device not found" at startup.
        String[] controllers;
        if (ArchDefinitions.isArm()) {
            controllers = new String[]{
                    "Default",
                    "pci-ohci",
                    "usb-ehci",
                    "qemu-xhci",
                    "nec-usb-xhci"
            };
        } else {
            controllers = new String[]{
                    "Default",
                    "piix3-usb-uhci",
                    "piix4-usb-uhci",
                    "pci-ohci",
                    "usb-ehci",
                    "qemu-xhci",
                    "nec-usb-xhci"
            };
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, R.layout.custom_spinner_item, controllers);
        adapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
        mUsbController.setAdapter(adapter);
        mUsbController.invalidate();
    }

    private void populateSoundcardConfig() {
        ArrayList<String> soundCards = new ArrayList<>();
        soundCards.add("None");
        soundCards.addAll(ArchDefinitions.getSoundcards(this));
        ArrayAdapter<String> sndAdapter = new ArrayAdapter<>(this, R.layout.custom_spinner_item, soundCards);
        sndAdapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
        mSoundCard.setAdapter(sndAdapter);
        mSoundCard.invalidate();
    }

    private void populateNetDevices(String nic) {
        ArrayList<String> networkCards = ArchDefinitions.getNetworkDevices(this);
        ArrayAdapter<String> nicCfgAdapter = new ArrayAdapter<>(this, R.layout.custom_spinner_item, networkCards);
        nicCfgAdapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
        mNetworkCard.setAdapter(nicCfgAdapter);
        mNetworkCard.invalidate();

        int pos = nicCfgAdapter.getPosition(nic);
        if (pos >= 0) {
            mNetworkCard.setSelection(pos);
        }
    }

    /**
     * Spinner adapter that hides the runtime suffix in machine names.
     *
     * <p>The stored name stays "{@code DOS-291}" so the two runtimes cannot
     * collide, but the user only ever sees "{@code DOS}". Everything that looks
     * a value up still goes through {@link ArrayAdapter#getItem(int)}, so the
     * real name is what reaches the database.</p>
     */
    private static final class MachineNameAdapter extends ArrayAdapter<String> {

        MachineNameAdapter(Context context, int resource, List<String> objects) {
            super(context, resource, objects);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView view = (TextView) super.getView(position, convertView, parent);
            view.setText(QemuVersions.displayName(getItem(position)));
            return view;
        }

        @Override
        public View getDropDownView(int position, View convertView, ViewGroup parent) {
            TextView view = (TextView) super.getDropDownView(position, convertView, parent);
            view.setText(QemuVersions.displayName(getItem(position)));
            return view;
        }
    }

    private void populateMachines(final String machineValue) {
        Thread thread = new Thread(new Runnable() {
            public void run() {
                final ArrayList<String> machinesList = ArchDefinitions.getMachineValues(LimboActivity.this);
                ArrayList<String> machinesDB = MachineController.getInstance().getStoredMachines();
                machinesList.addAll(machinesDB);
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    public void run() {
                        ArrayAdapter<String> machineAdapter = new MachineNameAdapter(LimboActivity.this, R.layout.custom_spinner_item, machinesList);
                        machineAdapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
                        mMachine.setAdapter(machineAdapter);
                        mMachine.invalidate();
                        if (machineValue != null)
                            SpinnerAdapter.setDiskAdapterValue(mMachine, machineValue);
                    }
                });
            }
        });
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private void seMachineDriveValue(FileType fileType, final String diskValue) {
        Spinner spinner = getSpinner(fileType);
        if (spinner != null)
            SpinnerAdapter.setDiskAdapterValue(spinner, diskValue);
    }

    private void populateCPUs(String cpu) {
        ArrayList<String> arrList = ArchDefinitions.getCpuValues(this);
        ArrayAdapter<String> cpuAdapter = new ArrayAdapter<>(this, R.layout.custom_spinner_item, arrList);
        cpuAdapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
        mCPU.setAdapter(cpuAdapter);
        mCPU.invalidate();
        int pos = cpuAdapter.getPosition(cpu);
        if (pos >= 0) {
            mCPU.setSelection(pos);
        }
    }

    private void populateMachineType(String machineType) {
        ArrayList<String> arrList = ArchDefinitions.getMachineTypeValues(this);

        ArrayAdapter<String> machineTypeAdapter = new ArrayAdapter<>(this, R.layout.custom_spinner_item, arrList);
        machineTypeAdapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
        mMachineType.setAdapter(machineTypeAdapter);

        mMachineType.invalidate();
        int pos = machineTypeAdapter.getPosition(machineType);
        mMachineType.setSelection(Math.max(pos, 0));

    }

    private void populateUI() {
        ArrayList<String> arrList = ArchDefinitions.getUIValues();
        ArrayAdapter<String> uiAdapter = new ArrayAdapter<>(this, R.layout.custom_spinner_item, arrList);
        uiAdapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
        mUI.setAdapter(uiAdapter);
        mUI.invalidate();
    }

    public void populateDiskAdapter(final Spinner spinner, final FileType fileType, final boolean createOption) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                ArrayList<String> oldHDs = MachineFilePaths.getRecentFilePaths(fileType);
                final ArrayList<String> arraySpinner = new ArrayList<>();
                arraySpinner.add("None");
                if (createOption)
                    arraySpinner.add("New");
                arraySpinner.add(getString(R.string.open));
                final int index = arraySpinner.size();
                if (oldHDs != null) {
                    for (String file : oldHDs) {
                        if (file != null) {
                            arraySpinner.add(file);
                        }
                    }
                }
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    public void run() {
                        SpinnerAdapter adapter = new SpinnerAdapter(LimboActivity.this, R.layout.custom_spinner_item, arraySpinner, index);
                        adapter.setDropDownViewResource(R.layout.custom_spinner_dropdown_item);
                        spinner.setAdapter(adapter);
                        spinner.invalidate();
                    }
                });
            }
        });
        t.start();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // 主界面已经没有菜单了；方向或字体变化后按新的 density 重铺选项页
        refreshOptionsPage();
    }

    /**
     * The Adwaita glyphs are dark grey; the action bar is the dark primary colour.
     *
     * <p>主界面不再有菜单，这个还留着是给运行中的 SDL 界面用的。</p>
     */
    static void tintMenuIcons(Menu menu) {
        for (int i = 0; i < menu.size(); i++) {
            MenuItem item = menu.getItem(i);
            Drawable icon = item.getIcon();
            if (icon != null) {
                icon = icon.mutate();
                icon.setTint(Color.WHITE);
                item.setIcon(icon);
            }
        }
    }

    private void showSettings() {
        Intent i = new Intent(this, LimboSettingsManager.class);
        startActivity(i);
    }

    /**
     * Switches the emulator runtime and restarts the app. Both QEMU builds are
     * native libraries already mapped into this process and a library cannot be
     * unloaded and replaced, so a fresh process is the only safe way to switch.
     */
    private void switchQemuVersion(final String version) {
        if (version.equals(QemuVersions.current()))
            return;
        if (MachineController.getInstance().isRunning()) {
            ToastUtils.toastShort(this, getString(R.string.qemuVersionNeedStop));
            return;
        }
        // Written synchronously: the process dies a few hundred milliseconds from
        // now and SharedPreferences.apply() could still be sitting in a queue.
        LimboSettingsManager.setQemuVersion(this, version);

        // Both QEMU builds are native libraries already mapped into this process
        // and a library cannot be unloaded and replaced, so a fresh process is the
        // only safe way to switch.
        Relaunch.restart(this);
    }

    public void promptDeleteMachine() {
        if (getMachine() == null) {
            ToastUtils.toastShort(this, getString(R.string.NoMachineSelected));
            return;
        }
        new AlertDialog.Builder(this).setTitle(getString(R.string.DeleteVM) + ": " + QemuVersions.displayName(getMachine().getName()))
                .setMessage(R.string.deleteVMWarning)
                .setPositiveButton(getString(android.R.string.yes), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        onDeleteMachine();
                    }
                }).setNegativeButton(getString(android.R.string.no), new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface dialog, int which) {
            }
        }).show();
    }

    public void promptDiscardVMState() {
        new AlertDialog.Builder(this).setTitle(R.string.discardVMState)
                .setMessage(R.string.discardVMInstructions)
                .setPositiveButton(android.R.string.yes, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        notifyFieldChange(MachineProperty.PAUSED, 0);
                        changeStatus(MachineStatus.Ready);
                        enableNonRemovableDeviceOptions(true);
                        enableRemovableDeviceOptions(true);

                    }
                }).setNegativeButton(getString(android.R.string.no), new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface dialog, int which) {
            }
        }).show();
    }

    public void onPause() {
        View currentView = getCurrentFocus();
        if (currentView instanceof EditText) {
            currentView.setFocusable(false);
        }
        super.onPause();
    }

    public void onResume() {
        super.onResume();
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                updateValues();
                if(libLoaded)
                    notifyAction(MachineAction.IGNORE_BREAKPOINT_INVALIDATION, LimboSettingsManager.getIgnoreBreakpointInvalidation(LimboActivity.this));
            }
        }, 1000);

    }

    private void updateValues() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        changeStatus(MachineController.getInstance().getCurrStatus());
                        updateRemovableDiskValues();
                        updateSummary();
                    }
                });
            }
        });
        t.start();
    }

    private void updateRemovableDiskValues() {
        if (getMachine() != null) {
            disableRemovableDiskListeners();
            updateDrive(FileType.CDROM, getMachine().getCdImagePath());
            updateDrive(FileType.FDA, getMachine().getFdaImagePath());
            updateDrive(FileType.FDB, getMachine().getFdbImagePath());
            updateDrive(FileType.SD, getMachine().getSdImagePath());
            enableRemovableDiskListeners();
        }
    }

    public boolean isLandscapeOrientation(Activity activity) {
        Display display = activity.getWindowManager().getDefaultDisplay();
        Point screenSize = new Point();
        display.getSize(screenSize);
        return screenSize.x >= screenSize.y;
    }

    @Override
    public void onMachineStatusChanged(Machine machine, MachineStatus status, Object o) {
        // The old SaveFailed/SaveCompleted notifications came from the retired
        // fd: save chain and are no longer emitted; just reflect the status.
        changeStatus(status);
    }

    @Override
    public void onEvent(Machine machine, MachineController.Event event, Object o) {
        switch (event) {
            case MachineCreateFailed:
                if (o instanceof Integer) {
                    ToastUtils.toastShort(LimboActivity.this, getString((int) o));
                } else if (o instanceof String) {
                    ToastUtils.toastShort(LimboActivity.this, (String) o);
                }
                break;
            case MachineCreated:
                machineCreated();
                break;
            case MachineLoaded:
                loadMachine();
                break;
            case MachineContinued:
                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        refreshOptionsPage();
                        changeStatus(MachineController.getInstance().getCurrStatus());
                    }
                }, 1000);
                break;
            case MachinesImported:
                onMachinesImported((ArrayList<Machine>) o);
                break;
        }
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                updateSummary();
            }
        });
    }


    private void onMachinesImported(ArrayList<Machine> machines) {
        populateAttributesUI();
        setupMiscOptions();
        setupNonRemovableDiskListeners();
        enableRemovableDiskListeners();
        updateFavAdapters();
        LimboActivityCommon.promptMachinesImported(this, machines);
    }

    private void updateFavAdapters() {
        mHDA.getAdapter().getCount();
        mHDB.getAdapter().getCount();
        mHDC.getAdapter().getCount();
        mHDD.getAdapter().getCount();
        mCD.getAdapter().getCount();
        mFDA.getAdapter().getCount();
        mFDB.getAdapter().getCount();
        mSD.getAdapter().getCount();
        mKernel.getAdapter().getCount();
        mInitrd.getAdapter().getCount();
    }

    private void addGenericOperatingSystems() {
        Config.osImages.put(getString(R.string.other), new LinksManager.LinkInfo("Other",
                getString(R.string.otherOperatingSystem),
                Config.otherOSLink,
                LinksManager.LinkType.OTHER));
                Config.osImages.put(getString(R.string.custom), new LinksManager.LinkInfo("Custom",
                getString(R.string.customOperatingSystem),
                null,
                LinksManager.LinkType.OTHER));
    }

    @Override
    public void update(Observable observable, final Object o) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Object [] params = (Object[] ) o;
                if (params[0] instanceof MachineProperty) {
                    MachineProperty property = (MachineProperty) params[0];
                    if (property == MachineProperty.UI) {
                        /*
                         * Both branches used to enable the spinner, so switching
                         * to VNC left the sound card editable until the next
                         * redraw. Reuse the shared rule instead of duplicating
                         * it: VNC has no audio channel and must lock the card.
                         */
                        enableNonRemovableDeviceOptions(true);
                    }
                }
                updateSummary();
            }
        });

    }

    public void notifyFieldChange(MachineProperty property, Object value) {
        if (viewListener != null)
            viewListener.onFieldChange(property, value);
    }

    public void notifyAction(MachineAction action, Object value) {
        if (viewListener != null)
            viewListener.onAction(action, value);
    }

    static class DiskInfo {
        public CheckBox enableCheckBox;
        public Spinner spinner;
        public MachineProperty colName;

        public DiskInfo(Spinner spinner, CheckBox enableCheckbox, MachineProperty dbColName) {
            this.spinner = spinner;
            this.enableCheckBox = enableCheckbox;
            this.colName = dbColName;
        }
    }

}

package com.max2idea.android.limbo.main;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;

/**
 * Relaunches the UI after the QEMU runtime was switched.
 *
 * <p>Both QEMU builds are native libraries that get mapped into the app process
 * on first use and cannot be swapped afterwards, so changing the runtime means
 * killing the process. A plain {@code startActivity()} from that process is
 * useless: the fresh activity is created in the very same process and dies with
 * it a moment later.</p>
 *
 * <p>This activity therefore lives in its own {@code :restart} process. The old
 * process starts it and kills itself; this process survives, waits for the old
 * pid to disappear and only then starts the launcher activity in a brand new
 * main process.</p>
 */
public class RestartActivity extends Activity {

    private static final String TAG = "Limbo:Relaunch";

    /** Pid of the process that asked for the relaunch. */
    public static final String EXTRA_OLD_PID = "oldPid";

    /** How long to wait for the old process to go away before giving up. */
    private static final long OLD_PROCESS_TIMEOUT_MS = 3000;
    private static final long POLL_INTERVAL_MS = 50;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        final int oldPid = getIntent().getIntExtra(EXTRA_OLD_PID, -1);
        final long deadline = SystemClock.uptimeMillis() + OLD_PROCESS_TIMEOUT_MS;

        waitForOldProcess(oldPid, deadline);
    }

    private void waitForOldProcess(final int pid, final long deadline) {
        boolean gone = pid <= 0 || !new File("/proc/" + pid).exists();
        if (!gone && SystemClock.uptimeMillis() < deadline) {
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    waitForOldProcess(pid, deadline);
                }
            }, POLL_INTERVAL_MS);
            return;
        }
        if (!gone)
            Log.w(TAG, "Old process " + pid + " is still alive, starting anyway");

        launchMain();
    }

    private void launchMain() {
        Intent intent = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (intent == null) {
            Log.e(TAG, "No launcher activity for " + getPackageName());
            finish();
            return;
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        finish();

        // This process only exists for the relaunch; let the system reclaim it.
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                Process.killProcess(Process.myPid());
            }
        }, 500);
    }
}

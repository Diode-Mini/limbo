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

import android.app.Activity;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;

/**
 * Restarts the whole app in a fresh process.
 *
 * <p>Some settings cannot be applied to a running process: the QEMU builds are
 * native libraries that are already mapped and cannot be swapped, and the
 * animation switch is read once at startup so the UI would otherwise mix the old
 * and new behaviour. A plain {@code startActivity()} from here is useless — the
 * new activity would be created in the very process that is about to die — so
 * the relaunch is driven from {@link RestartActivity}, which runs in its own
 * {@code :restart} process and waits for this one to disappear.</p>
 */
public final class Relaunch {

    private Relaunch() {
    }

    /**
     * Relaunches Limbo and kills the current process. Callers must have written
     * their settings with {@code commit()} beforehand: the process is gone about
     * 150ms after this returns and a queued {@code apply()} dies with it.
     */
    public static void restart(final Activity activity) {
        Intent restart = new Intent(activity, RestartActivity.class);
        restart.putExtra(RestartActivity.EXTRA_OLD_PID, Process.myPid());
        activity.startActivity(restart);
        activity.finishAffinity();

        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                Process.killProcess(Process.myPid());
            }
        }, 150);
    }
}

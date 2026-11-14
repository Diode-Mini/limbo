/*
 * Saved-VM state handling (QEMU migration stream in a standalone file).
 *
 * The old "Pause VM" feature streamed the VM state through a file descriptor
 * that had to be handed to QEMU across the process boundary, and sent a
 * "migrate" QMP command carrying the blk/inc arguments that QEMU 11 removed.
 * Both made the save fail unpredictably.  Here the state is written by QEMU
 * itself to a plain file: "migrate" with a file: URI saves, "-incoming file:"
 * restores.  Disk images are untouched, so this works with any image format
 * and with machines that have no hard disk at all.
 */
package com.max2idea.android.limbo.machine;

import android.content.Context;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Handler;
import android.os.Looper;

import com.max2idea.android.limbo.main.Config;
import com.max2idea.android.limbo.main.LimboApplication;
import com.max2idea.android.limbo.main.LimboSettingsManager;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicInteger;

public final class VmStateManager {

    private static final String LOG = "VmStateManager";
    public static final String TAG_NAME = "limbo_arc";
    private static final String STATE_FILE = "limbo_arc.state";
    private static final long SAVE_TIMEOUT_MS = 180_000L;
    private static final int SOCKET_TIMEOUT_MS = 8_000;
    private static final int POLL_INTERVAL_MS = 250;

    private VmStateManager() {
    }

    /** Absolute path of the state file for one machine. */
    public static File getStateFile(String machineName) {
        File dir = new File(LimboApplication.getMachineDir(), machineName);
        return new File(dir, STATE_FILE);
    }

    /**
     * The state file is the single source of truth: a leftover database flag
     * without a file must never make QEMU boot with -incoming and fail.
     */
    public static boolean isSaved(String machineName) {
        if (machineName == null)
            return false;
        File f = getStateFile(machineName);
        return f.isFile() && f.length() > 0;
    }

    /** Record the state in the machines table (SNAPSHOT_NAME was unused until now). */
    private static void record(String machineName, String value) {
        try {
            MachineOpenHelper db = MachineOpenHelper.getInstance();
            Machine machine = MachineController.getInstance().getMachine();
            if (db != null && machine != null)
                db.updateMachineFieldAsync(machine, MachineProperty.SNAPSHOT_NAME, value);
        } catch (Exception ignored) {
            // The file is authoritative; a failed flag write is not fatal.
        }
    }

    /**
     * Explicitly discard a saved state (file + database flag). Only used when
     * the user really wants to drop a snapshot; normal restore cleanup is done
     * by QEMU itself after the incoming stream is fully loaded.
     */
    public static void clearSaved(String machineName) {
        File f = getStateFile(machineName);
        if (f.exists())
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        record(machineName, "");
    }

    /**
     * QEMU deletes the state file itself once -incoming has been fully loaded,
     * so the SQLite flag can lag behind. Reconcile it at start time without
     * ever deleting the file from Java: deletion must stay tied to a confirmed
     * successful restore, not to a timer or the app process staying alive.
     */
    public static void reconcileFlag(String machineName) {
        if (machineName != null && !isSaved(machineName))
            record(machineName, "");
    }

    public interface SaveCallback {
        /** Called on the UI thread. error == null means success. */
        void onResult(String error);
    }

    /**
     * Save the whole VM state (RAM + devices) to the state file, then report.
     * Runs off the UI thread; QEMU's migrate is asynchronous, so this polls
     * query-migrate until the stream is really flushed before declaring success.
     */
    public static void save(Context context, String machineName, SaveCallback callback) {
        final Handler ui = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override
            public void run() {
                String error = doSave(context, machineName);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        callback.onResult(error);
                    }
                });
            }
        }, "vm-state-save").start();
    }

    private static String doSave(Context context, String machineName) {
        if (!LimboSettingsManager.getEnableQmp(context))
            return context.getString(com.limbo.emu.lib.R.string.SaveVMNeedQmp);

        File state = getStateFile(machineName);
        File dir = state.getParentFile();
        if (dir != null && !dir.exists() && !dir.mkdirs())
            return context.getString(com.limbo.emu.lib.R.string.SaveVMCannotCreateDir);
        if (state.exists() && !state.delete())
            return context.getString(com.limbo.emu.lib.R.string.SaveVMCannotDeleteOld);

        QmpSession session = new QmpSession();
        String error = null;
        try {
            session.connect();

            JSONObject reply = session.command(new JSONObject()
                    .put("execute", "migrate")
                    .put("arguments", new JSONObject().put("uri", "file:" + state.getAbsolutePath())));
            error = errorOf(reply);
            if (error == null) {
                // migrate only acknowledges the request; wait for the stream to finish.
                long deadline = System.currentTimeMillis() + SAVE_TIMEOUT_MS;
                boolean completed = false;
                while (System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(POLL_INTERVAL_MS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    JSONObject info = session.command(new JSONObject().put("execute", "query-migrate"));
                    String inner = errorOf(info);
                    if (inner != null) {
                        error = inner;
                        break;
                    }
                    JSONObject ret = info == null ? null : info.optJSONObject("return");
                    String status = ret == null ? "" : ret.optString("status", "");
                    if ("completed".equals(status)) {
                        completed = true;
                        break;
                    }
                    if ("failed".equals(status) || "cancelled".equals(status)) {
                        error = ret.optString("error-desc", status);
                        break;
                    }
                }
                if (error == null && !completed)
                    error = context.getString(com.limbo.emu.lib.R.string.SaveVMTimeout);
            }
        } catch (Exception e) {
            error = e.getMessage() == null ? e.toString() : e.getMessage();
        } finally {
            session.close();
        }

        if (error != null) {
            // Never leave a truncated stream that would poison the next boot.
            if (state.exists())
                //noinspection ResultOfMethodCallIgnored
                state.delete();
            record(machineName, "");
        } else {
            record(machineName, TAG_NAME);
        }
        return error;
    }

    private static String errorOf(JSONObject reply) {
        if (reply == null)
            return "No reply from QMP";
        JSONObject err = reply.optJSONObject("error");
        if (err != null)
            return err.optString("desc", "QMP error");
        return null;
    }

    /**
     * Minimal, self-contained QMP client. QmpClient.getResponse() calls
     * getString("return") on an object reply, which throws and then waits for
     * the socket timeout on every command, so it cannot be used for polling.
     */
    private static final class QmpSession {
        private static final AtomicInteger IDS = new AtomicInteger();
        private LocalSocket localSocket;
        private Socket tcpSocket;
        private BufferedReader reader;
        private Writer writer;

        void connect() throws Exception {
            boolean external = LimboSettingsManager.getEnableExternalQMP(
                    LimboApplication.getInstance());
            if (external) {
                tcpSocket = new Socket(Config.QMPServer, Config.QMPPort);
                tcpSocket.setSoTimeout(SOCKET_TIMEOUT_MS);
                reader = new BufferedReader(new InputStreamReader(tcpSocket.getInputStream(), "UTF-8"));
                writer = new OutputStreamWriter(tcpSocket.getOutputStream(), "UTF-8");
            } else {
                localSocket = new LocalSocket();
                localSocket.connect(new LocalSocketAddress(
                        LimboApplication.getLocalQMPSocketPath(),
                        LocalSocketAddress.Namespace.FILESYSTEM));
                localSocket.setSoTimeout(SOCKET_TIMEOUT_MS);
                reader = new BufferedReader(new InputStreamReader(localSocket.getInputStream(), "UTF-8"));
                writer = new OutputStreamWriter(localSocket.getOutputStream(), "UTF-8");
            }
            // Greeting has no id and is not a reply.
            String greeting = reader.readLine();
            if (greeting == null || !greeting.contains("\"QMP\""))
                throw new Exception("Not a QMP greeting: " + greeting);
            command(new JSONObject().put("execute", "qmp_capabilities"));
        }

        JSONObject command(JSONObject request) throws Exception {
            String id = "vmsave" + IDS.incrementAndGet();
            request.put("id", id);
            writer.write(request.toString());
            writer.write("\n");
            writer.flush();

            String line;
            while ((line = reader.readLine()) != null) {
                if (line.trim().isEmpty())
                    continue;
                JSONObject object;
                try {
                    object = new JSONObject(line);
                } catch (Exception e) {
                    continue;
                }
                if (object.has("event") || !object.has("id"))
                    continue;
                if (!id.equals(object.optString("id")))
                    continue;
                return object;
            }
            throw new Exception("QMP connection closed");
        }

        void close() {
            for (AutoCloseable c : new AutoCloseable[]{writer, reader, localSocket, tcpSocket}) {
                if (c == null)
                    continue;
                try {
                    c.close();
                } catch (Exception ignored) {
                }
            }
            writer = null;
            reader = null;
            localSocket = null;
            tcpSocket = null;
        }
    }
}

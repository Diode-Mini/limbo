/*
Copyright (C) Max Kastanas 2012

 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.

 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.

 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place, Suite 330, Boston, MA  02111-1307  USA
 *
 */
package com.max2idea.android.limbo.qmp;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.util.Log;

import com.max2idea.android.limbo.main.Config;
import com.max2idea.android.limbo.main.LimboApplication;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.Socket;

/**
 * Interactive QEMU monitor (HMP) over the QMP socket.
 *
 * <p>QEMU does not expose HMP on the QMP socket directly, but every build ships the
 * {@code human-monitor-command} QMP command which runs an HMP line in the very same
 * monitor parser that the textual console uses. That is exactly what this class
 * speaks: one persistent QMP connection, JSON request/response matched by id, no
 * terminal emulation and no second SDL window.</p>
 *
 * <p>All public methods are synchronized because a QMP socket carries a single
 * request/response stream.</p>
 */
public class HmpShell implements Closeable {

    private static final String TAG = "HmpShell";

    /** Some monitor commands (info mtree, info qtree) are slow but not this slow. */
    private static final int SOCKET_TIMEOUT_MS = 20000;

    private LocalSocket localSocket;
    private Socket tcpSocket;
    private BufferedReader reader;
    private Writer writer;
    private int requestId;
    private boolean external;

    public HmpShell() {
        this.external = isExternalQmp();
    }

    private static boolean isExternalQmp() {
        try {
            return com.max2idea.android.limbo.main.LimboSettingsManager
                    .getEnableExternalQMP(LimboApplication.getInstance());
        } catch (Exception e) {
            return false;
        }
    }

    public static String getSocketPath() {
        return LimboApplication.getLocalQMPSocketPath();
    }

    public synchronized boolean isConnected() {
        return writer != null && reader != null;
    }

    /**
     * Opens the QMP channel and negotiates capabilities. Safe to call repeatedly.
     */
    public synchronized void connect() throws IOException {
        if (isConnected())
            return;
        closeQuietly();

        if (external) {
            tcpSocket = new Socket(Config.QMPServer, Config.QMPPort);
            tcpSocket.setSoTimeout(SOCKET_TIMEOUT_MS);
            reader = new BufferedReader(new InputStreamReader(tcpSocket.getInputStream(), "UTF-8"));
            writer = new OutputStreamWriter(tcpSocket.getOutputStream(), "UTF-8");
        } else {
            localSocket = new LocalSocket();
            String path = getSocketPath();
            localSocket.connect(new LocalSocketAddress(path, LocalSocketAddress.Namespace.FILESYSTEM));
            localSocket.setSoTimeout(SOCKET_TIMEOUT_MS);
            reader = new BufferedReader(new InputStreamReader(localSocket.getInputStream(), "UTF-8"));
            writer = new OutputStreamWriter(localSocket.getOutputStream(), "UTF-8");
        }

        // Greeting: {"QMP": {"version": ...}} - it has no id and is not a reply.
        String greeting = reader.readLine();
        if (greeting == null)
            throw new IOException("QEMU closed the monitor socket");
        if (!greeting.contains("\"QMP\""))
            throw new IOException("Not a QMP greeting: " + greeting);

        JSONObject caps = new JSONObject();
        try {
            caps.put("execute", "qmp_capabilities");
            caps.put("id", "limbo-caps");
        } catch (Exception e) {
            throw new IOException(e.getMessage());
        }
        String reply = exchange(caps.toString(), "limbo-caps");
        if (reply == null)
            throw new IOException("QMP handshake failed");
    }

    /**
     * Runs one HMP command line and returns the text the monitor printed.
     *
     * @throws IOException when the socket died or the command was rejected
     */
    public synchronized String execute(String commandLine) throws IOException {
        if (!isConnected())
            connect();

        String id = "hmp" + (++requestId);
        JSONObject request = new JSONObject();
        JSONObject args = new JSONObject();
        try {
            request.put("execute", "human-monitor-command");
            args.put("command-line", commandLine);
            request.put("arguments", args);
            request.put("id", id);
        } catch (Exception e) {
            throw new IOException(e.getMessage());
        }

        String raw = exchange(request.toString(), id);
        if (raw == null)
            throw new IOException("No reply from the monitor (timeout)");
        if (raw.startsWith("ERR:"))
            throw new IOException(raw.substring(4));
        return raw;
    }

    /**
     * Sends one JSON request and waits for the matching reply.
     *
     * @return reply payload, or {@code ERR:description} for QMP errors, null on timeout
     */
    private String exchange(String json, String id) throws IOException {
        Writer w = writer;
        BufferedReader r = reader;
        if (w == null || r == null)
            throw new IOException("Monitor is not connected");

        w.write(json);
        w.write("\n");
        w.flush();

        try {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.trim().isEmpty())
                    continue;
                JSONObject object;
                try {
                    object = new JSONObject(line);
                } catch (Exception e) {
                    // QEMU can emit non JSON banners from a wedged monitor
                    Log.w(TAG, "Skipping non JSON monitor line: " + line);
                    continue;
                }
                // Async events carry no id and must not be mistaken for a reply
                if (object.has("event"))
                    continue;
                if (!object.has("id"))
                    continue;
                if (!id.equals(object.optString("id")))
                    continue;

                if (object.has("error")) {
                    JSONObject error = object.optJSONObject("error");
                    String desc = error != null ? error.optString("desc") : object.optString("error");
                    return "ERR:" + desc;
                }
                if (object.has("return"))
                    return object.optString("return", "");
                return "";
            }
        } catch (java.net.SocketTimeoutException e) {
            throw new IOException("Monitor timed out (is the VM still running?)");
        }
        throw new IOException("Monitor connection closed");
    }

    /**
     * Closes the channel without taking the command lock: a pending
     * human-monitor-command may be blocked in readLine() for up to the socket
     * timeout, and the UI thread must never wait that long. Closing the socket
     * from underneath it makes that read fail immediately instead.
     */
    public void close() {
        closeQuietly();
    }

    private void closeQuietly() {
        BufferedReader r = reader;
        Writer w = writer;
        LocalSocket ls = localSocket;
        Socket ts = tcpSocket;
        reader = null;
        writer = null;
        localSocket = null;
        tcpSocket = null;

        try {
            if (r != null) r.close();
        } catch (Exception ignored) {
        }
        try {
            if (w != null) w.close();
        } catch (Exception ignored) {
        }
        try {
            if (ls != null) ls.close();
        } catch (Exception ignored) {
        }
        try {
            if (ts != null) ts.close();
        } catch (Exception ignored) {
        }
    }
}

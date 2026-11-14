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
package com.max2idea.android.limbo.main;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;

import com.limbo.emu.lib.R;
import com.max2idea.android.limbo.qmp.HmpShell;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A plain terminal for the running QEMU.
 *
 * <p>Commands go through QMP's {@code human-monitor-command}, so what you see is
 * QEMU's own HMP output. The window is deliberately bare: one scrollback area and
 * one prompt line, no buttons, no colours beyond a muted grey and a dim red for
 * errors.</p>
 */
public class MonitorDialog extends Dialog {

    private static final int MAX_OUTPUT_CHARS = 64000;

    private static final int COLOR_TEXT = 0xFFCFCFCF;
    private static final int COLOR_DIM = 0xFF6E6E6E;
    private static final int COLOR_ERROR = 0xFFB08A8A;

    private final HmpShell shell;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<String> history = new ArrayList<>();

    private ExecutorService executor = Executors.newSingleThreadExecutor();
    private final SpannableStringBuilder buffer = new SpannableStringBuilder();
    private TextView output;
    private EditText input;
    private ScrollView scroll;
    private int historyPos;
    private boolean busy;

    public MonitorDialog(Context context, HmpShell shell) {
        super(context);
        this.shell = shell;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setContentView(R.layout.dialog_monitor);

        Window window = getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            // A floating window, not a takeover: roughly the footprint of the
            // mouse / refresh rate dialogs so the VM stays visible around it.
            window.setLayout(windowWidth(), windowHeight());
            window.setGravity(Gravity.CENTER);
            // The IME is opened explicitly in focusInput(); letting the window
            // also request it leads to the keyboard fighting the layout.
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED);
        }

        // A Dialog instance can be shown again after dismiss(), but this one is
        // not reusable: onStop() shuts the executor down and closes the socket.
        // Rebuild both here so a second open still accepts commands.
        if (executor == null || executor.isShutdown())
            executor = Executors.newSingleThreadExecutor();
        busy = false;

        output = findViewById(R.id.hmpOutput);
        input = findViewById(R.id.hmpInput);
        scroll = findViewById(R.id.hmpScroll);

        output.setTypeface(Typeface.MONOSPACE);
        input.setTypeface(Typeface.MONOSPACE);

        input.setRawInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setSingleLine(true);
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEND
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        && event.getAction() == KeyEvent.ACTION_DOWN)) {
                    submit();
                    return true;
                }
                return false;
            }
        });
        // Hardware keyboards: up/down walk the history instead of moving the caret.
        input.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (event.getAction() != KeyEvent.ACTION_DOWN)
                    return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    recallHistory(-1);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    recallHistory(1);
                    return true;
                }
                return false;
            }
        });

        findViewById(R.id.hmpClose).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });
        // Every region of the terminal must bring the keyboard back, including
        // the empty space below the prompt (the ScrollView child is stretched by
        // fillViewport, so taps there used to land on a non-clickable LinearLayout
        // and were swallowed).  One shared listener keeps tap behaviour identical
        // wherever the user touches.
        View.OnClickListener refocus = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                focusInput();
            }
        };
        scroll.setOnClickListener(refocus);
        output.setOnClickListener(refocus);
        findViewById(R.id.hmpWindow).setOnClickListener(refocus);
        findViewById(R.id.hmpContent).setOnClickListener(refocus);
        findViewById(R.id.hmpPrompt).setOnClickListener(refocus);

        appendLine("hmp " + HmpShell.getSocketPath(), COLOR_DIM);
        runCommand("info status");
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getContext().getResources().getDisplayMetrics()));
    }

    /** A phone-sized card: never wider than 400dp, never taller than half the screen. */
    private int windowWidth() {
        DisplayMetrics dm = getContext().getResources().getDisplayMetrics();
        return Math.min((int) (dm.widthPixels * 0.88f), dp(400));
    }

    private int windowHeight() {
        DisplayMetrics dm = getContext().getResources().getDisplayMetrics();
        int half = (int) (dm.heightPixels * 0.46f);
        return Math.max(dp(220), Math.min(half, dp(320)));
    }

    private void focusInput() {
        if (input == null)
            return;
        // The window deliberately stays SOFT_INPUT_STATE_UNSPECIFIED (set in
        // onCreate): re-requesting ALWAYS_VISIBLE on every tap made the window
        // re-layout and fight the IME, which showed up as a caret that vanished
        // on the first tap and a keyboard that only appeared on the second.
        // Only focus + an explicit showSoftInput are needed here.
        input.setShowSoftInputOnFocus(true);
        // Never clearFocus() here: dropping and re-taking focus is what made the
        // caret vanish on the first tap and required a second tap to get the IME
        // back.  A field that already has focus only needs the IME re-shown.
        boolean hadFocus = input.hasFocus();
        if (!hadFocus)
            input.requestFocus();
        input.setSelection(input.getText() == null ? 0 : input.getText().length());
        InputMethodManager imm = (InputMethodManager) getContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            // SHOW_FORCED bypasses the "the user hid the keyboard on purpose"
            // heuristic that swallows SHOW_IMPLICIT after the back key.
            imm.showSoftInput(input, InputMethodManager.SHOW_FORCED);
        }
    }

    private void submit() {
        if (busy)
            return;
        Editable editable = input.getText();
        String text = editable == null ? "" : editable.toString().trim();
        input.setText("");
        if (TextUtils.isEmpty(text))
            return;
        if (text.equals("clear") || text.equals("cls")) {
            buffer.clear();
            output.setText("");
            return;
        }
        runCommand(text);
    }

    private void runCommand(final String command) {
        execute(command);
    }

    private void execute(final String command) {
        busy = true;
        // Echo the way a shell does it: dim prompt, normal command text.
        appendSpans("(qemu) ", COLOR_DIM, command, COLOR_TEXT);
        history.add(command);
        historyPos = history.size();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                String result;
                int color = COLOR_TEXT;
                try {
                    String out = shell.execute(command);
                    result = out == null ? "" : out.replace("\r\n", "\n").replace('\r', '\n');
                    if (result.endsWith("\n"))
                        result = result.substring(0, result.length() - 1);
                    if (result.startsWith("unknown command")
                            || result.startsWith("invalid ")
                            || result.startsWith("unknown ")
                            || result.startsWith("Try ")) {
                        color = COLOR_ERROR;
                    }
                } catch (Exception e) {
                    String message = e.getMessage() == null ? "" : e.getMessage();
                    if (message.contains("No such file")
                            || message.contains("Connection refused")
                            || message.contains("ENOENT")) {
                        result = getContext().getString(R.string.hmpNoQmp, HmpShell.getSocketPath());
                    } else {
                        result = "error: " + message;
                    }
                    color = COLOR_ERROR;
                }
                final String text = result;
                final int textColor = color;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!text.isEmpty())
                            appendLine(text, textColor);
                        busy = false;
                    }
                });
            }
        });
    }

    private void appendLine(String line, int color) {
        appendSpans(line, color, null, 0);
    }

    /** Appends one or two coloured runs on a new line, then scrolls to the bottom. */
    private void appendSpans(String first, int firstColor, String second, int secondColor) {
        if (buffer.length() > 0)
            buffer.append('\n');
        int start = buffer.length();
        buffer.append(first == null ? "" : first);
        buffer.setSpan(new ForegroundColorSpan(firstColor), start, buffer.length(),
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (second != null) {
            int start2 = buffer.length();
            buffer.append(second);
            if (secondColor != 0)
                buffer.setSpan(new ForegroundColorSpan(secondColor), start2, buffer.length(),
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (buffer.length() > MAX_OUTPUT_CHARS) {
            CharSequence tail = buffer.subSequence(buffer.length() - MAX_OUTPUT_CHARS / 2,
                    buffer.length());
            buffer.clear();
            buffer.append(tail);
        }
        output.setText(buffer);
        scroll.post(new Runnable() {
            @Override
            public void run() {
                scroll.fullScroll(View.FOCUS_DOWN);
            }
        });
    }

    private void recallHistory(int direction) {
        if (history.isEmpty())
            return;
        historyPos += direction;
        if (historyPos < 0)
            historyPos = 0;
        if (historyPos > history.size())
            historyPos = history.size();
        if (historyPos == history.size()) {
            input.setText("");
            return;
        }
        String command = history.get(historyPos);
        input.setText(command);
        input.setSelection(command.length());
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (executor == null || executor.isShutdown())
            executor = Executors.newSingleThreadExecutor();
        input.postDelayed(new Runnable() {
            @Override
            public void run() {
                focusInput();
            }
        }, 120);
    }
    @Override
    public void dismiss() {
        InputMethodManager imm = (InputMethodManager) getContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && input != null)
            imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        super.dismiss();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (executor != null)
            executor.shutdownNow();
        // The socket is cheap to reopen and QEMU may have been restarted while
        // this dialog was away, so never keep a stale connection alive.
        shell.close();
    }
}

package dev.linoid.core;

import static dev.linoid.core.Ui.*;

import android.annotation.SuppressLint;
import android.net.Uri;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Locale;

final class TerminalPane {
    private static final Uri ORIGIN = Uri.parse("https://terminal.linoid.invalid");
    private final MainActivity app;
    private final CoreService core;
    private final Ui ui;
    private final TextView status;
    private final TextView start;
    private final WebView web;
    private WebMessagePort port;
    private Session session;
    private long cursor;
    private boolean loaded, closed;
    private TextView ctrl, alt;

    @SuppressLint("SetJavaScriptEnabled")
    TerminalPane(MainActivity app, LinearLayout panel) {
        this.app = app;
        ui = app.ui;
        core = app.core;
        panel.setBackgroundColor(NIGHT);
        LinearLayout bar = ui.row();
        ui.pad(bar, 12, 5);
        bar.setBackgroundColor(0xff1c3041);
        status = ui.text(bar, "", 13, MINT, true);
        ui.expand(status);
        start = ui.button(bar, "Start", MINT, INK, app::toggle);
        TextView keyboard = ui.text(bar, "Keyboard", 13, WHITE, true);
        ui.pad(keyboard, 10, 8);
        ui.click(keyboard, this::toggleKeyboard);
        panel.addView(bar);
        web = new WebView(app) {
            @Override public InputConnection onCreateInputConnection(EditorInfo info) {
                InputConnection connection = super.onCreateInputConnection(info);
                info.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
                info.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                        | EditorInfo.IME_ACTION_NONE;
                return connection;
            }
        };
        web.setBackgroundColor(NIGHT);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setBlockNetworkLoads(true);
        web.getSettings().setJavaScriptEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true;
            }

            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                String path = url.getPath();
                if (url.toString().startsWith(ORIGIN + "/") && path != null
                        && path.matches("/[a-z-]+\\.(html|js|css)")) {
                    String type = path.endsWith(".html") ? "text/html" : path.endsWith(".js") ? "text/javascript" : "text/css";
                    try {
                        return new WebResourceResponse(type, "UTF-8", app.getAssets().open("terminal" + path));
                    } catch (IOException ignored) {
                        return missing();
                    }
                }
                return missing();
            }

            @Override public void onPageFinished(WebView view, String url) {
                if (closed || port != null || !url.equals(ORIGIN + "/index.html")) return;
                WebMessagePort[] ports = web.createWebMessageChannel();
                port = ports[0];
                port.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
                    @Override public void onMessage(WebMessagePort channel, WebMessage message) {
                        if (!closed) receive(message.getData());
                    }
                });
                String config = "{\"font\":" + app.prefs.getInt("font", 14)
                        + ",\"lines\":" + app.prefs.getInt("lines", 2000) + "}";
                web.postWebMessage(new WebMessage(config, new WebMessagePort[]{ports[1]}), ORIGIN);
            }
        });
        panel.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        if (app.prefs.getBoolean("keys", true)) shortcuts(panel);
        web.loadUrl(ORIGIN + "/index.html");
    }

    private static WebResourceResponse missing() {
        return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
    }

    private void receive(String data) {
        if (data == null || data.isEmpty()) return;
        if (data.equals("ready")) {
            loaded = true;
            refresh();
            if (app.prefs.getBoolean("keyboard", true)) web.postDelayed(this::showKeyboard, 200);
        } else if (data.startsWith("I")) input(data.substring(1));
        else if (data.matches("W[0-9]{1,4} [0-9]{1,4}")) core.send(data);
    }

    private void toggleKeyboard() {
        var insets = web.getRootWindowInsets();
        if (insets != null && insets.isVisible(WindowInsets.Type.ime())) {
            app.getWindow().getInsetsController().hide(WindowInsets.Type.ime());
        } else showKeyboard();
    }

    private void showKeyboard() {
        if (closed || !loaded) return;
        web.requestFocus();
        port.postMessage(new WebMessage("F"));
        app.getSystemService(InputMethodManager.class).showSoftInput(web, InputMethodManager.SHOW_IMPLICIT);
    }

    private void shortcuts(LinearLayout panel) {
        LinearLayout keys = ui.column();
        keys.setBackgroundColor(0xff17293a);
        ui.pad(keys, 3, 3);
        panel.addView(keys);
        LinearLayout top = ui.row(), bottom = ui.row();
        keys.addView(top);
        keys.addView(bottom);
        key(top, "Esc", "\033");
        key(top, "Tab", "\t");
        key(top, "Home", "\033[H");
        key(top, "\u2191", "\033[A");
        key(top, "End", "\033[F");
        key(top, "PgUp", "\033[5~");
        key(top, "^C", "\003");
        ctrl = key(bottom, "Ctrl", null);
        alt = key(bottom, "Alt", null);
        key(bottom, "\u2190", "\033[D");
        key(bottom, "\u2193", "\033[B");
        key(bottom, "\u2192", "\033[C");
        key(bottom, "PgDn", "\033[6~");
        key(bottom, "Del", "\033[3~");
    }

    private TextView key(LinearLayout parent, String label, String value) {
        TextView key = ui.text(parent, label, 13, WHITE, true);
        key.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(0, ui.dp(38), 1);
        layout.setMargins(ui.dp(2), ui.dp(2), ui.dp(2), ui.dp(2));
        key.setLayoutParams(layout);
        select(key, false);
        ui.click(key, () -> {
            if (value == null) select(key, !key.isSelected());
            else input(value);
        });
        return key;
    }

    private void select(TextView key, boolean on) {
        key.setSelected(on);
        key.setBackground(ui.fill(on ? MINT : 0xff294054, 8));
        key.setTextColor(on ? INK : WHITE);
    }

    private void input(String keys) {
        if (session == null || keys.isEmpty()) return;
        if (ctrl != null && ctrl.isSelected()) {
            if (keys.length() == 1) keys = String.valueOf((char) (keys.toUpperCase(Locale.ROOT).charAt(0) & 31));
            select(ctrl, false);
        }
        if (alt != null && alt.isSelected()) {
            keys = "\033" + keys;
            select(alt, false);
        }
        core.input(keys);
    }

    void refresh() {
        update(status, core.running() ? "Bash  /  PTY " + core.session.shell : core.status);
        start.setVisibility(core.mode == null ? View.VISIBLE : View.GONE);
        if (!loaded || closed || session == core.session) return;
        if (session != null) session.listener = null;
        session = core.session;
        if (session != null) {
            session.listener = this::schedule;
            var first = session.since(0);
            cursor = first == null ? 0 : first.end();
            port.postMessage(new WebMessage("R" + (first == null ? "" : first.text())));
        }
    }

    private void schedule() { web.postOnAnimation(flush); }

    private final Runnable flush = this::drain;

    private void drain() {
        if (closed || session == null) return;
        web.removeCallbacks(flush);
        var chunk = session.since(cursor);
        if (chunk != null) {
            cursor = chunk.end();
            port.postMessage(new WebMessage("O" + chunk.text()));
        }
    }

    void release() {
        closed = true;
        if (session != null) session.listener = null;
        if (port != null) port.close();
        web.removeCallbacks(flush);
        app.getWindow().getInsetsController().hide(WindowInsets.Type.ime());
        ((LinearLayout) web.getParent()).removeView(web);
        web.destroy();
    }
}

package dev.linoid.core;

import static dev.linoid.core.Ui.*;

import android.annotation.SuppressLint;
import android.net.Uri;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Locale;

final class TerminalPane {
    static final int MIN_FONT = 6, DEFAULT_FONT = 14, MAX_FONT = 24;
    private static final Uri ORIGIN = Uri.parse("https://terminal.linoid.invalid");
    private final MainActivity app;
    private final CoreService core;
    private final Ui ui;
    private final LinearLayout inactive;
    private final LinearLayout keys;
    private final HorizontalScrollView keyStrip;
    private final TextView title;
    private final TextView status;
    private final TextView start;
    private final WebView web;
    private WebMessagePort port;
    private Session session;
    private long cursor;
    private boolean loaded, closed;
    private TextView ctrl, alt;
    private PopupWindow options;
    private TextView dimensions;
    private String grid = "";

    @SuppressLint("SetJavaScriptEnabled")
    TerminalPane(MainActivity app, LinearLayout panel, LinearLayout header, TextView title) {
        this.app = app;
        this.title = title;
        ui = app.ui;
        core = app.core;
        panel.setBackgroundColor(NIGHT);
        inactive = ui.row();
        ui.pad(inactive, 12, 5);
        status = ui.text(inactive, "", 13, MINT, true);
        ui.expand(status);
        start = ui.button(inactive, "Start", MINT, INK, app::toggle);
        panel.addView(inactive);
        web = new WebView(app) {
            @Override public InputConnection onCreateInputConnection(EditorInfo info) {
                InputConnection connection = super.onCreateInputConnection(info);
                info.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
                info.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN
                        | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                        | EditorInfo.IME_ACTION_NONE;
                return connection;
            }
        };
        web.setBackgroundColor(NIGHT);
        // Android 10's original Chromium renderer can drop rows during GPU font rasterization.
        var provider = WebView.getCurrentWebViewPackage();
        if (provider != null && provider.versionName != null && provider.versionName.startsWith("74.")) {
            web.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        }
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setBlockNetworkLoads(true);
        web.getSettings().setMinimumFontSize(MIN_FONT);
        web.getSettings().setMinimumLogicalFontSize(MIN_FONT);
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
                String config = "{\"font\":" + app.prefs.getInt("font", DEFAULT_FONT)
                        + ",\"lines\":" + app.prefs.getInt("lines", 2000) + "}";
                web.postWebMessage(new WebMessage(config, new WebMessagePort[]{ports[1]}), ORIGIN);
            }
        });
        panel.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        keyStrip = new HorizontalScrollView(app);
        keyStrip.setHorizontalScrollBarEnabled(false);
        keyStrip.setFillViewport(true);
        header.addView(keyStrip, header.indexOfChild(title) + 1, new LinearLayout.LayoutParams(0, -2, 1));
        keys = ui.column();
        shortcuts(panel);
        showShortcuts(app.prefs.getBoolean("keys", true));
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
        else if (data.matches("W[0-9]{1,4} [0-9]{1,4}")) {
            core.send(data);
            String[] size = data.substring(1).split(" ");
            grid = size[1] + " cols / " + size[0] + " rows";
            if (dimensions != null) update(dimensions, grid);
        }
    }

    void toggleKeyboard() {
        var insets = ViewCompat.getRootWindowInsets(web);
        if (insets != null && insets.isVisible(WindowInsetsCompat.Type.ime())) {
            app.hideKeyboard();
        } else showKeyboard();
    }

    void displayOptions(View anchor) {
        if (options != null && options.isShowing()) {
            options.dismiss();
            return;
        }
        LinearLayout content = ui.column();
        ui.pad(content, 12, 12);
        content.setBackground(ui.fill(0xff1b2532, 16));
        LinearLayout sizes = ui.row();
        content.addView(sizes);
        LinearLayout info = ui.column();
        sizes.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        TextView value = ui.text(info, "", 16, WHITE, true);
        ui.space(info, 3);
        dimensions = ui.text(info, grid, 12, 0xffb6c6d8, false);
        changeSize(value, 0);
        ui.button(sizes, "A-", 0xff324255, WHITE, () -> changeSize(value, -1))
                .setContentDescription("Smaller text");
        ui.space(sizes, 6);
        ui.button(sizes, "A+", 0xff324255, WHITE, () -> changeSize(value, 1))
                .setContentDescription("Larger text");
        ui.space(content, 8);
        boolean visible = keys.getVisibility() == View.VISIBLE;
        TextView toggle = ui.button(content, visible ? "Hide extra keys" : "Show extra keys",
                0xff253343, MINT, () -> {
                    select(ctrl, false);
                    select(alt, false);
                    showShortcuts(!visible);
                    app.prefs.edit().putBoolean("keys", !visible).apply();
                    options.dismiss();
                });
        toggle.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        options = new PopupWindow(content, ui.dp(264), -2, true);
        options.setOnDismissListener(() -> dimensions = null);
        options.setBackgroundDrawable(ui.fill(0xff1b2532, 16));
        options.setElevation(ui.dp(12));
        options.setOutsideTouchable(true);
        options.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
        options.showAsDropDown(anchor, -ui.dp(8), 0, Gravity.END);
    }

    private void changeSize(TextView label, int delta) {
        int size = Math.max(MIN_FONT, Math.min(MAX_FONT, app.prefs.getInt("font", DEFAULT_FONT) + delta));
        update(label, size + " px");
        if (delta == 0) return;
        app.prefs.edit().putInt("font", size).apply();
        if (loaded) port.postMessage(new WebMessage("S" + size));
    }

    private void showKeyboard() {
        if (closed || !loaded) return;
        web.requestFocus();
        port.postMessage(new WebMessage("F"));
        app.getSystemService(InputMethodManager.class).showSoftInput(web, InputMethodManager.SHOW_IMPLICIT);
    }

    private void showShortcuts(boolean show) {
        keys.setVisibility(show ? View.VISIBLE : View.GONE);
        boolean inHeader = show && keys.getParent() == keyStrip;
        keyStrip.setVisibility(inHeader ? View.VISIBLE : View.GONE);
        title.setVisibility(inHeader ? View.GONE : View.VISIBLE);
    }

    private void shortcuts(LinearLayout panel) {
        keys.setBackgroundColor(NIGHT);
        ui.pad(keys, 3, 3);
        panel.addView(keys);
        LinearLayout top = ui.row(), bottom = ui.row();
        keys.addView(top);
        keys.addView(bottom);
        // Reparent after layout so the WebView is measured again without the old row.
        Runnable arrange = () -> {
            if (closed) return;
            boolean wide = panel.getWidth() >= ui.dp(640);
            if (wide != (keys.getOrientation() == LinearLayout.HORIZONTAL)) {
                keys.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
                for (LinearLayout row : new LinearLayout[]{top, bottom}) {
                    row.setLayoutParams(new LinearLayout.LayoutParams(wide ? 0 : -1, -2, wide ? 1 : 0));
                }
            }
            // Some landscape IMEs leave less space than the shortcut row itself.
            boolean compact = wide && panel.getHeight() < ui.dp(144);
            if (compact == (keys.getParent() == keyStrip)) return;
            keys.setMinimumWidth(compact ? ui.dp(14 * 36 + 6) : 0);
            if (compact) {
                panel.removeView(keys);
                keyStrip.addView(keys, -2, -2);
            } else {
                keyStrip.removeView(keys);
                panel.addView(keys, -1, -2);
            }
            showShortcuts(keys.getVisibility() == View.VISIBLE);
        };
        panel.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> panel.post(arrange));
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
        key.setMaxLines(1);
        key.setAutoSizeTextTypeUniformWithConfiguration(10, 13, 1, TypedValue.COMPLEX_UNIT_SP);
        key.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(0, ui.dp(35), 1);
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
        key.setBackground(ui.fill(on ? MINT : 0xff1c2734, 8));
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
        inactive.setVisibility(core.running() ? View.GONE : View.VISIBLE);
        if (!core.running()) update(status, core.status);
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
        if (options != null) options.dismiss();
        if (session != null) session.listener = null;
        if (port != null) port.close();
        web.removeCallbacks(flush);
        app.hideKeyboard();
        ((LinearLayout) web.getParent()).removeView(web);
        web.destroy();
    }
}

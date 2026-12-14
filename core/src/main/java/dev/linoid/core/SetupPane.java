package dev.linoid.core;

import static dev.linoid.core.Ui.*;

import android.os.Build;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Switch;
import android.widget.TextView;

final class SetupPane {
    private final MainActivity app;
    private final CoreService core;
    private final EditText username;
    private final TextView start, kernel, image, message;
    private final ProgressBar progress;
    private final Switch strict;
    private boolean requested;

    SetupPane(MainActivity app, LinearLayout body) {
        this.app = app;
        core = app.core;
        Ui ui = app.ui;
        ui.space(body, 14);
        LinearLayout brand = ui.row();
        ui.icon(brand, Icon.TERMINAL, MINT, 40).setBackground(ui.fill(INK, 13));
        ui.space(brand, 11);
        ui.expand(ui.text(brand, "Linoid Core", 19, INK, true));
        ui.text(brand, app.accessStep ? "2 / 2" : "1 / 2", 15, TEAL, true);
        body.addView(brand);
        ui.space(body, 22);
        if (app.accessStep) {
            ui.text(body, "Android access", 28, INK, true);
            ui.space(body, 6);
            ui.text(body, "Choose how " + app.draft + " uses Android. Optional access can be skipped.", 15, SUB, false);
            app.access = new AndroidAccess(app, body);
            username = null;
            kernel = image = null;
            strict = null;
        } else {
            username = profile(body, ui);
            LinearLayout device = ui.card(body);
            ui.text(device, "Android " + Build.VERSION.RELEASE + "   /   " + Build.SUPPORTED_ABIS[0], 16, INK, true);
            ui.space(device, 8);
            kernel = ui.text(device, "Checking kernel capabilities...", 14, SUB, false);
            ui.space(device, 8);
            image = ui.text(device, "", 14, TEAL, true);
            strict = new Switch(app);
            strict.setText(R.string.strict);
            strict.setChecked(app.prefs.getBoolean("strict", false));
            strict.setOnCheckedChangeListener((v, checked) -> {
                app.prefs.edit().putBoolean("strict", checked).apply();
                refresh();
            });
            device.addView(strict, -1, ui.dp(46));
        }
        progress = new ProgressBar(app, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        body.addView(progress, -1, ui.dp(8));
        message = ui.text(body, "", 14, RED, false);
        start = ui.button(body, "", INK, MINT, this::submit);
        start.setLayoutParams(new LinearLayout.LayoutParams(-1, ui.dp(52)));
        if (app.accessStep) {
            ui.space(body, 4);
            ui.button(body, "Back to profile", PAPER, TEAL, () -> {
                if (core.mode == null) {
                    app.accessStep = false;
                    app.render();
                }
            });
        }
        requested = core.mode != null;
        app.refresh = this::refresh;
    }

    private EditText profile(LinearLayout body, Ui ui) {
        ui.text(body, "Set up Fedora", 30, INK, true);
        ui.space(body, 6);
        ui.text(body, "Fedora 44 Minimal is included. No download, Android root or kernel changes are needed.", 15, SUB, false);
        ui.space(body, 18);
        LinearLayout profile = ui.card(body);
        ui.text(profile, "Linux username", 15, INK, true);
        ui.space(profile, 8);
        EditText username = new EditText(app);
        username.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        username.setSingleLine();
        username.setImeOptions(EditorInfo.IME_ACTION_DONE);
        username.setHint("e.g. sam");
        username.setTextColor(INK);
        username.setTextSize(17);
        username.setBackground(ui.fill(PAPER, 12));
        ui.pad(username, 13, 12);
        profile.addView(username, -1, -2);
        ui.space(profile, 8);
        TextView home = ui.text(profile, "", 14, TEAL, true);
        username.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable value) {
                app.draft = value.toString();
                update(home, "/home/" + (value.length() == 0 ? "<username>" : value));
            }
        });
        username.setText(app.draft);
        username.setSelection(username.length());
        ui.space(profile, 6);
        ui.text(profile, "This profile sets your prompt and home, not your Android UID. Profiles share files and permissions.", 13, SUB, false);
        return username;
    }

    private void submit() {
        try {
            Profile profile = new Profile(app.draft);
            app.getWindow().getInsetsController().hide(WindowInsets.Type.ime());
            if (!app.accessStep) {
                app.accessStep = true;
                app.render();
                return;
            }
            requested = true;
            start.setEnabled(false);
            app.start(profile.name());
        } catch (IllegalArgumentException e) {
            username.setError(e.getMessage());
            username.requestFocus();
        }
    }

    private void refresh() {
        if (core.running() && !core.username().isEmpty()) {
            app.completeSetup();
            return;
        }
        boolean active = core.mode != null;
        boolean supported = core.report != null && core.report.probe().supported();
        boolean blocked = app.prefs.getBoolean("strict", false) && !supported;
        if (kernel != null && core.report != null) {
            update(kernel, supported ? "Isolation available for testing. Startup verifies filesystem access."
                    : "Compatibility mode  /  " + core.report.probe().reason()
                            + ". Only run trusted commands.");
        }
        if (image != null) update(image, core.fedora.installed() ? "Fedora files ready" : "Fedora will be unpacked on this device");
        progress.setVisibility(active ? View.VISIBLE : View.GONE);
        if (strict != null) strict.setEnabled(!active);
        if (username != null) username.setEnabled(!active);
        start.setEnabled(!active && !blocked && core.report != null && (app.access == null || app.access.ready()));
        start.setAlpha(start.isEnabled() ? 1 : 0.6f);
        update(start, active ? core.status : app.accessStep ? "Set up and start" : "Continue");
        String error = blocked && core.report != null ? "Isolation is unavailable on this kernel."
                : requested && !active ? core.status : "";
        update(message, error);
        message.setVisibility(error.isEmpty() ? View.GONE : View.VISIBLE);
    }
}

package dev.linoid.core;

import static dev.linoid.core.Ui.*;

import android.view.View;
import android.widget.LinearLayout;
import android.widget.Switch;

import java.util.LinkedHashMap;
import java.util.Map;

final class SessionsPane {
    SessionsPane(MainActivity app, LinearLayout body) {
        Ui ui = app.ui;
        CoreService core = app.core;
        GraphicsSession graphics = core.graphics;
        var terminal = ui.line(ui.group(body));
        ui.icon(terminal, Icon.TERMINAL, TEAL, 22);
        ui.space(terminal, 12);
        ui.expand(ui.text(terminal, "Terminal", 16, INK, true));
        var shell = ui.text(terminal, "", 14, SUB, false);
        ui.space(terminal, 8);
        ui.icon(terminal, Icon.NEXT, SUB, 16);
        ui.click(terminal, () -> app.navigate(core.running() ? MainActivity.Page.TERMINAL : MainActivity.Page.OVERVIEW));
        var card = ui.group(body);
        var row = ui.line(card);
        ui.icon(row, Icon.SESSIONS, TEAL, 22);
        ui.space(row, 12);
        var labels = ui.column();
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        ui.text(labels, "Wayland", 16, INK, true);
        var state = ui.text(labels, "", 14, SUB, false);
        var power = ui.button(row, "", INK, WHITE, () -> {
            if (graphics.active()) graphics.stop();
            else graphics.start();
        });
        Switch toggle = new Switch(app);
        toggle.setText(R.string.start_graphics);
        toggle.setTextColor(INK);
        toggle.setChecked(graphics.autostart());
        toggle.setOnCheckedChangeListener((view, enabled) -> graphics.autostart(enabled));
        var startup = ui.column();
        card.addView(startup);
        ui.pad(startup, 14, 2);
        startup.addView(toggle, -1, ui.dp(48));
        var audio = ui.group(body);
        var output = ui.line(audio);
        ui.icon(output, Icon.SOUND, TEAL, 22);
        ui.space(output, 12);
        ui.expand(ui.text(output, "Audio", 16, INK, true));
        var playback = ui.text(output, "", 14, SUB, false);
        var input = ui.line(audio);
        ui.icon(input, Icon.MIC, TEAL, 22);
        ui.space(input, 12);
        ui.expand(ui.text(input, "Microphone", 16, INK, true));
        var mic = ui.button(input, "", PALE, TEAL, app::toggleMicrophone);
        var list = ui.column();
        body.addView(list);
        Map<Long, String> previous = new LinkedHashMap<>();
        app.refresh = () -> {
            boolean supported = core.running() && core.backend == RuntimePolicy.Backend.CONSOLE;
            AudioBridge bridge = core.audio;
            boolean ready = bridge != null && bridge.ready;
            audio.setVisibility(supported ? View.VISIBLE : View.GONE);
            update(playback, !ready ? "Unavailable" : bridge.playing ? "Playing" : "Ready");
            input.setVisibility(ready ? View.VISIBLE : View.GONE);
            update(mic, !ready || !bridge.enabled ? "Enable" : bridge.recording ? "Recording · Mute" : "Mute");
            mic.setTextColor(ready && bridge.enabled ? RED : TEAL);
            update(shell, core.running() ? "Bash" : core.mode == null ? "Stopped" : core.status);
            boolean installed = graphics.installed();
            power.setVisibility(supported && installed ? View.VISIBLE : View.GONE);
            startup.setVisibility(installed ? View.VISIBLE : View.GONE);
            update(power, graphics.active() ? "Stop" : "Start");
            update(state, !installed ? "Compositor unavailable" : !core.running() ? "Fedora stopped"
                    : !supported ? "Unavailable in isolated mode"
                    : graphics.running() ? "Running" : graphics.status);
            state.setTextColor(graphics.running() ? TEAL : SUB);
            if (!previous.equals(graphics.windows)) {
                previous.clear();
                previous.putAll(graphics.windows);
                list.removeAllViews();
                if (!previous.isEmpty()) {
                    ui.title(list, "WINDOWS");
                    var rows = ui.group(list);
                    previous.forEach((id, title) -> ui.entry(rows, Icon.APPS, title, "", () -> graphics.show(id)));
                }
            }
        };
    }
}

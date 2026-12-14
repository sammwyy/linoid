package dev.linoid.core;

import static dev.linoid.core.Ui.*;

import android.app.AlertDialog;
import android.widget.LinearLayout;
import android.widget.TextView;

final class ServicePane {
    private final MainActivity app;
    private final CoreService core;
    private final Session session;
    private final Ui ui;
    private final LinearLayout rows;
    private final TextView status;
    private boolean busy;
    private int ticks;
    private String previous;

    ServicePane(MainActivity app, LinearLayout body) {
        this.app = app;
        core = app.core;
        session = core.session;
        ui = app.ui;
        LinearLayout head = ui.row();
        body.addView(head);
        ui.expand(ui.title(head, "USER SERVICES"));
        ui.tool(head, Icon.LOGS, "Open journal", () -> request("journal", null));
        ui.tool(head, Icon.REFRESH, "Reload unit files", () -> request("daemon-reload", null));
        ui.item(body, Icon.FILES, "Unit files", "~/.config/systemd/user", () -> {
            app.location = "home/" + core.username() + "/.config/systemd/user";
            app.navigate(MainActivity.Page.FILES);
        });
        status = ui.text(body, "Checking manager...", 14, SUB, false);
        ui.space(body, 10);
        rows = ui.column();
        body.addView(rows);
        app.refresh = () -> {
            if (session != core.session || !core.running()) {
                rows.removeAllViews();
                update(status, "Session ended");
            } else if (++ticks % 5 == 1) request("list-units", null);
        };
    }

    private void request(String action, String unit) {
        if (busy || session != core.session || !core.running()) return;
        busy = true;
        if (!action.equals("list-units")) update(status, "Running " + action + "...");
        app.files.execute(() -> {
            try {
                String result = core.fedora.serviceCommand(action, unit);
                app.runOnUiThread(() -> {
                    busy = false;
                    if (!rows.isAttachedToWindow() || session != core.session || !core.running()) return;
                    if (action.equals("journal")) {
                        new AlertDialog.Builder(app).setTitle(unit == null ? "User journal" : unit)
                                .setMessage(result.isEmpty() ? "No entries" : result).setPositiveButton("Close", null).show();
                    }
                    if (action.equals("list-units")) show(result);
                    else request("list-units", null);
                });
            } catch (Exception error) {
                app.runOnUiThread(() -> {
                    busy = false;
                    if (!rows.isAttachedToWindow()) return;
                    status.setTextColor(RED);
                    update(status, error.getMessage() == null ? "Service unavailable" : error.getMessage());
                    if (action.equals("list-units")) {
                        rows.removeAllViews();
                        previous = null;
                    }
                });
            }
        });
    }

    private void show(String result) {
        status.setTextColor(SUB);
        update(status, result.isEmpty() ? "No units loaded. Add a .service file and tap reload."
                : "Linoid user manager  /  systemctl --user");
        if (result.equals(previous)) return;
        previous = result;
        rows.removeAllViews();
        for (String line : result.split("\n")) {
            String[] fields = line.trim().split("\\s+", 5);
            if (fields.length < 4 || !fields[0].matches("[a-zA-Z0-9][a-zA-Z0-9_.@-]{0,119}\\.service")) continue;
            String name = fields[0];
            boolean live = fields[2].equals("active") || fields[2].equals("activating");
            LinearLayout card = ui.card(rows);
            LinearLayout top = ui.row();
            card.addView(top);
            ui.expand(ui.text(top, name, 16, INK, true));
            ui.tool(top, Icon.LOGS, "Journal for " + name, () -> request("journal", name));
            boolean valid = fields[1].equals("loaded");
            ui.text(card, valid ? fields[2] + " / " + fields[3] : fields[1], 14,
                    !valid || fields[2].equals("failed") ? RED : live ? TEAL : SUB, true);
            if (!valid && !live) continue;
            ui.space(card, 12);
            LinearLayout actions = ui.row();
            card.addView(actions);
            ui.expand(ui.button(actions, live ? "Stop" : "Start", live ? PALE : TEAL, live ? TEAL : WHITE,
                    () -> request(live ? "stop" : "start", name)));
            if (live && valid) {
                ui.space(actions, 8);
                ui.expand(ui.button(actions, "Restart", PAPER, INK, () -> request("restart", name)));
            }
        }
    }
}

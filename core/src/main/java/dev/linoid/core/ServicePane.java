package dev.linoid.core;

import static dev.linoid.core.MainActivity.Page;
import static dev.linoid.core.Ui.*;

import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.List;
import java.util.Map;

final class ServicePane {
    private final MainActivity app;
    private final CoreService core;
    private final Session session;
    private final Ui ui;
    private final Page page;
    private final String unit;
    private final LinearLayout content;
    private final TextView notice;
    private final ScrollView scroll;
    private boolean busy, changing;
    private int ticks;
    private String previous;
    private String actionError;

    ServicePane(MainActivity app, LinearLayout body, Page page) {
        this.app = app;
        core = app.core;
        session = core.session;
        ui = app.ui;
        this.page = page;
        unit = page == Page.SERVICES ? null : app.selectedService;
        scroll = (ScrollView) body.getParent();
        if (page == Page.SERVICES) {
            LinearLayout tools = ui.row();
            body.addView(tools);
            ui.expand(ui.title(tools, "USER SERVICES"));
            ui.tool(tools, Icon.FILES, "Unit files", this::files);
            ui.tool(tools, Icon.LOGS, "Open journal", this::journal);
            ui.tool(tools, Icon.REFRESH, "Reload unit files", () -> request("daemon-reload"));
            scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> app.serviceScroll = y);
        } else if (page == Page.JOURNAL) {
            LinearLayout tools = ui.row();
            body.addView(tools);
            ui.expand(ui.text(tools, unit == null ? "All services" : unit, 16, INK, true));
            ui.tool(tools, Icon.REFRESH, "Refresh journal", () -> request(null));
            ui.text(body, "Last 40 entries, newest first", 13, SUB, false);
            ui.space(body, 12);
        }
        notice = ui.text(body, "Loading...", 14, SUB, false);
        ui.pad(notice, 3, 8);
        content = ui.column();
        body.addView(content, -1, -2);
        app.refresh = () -> {
            if (core.session != session || !core.running()) app.render();
            else if (++ticks % 5 == 1) request(null);
        };
    }

    private void files() {
        app.openFolder("home/" + core.username() + "/.config/systemd/user");
    }

    private void journal() {
        app.selectedService = unit;
        app.navigate(Page.JOURNAL);
    }

    private void message(String text, int color) {
        notice.setVisibility(text == null ? View.GONE : View.VISIBLE);
        notice.setTextColor(color);
        if (text != null) update(notice, text);
    }

    private void request(String action) {
        if (changing || busy && action == null || core.session != session || !core.running()) return;
        busy = true;
        if (action != null) {
            changing = true;
            actionError = null;
            message("Running " + action + "...", SUB);
        }
        String query = switch (page) {
            case SERVICES -> "list-units";
            case JOURNAL -> "journal";
            default -> "show";
        };
        app.files.execute(() -> {
            if (session != core.session || !core.running()) return;
            try {
                String failure = null;
                if (action != null) {
                    try {
                        core.fedora.serviceCommand(action, unit);
                    } catch (IOException error) {
                        // A failed start still changes the state and exit code we should display.
                        failure = error.getMessage();
                        if (failure != null && failure.startsWith("Job for ")) failure = failure.split("\n", 2)[0];
                    }
                }
                String result = failure;
                String output = core.fedora.serviceCommand(query, unit);
                app.runOnUiThread(() -> {
                    if (!current() || action == null && changing) return;
                    if (action != null) actionError = result;
                    changing = false;
                    busy = false;
                    message(actionError, RED);
                    if (output.equals(previous)) return;
                    previous = output;
                    content.removeAllViews();
                    switch (page) {
                        case SERVICES -> list(ServiceUnit.list(output));
                        case JOURNAL -> logs(output);
                        default -> details(ServiceUnit.properties(output));
                    }
                });
            } catch (Exception error) {
                app.runOnUiThread(() -> {
                    if (!current() || action == null && changing) return;
                    changing = false;
                    busy = false;
                    String reason = error.getMessage() == null ? "Service manager unavailable" : error.getMessage();
                    content.removeAllViews();
                    previous = null;
                    message(reason, RED);
                });
            }
        });
    }

    private boolean current() {
        return content.isAttachedToWindow() && core.session == session && core.running();
    }

    private int color(ServiceUnit item) {
        if (item.issue()) return RED;
        if (item.running()) return TEAL;
        return item.active().equals("inactive") ? SUB : BLUE;
    }

    private void list(List<ServiceUnit> items) {
        if (items.isEmpty()) {
            LinearLayout empty = ui.card(content);
            ui.text(empty, "No user services yet", 18, INK, true);
            ui.space(empty, 8);
            ui.text(empty, "Add a .service file in the unit folder, then reload to see it here.", 14, SUB, false);
            ui.space(empty, 15);
            ui.button(empty, "Open unit folder", PALE, TEAL, this::files);
            return;
        }
        int running = 0, issues = 0;
        for (ServiceUnit item : items) {
            if (item.running()) running++;
            if (item.issue()) issues++;
        }
        String[] labels = {"All " + items.size(), "Running " + running, "Issues " + issues};
        LinearLayout filters = ui.row();
        content.addView(filters);
        for (int i = 0; i < labels.length; i++) {
            int choice = i;
            boolean selected = app.serviceFilter == i;
            if (i > 0) ui.space(filters, 6);
            TextView filter = ui.button(filters, labels[i], selected ? INK : WHITE, selected ? WHITE : SUB, () -> {
                app.serviceFilter = choice;
                app.serviceScroll = 0;
                content.removeAllViews();
                list(items);
            });
            filter.setSelected(selected);
            filter.setTextSize(13);
            ui.pad(filter, 3, 6);
            ui.expand(filter);
        }
        ui.space(content, 12);
        LinearLayout rows = ui.group(content);
        for (ServiceUnit item : items) {
            if (app.serviceFilter == 1 && !item.running() || app.serviceFilter == 2 && !item.issue()) continue;
            LinearLayout row = ui.line(rows);
            LinearLayout labelsView = ui.column();
            row.addView(labelsView, new LinearLayout.LayoutParams(0, -2, 1));
            ui.single(ui.text(labelsView, item.title(), 15, INK, true));
            if (!item.description().isEmpty() && !item.description().equals(item.name())) {
                ui.space(labelsView, 3);
                ui.single(ui.text(labelsView, item.description(), 13, SUB, false));
            }
            ui.space(row, 8);
            ui.badge(row, item.state(), color(item));
            ui.space(row, 6);
            ui.icon(row, Icon.NEXT, SUB, 15);
            ui.click(row, () -> {
                app.selectedService = item.name();
                app.navigate(Page.SERVICE);
            });
        }
        if (rows.getChildCount() == 0) ui.text(ui.line(rows),
                app.serviceFilter == 1 ? "No running services" : "No issues found", 14, SUB, false);
        int position = app.serviceScroll;
        scroll.post(() -> scroll.scrollTo(0, position));
    }

    private void details(Map<String, String> fields) {
        if (!ServiceUnit.valid(unit) || !unit.equals(fields.get("Id")) || !fields.containsKey("ActiveState")) {
            ui.text(ui.card(content), "Service information unavailable. Reload the list to check the unit file.", 14, RED, false);
            return;
        }
        ServiceUnit item = new ServiceUnit(unit, fields.getOrDefault("LoadState", ""), fields.get("ActiveState"),
                fields.getOrDefault("SubState", ""), fields.getOrDefault("Description", ""));
        LinearLayout card = ui.card(content);
        LinearLayout top = ui.row();
        card.addView(top);
        ui.expand(ui.text(top, item.title(), 21, INK, true));
        ui.space(top, 8);
        ui.badge(top, item.state(), color(item));
        if (!item.description().isEmpty() && !item.description().equals(unit)) {
            ui.space(card, 6);
            ui.text(card, item.description(), 14, SUB, false);
        }
        if (!item.loaded()) {
            ui.space(card, 10);
            ui.text(card, fields.getOrDefault("StatusText", "Check the unit file and reload."), 14, RED, false);
        }
        if (item.canStop() || item.loaded() && (item.active().equals("inactive") || item.active().equals("failed"))) {
            ui.space(card, 16);
            LinearLayout actions = ui.row();
            card.addView(actions);
            if (item.canStop()) {
                if (item.running() && item.loaded()) {
                    ui.expand(ui.button(actions, "Restart", PALE, TEAL, () -> request("restart")));
                    ui.space(actions, 10);
                }
                ui.expand(ui.button(actions, "Stop", ROSE, RED, () -> request("stop")));
            } else ui.expand(ui.button(actions, "Start", TEAL, WHITE, () -> request("start")));
        }
        ui.title(content, "SESSION");
        LinearLayout info = ui.group(content);
        String pid = fields.getOrDefault("MainPID", "0");
        if (!pid.equals("0")) pair(info, "Process ID", pid);
        if (item.active().equals("failed")) pair(info, "Exit code", fields.getOrDefault("ExecMainStatus", "Unknown"));
        String startup = fields.get("UnitFileState");
        boolean enabled = "enabled".equals(startup);
        if (enabled || item.loaded() && "disabled".equals(startup)) {
            LinearLayout row = ui.line(info);
            LinearLayout text = ui.column();
            row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
            ui.text(text, "Start with Fedora", 15, INK, true);
            ui.text(text, enabled ? "Enabled" : "Disabled", 13, enabled ? TEAL : SUB, false);
            ui.button(row, enabled ? "Disable" : "Enable", PAPER, TEAL, () -> request(enabled ? "disable" : "enable"));
        }
        ui.entry(info, Icon.LOGS, "View journal", "Recent output and events", this::journal);
        ui.title(content, "CONFIGURATION");
        LinearLayout config = ui.group(content);
        ui.entry(config, Icon.FILES, "Unit folder", "~/.config/systemd/user/" + unit, this::files);
        ui.entry(config, Icon.REFRESH, "Reload unit files", "Read changes without restarting", () -> request("daemon-reload"));
    }

    private void pair(LinearLayout group, String label, String value) {
        LinearLayout row = ui.line(group);
        ui.expand(ui.text(row, label, 15, INK, true));
        ui.code(row, value);
    }

    private void logs(String output) {
        if (output.isEmpty() || output.equals("-- No entries --")) {
            ui.text(ui.card(content), "No journal entries yet", 15, SUB, false);
            return;
        }
        LinearLayout card = ui.card(content);
        card.setBackground(ui.fill(NIGHT, 16));
        TextView log = ui.code(card, output.replace("\n", "\n\n"));
        log.setTextColor(0xffdbeee9);
        log.setLineSpacing(ui.dp(3), 1);
    }
}

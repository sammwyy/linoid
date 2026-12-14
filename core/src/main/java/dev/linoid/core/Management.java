package dev.linoid.core;

import static dev.linoid.core.MainActivity.Page;
import static dev.linoid.core.Ui.*;

import android.app.AlertDialog;
import android.text.format.Formatter;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

final class Management {
    private final MainActivity app;
    private final CoreService core;
    private final Ui ui;
    private final LinearLayout body;
    private boolean byMemory;

    Management(MainActivity app, LinearLayout body, Page page) {
        this.app = app;
        this.core = app.core;
        this.ui = app.ui;
        this.body = body;
        switch (page) {
            case SETTINGS -> settings();
            case PROCESSES -> processes();
            case SERVICES, APPS -> workloads(page == Page.SERVICES);
            case DISTRO -> {
                ui.item(body, Icon.FILES, "Fedora 44 Minimal", "Open filesystem", () -> app.navigate(Page.FILES));
                TextView release = ui.code(ui.card(body), "");
                app.refresh = () -> update(release, (core.fedora.installed() ? "Installed" : "Not yet prepared")
                        + "\n\n" + core.distribution);
            }
            case KERNEL -> {
                ui.item(body, Icon.REFRESH, "Check capabilities", "Android app context", core::inspect);
                TextView details = ui.code(ui.card(body), "");
                ui.title(body, "ANDROID MOUNTS");
                TextView mounts = ui.code(ui.card(body), "");
                app.refresh = () -> {
                    if (core.report != null) update(details, core.report.details() + "\n" + core.report.probe().reason());
                    update(mounts, core.mounts);
                };
            }
            case BRIDGE -> {
                ui.item(body, Icon.BRIDGE, "Android access", "Manage Linux integrations", () -> app.navigate(Page.ACCESS));
                ui.text(ui.card(body), "Read-only values exported when Bash starts. No camera, audio or location grants.", 15, SUB, false);
                core.bridge.snapshot().forEach((key, value) -> ui.code(ui.card(body), key + "\n" + value));
            }
            case LOGS -> {
                TextView status = ui.text(ui.card(body), "", 16, INK, true);
                TextView events = ui.code(ui.card(body), "");
                app.refresh = () -> {
                    update(status, core.status + "\n" + core.selection);
                    update(events, core.session == null ? "No session events" : core.session.log()
                            + (core.session.ready ? "" : "\n" + core.session.output()));
                };
            }
            default -> throw new IllegalArgumentException(page.name());
        }
    }

    private void processes() {
        LinearLayout tools = ui.row();
        body.addView(tools);
        TextView count = ui.text(tools, "", 15, SUB, true);
        ui.expand(count);
        TextView sort = ui.button(tools, "Sort: PID", WHITE, INK, () -> {
            byMemory = !byMemory;
            app.refresh.run();
        });
        ui.tool(tools, Icon.REFRESH, "Refresh", () -> core.send("P"));
        ui.space(body, 10);
        LinearLayout rows = ui.column();
        body.addView(rows);
        core.send("P");
        app.refresh = new Runnable() {
            Map<Integer, Session.Task> previous;
            boolean lastSort;
            @Override public void run() {
                Session session = core.session;
                Map<Integer, Session.Task> listing = core.running() ? session.processes() : Collections.emptyMap();
                if (listing.equals(previous) && lastSort == byMemory) return;
                previous = listing;
                lastSort = byMemory;
                update(sort, byMemory ? "Sort: RAM" : "Sort: PID");
                update(count, listing.size() + " visible");
                rows.removeAllViews();
                if (listing.isEmpty()) ui.text(ui.card(rows), "No visible session processes", 15, SUB, false);
                Comparator<Map.Entry<Integer, Session.Task>> order = byMemory
                        ? Map.Entry.comparingByValue(Comparator.comparingLong(Session.Task::rssKiB).reversed())
                        : Map.Entry.comparingByKey();
                listing.entrySet().stream().sorted(order).forEach(entry -> {
                    int pid = entry.getKey();
                    Session.Task task = entry.getValue();
                    LinearLayout card = ui.card(rows);
                    LinearLayout row = ui.row();
                    card.addView(row);
                    ui.expand(ui.text(row, task.name(), 17, INK, true));
                    if (pid == session.shell) ui.text(row, "Shell", 14, TEAL, true);
                    else ui.button(row, "End", 0xffffeae5, RED, () -> confirmEnd(session, pid, task.name()));
                    ui.space(card, 5);
                    String rss = task.rssKiB() > 0 ? Formatter.formatShortFileSize(app, task.rssKiB() * 1024) + " RSS" : "RSS unavailable";
                    ui.text(card, "PID " + pid + "   /   " + rss, 14, SUB, false);
                });
            }
        };
    }

    private void confirmEnd(Session session, int pid, String name) {
        new AlertDialog.Builder(app).setTitle("End " + name + "?")
                .setMessage("Send SIGTERM to process " + pid + ". Unsaved work may be lost.")
                .setNegativeButton("Cancel", null).setPositiveButton("End", (dialog, which) -> {
                    if (core.session == session && core.running()) core.send("T" + pid);
                }).show();
    }

    private void workloads(boolean services) {
        if (services && core.running() && core.backend == RuntimePolicy.Backend.CONSOLE) {
            new ServicePane(app, body);
            return;
        }
        if (!services && core.running() && core.backend == RuntimePolicy.Backend.CONSOLE) {
            ui.item(body, Icon.TERMINAL, "Open terminal", "Install compatible tools with dnf install NAME",
                    () -> app.navigate(Page.TERMINAL));
            ui.text(ui.card(body), "Run trusted commands only. These programs share Core's Android identity. Graphical apps need a display server.", 14, SUB, false);
            ui.title(body, "INSTALLED COMMANDS");
            app.files.execute(() -> {
                try {
                    List<GuestFiles.Entry> commands = GuestFiles.list(core.fedora.root, "opt/linoid/bin");
                    app.runOnUiThread(() -> {
                        if (!body.isAttachedToWindow()) return;
                        for (var entry : commands) {
                            if (entry.directory() || !entry.name().matches("[a-zA-Z0-9_][a-zA-Z0-9_.+-]*")) continue;
                            ui.code(ui.card(body), "run " + entry.name());
                        }
                    });
                } catch (Exception error) {
                    app.runOnUiThread(() -> {
                        if (body.isAttachedToWindow()) ui.text(body, "No accessible /opt/linoid/bin directory", 14, SUB, false);
                    });
                }
            });
            return;
        }
        if (!core.running() || core.backend != RuntimePolicy.Backend.ISOLATED) {
            ui.text(ui.card(body), "Start Fedora to manage " + (services ? "services." : "applications."), 15, INK, false);
            ui.item(body, Icon.ACTIVITY, "Processes", "Inspect current jobs", () -> app.navigate(Page.PROCESSES));
            return;
        }
        Session session = core.session;
        ui.text(ui.card(body), services ? "Foreground executables in /" + Workload.SERVICES
                : "Simple desktop entries in /" + Workload.APPLICATIONS, 15, SUB, false);
        app.files.execute(() -> {
            try {
                List<Workload> catalog = GuestFiles.catalog(core.fedora.root, services);
                app.runOnUiThread(() -> {
                    if (!body.isAttachedToWindow()) return;
                    if (catalog.isEmpty()) ui.text(body, "No supported entries", 15, SUB, false);
                    for (Workload item : catalog) {
                        ui.item(body, services ? Icon.SERVICES : Icon.APPS, item.name(), item.executable(),
                                () -> core.launchWorkload(item));
                    }
                });
            } catch (Exception e) {
                app.runOnUiThread(() -> ui.text(body, e.getMessage(), 14, RED, false));
            }
        });
        LinearLayout running = ui.column();
        body.addView(running);
        app.refresh = new Runnable() {
            Map<Integer, String> previous = Collections.emptyMap();
            @Override public void run() {
                Map<Integer, String> jobs = core.running() ? session.jobs() : Collections.emptyMap();
                if (jobs.equals(previous)) return;
                previous = jobs;
                running.removeAllViews();
                jobs.forEach((pid, path) -> {
                    if (services == path.startsWith("/" + Workload.SERVICES + "/")) {
                        ui.item(running, Icon.ACTIVITY, "Stop PID " + pid, path,
                                () -> confirmEnd(session, pid, path));
                    }
                });
            }
        };
    }

    private void option(String key, String title, String detail, boolean initial) {
        LinearLayout card = ui.card(body);
        Switch toggle = new Switch(app);
        toggle.setText(title);
        toggle.setTextSize(16);
        toggle.setTextColor(INK);
        toggle.setChecked(app.prefs.getBoolean(key, initial));
        toggle.setOnCheckedChangeListener((button, value) -> {
            app.prefs.edit().putBoolean(key, value).apply();
            if (key.equals("strict") && core.mode != null) {
                Toast.makeText(app, "Takes effect on the next start", Toast.LENGTH_SHORT).show();
            }
        });
        card.addView(toggle, -1, ui.dp(44));
        ui.text(card, detail, 14, SUB, false);
    }

    private void choice(String key, String title, int initial, String unit, int... choices) {
        String[] items = new String[choices.length];
        int current = app.prefs.getInt(key, initial);
        for (int i = 0; i < choices.length; i++) items[i] = choices[i] + unit;
        ui.item(body, Icon.SETTINGS, title, current + unit, () -> new AlertDialog.Builder(app)
                .setTitle(title).setItems(items, (dialog, which) -> {
                    app.prefs.edit().putInt(key, choices[which]).apply();
                    app.render();
                }).show());
    }

    private void settings() {
        ui.title(body, "PROFILE");
        ui.item(body, Icon.TERMINAL, core.username(), "/home/" + core.username(), () -> {
            if (core.mode == null) app.editProfile();
            else Toast.makeText(app, "Stop the session before changing profiles", Toast.LENGTH_SHORT).show();
        });
        ui.title(body, "RUNTIME");
        ui.item(body, Icon.BRIDGE, "Android access", "Shared storage and notifications", () -> app.navigate(Page.ACCESS));
        option("auto", "Start on open", "Stop pauses automatic startup until you press Start again.", true);
        option("strict", app.getString(R.string.strict), "Never fall back to the Android app UID. Requires kernel support.", false);
        ui.text(ui.card(body), "Compatibility mode uses Core's Android identity and is not an isolated root. Run only trusted commands.", 14, SUB, false);
        ui.title(body, "TERMINAL");
        option("keys", "Extra keys", "Show shortcuts, modifiers and arrows above the keyboard.", true);
        option("keyboard", "Show keyboard", "Open the software keyboard on terminal entry.", true);
        choice("font", "Terminal font size", 14, " px", 11, 12, 13, 14, 16, 18, 20);
        choice("lines", "Scrollback", 2000, " lines", 500, 1000, 2000, 5000);
        ui.title(body, "MONITORING");
        choice("interval", "Process refresh interval", 2, " s", 1, 2, 5, 10);
        ui.item(body, Icon.CHIP, "Kernel capabilities", "Check namespace availability", () -> app.navigate(Page.KERNEL));
    }
}

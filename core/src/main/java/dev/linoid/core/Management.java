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

    Management(MainActivity app, LinearLayout body, Page page) {
        this.app = app;
        this.core = app.core;
        this.ui = app.ui;
        this.body = body;
        switch (page) {
            case SETTINGS -> settings();
            case PROCESSES -> processes();
            case PROCESS -> process();
            case SERVICES, SERVICE, JOURNAL, APPS -> workloads(page);
            case DIAGNOSTICS -> {
                ui.title(body, "SESSION");
                LinearLayout session = ui.group(body);
                ui.entry(session, Icon.LOGS, "Runtime logs", "Startup and process events", () -> app.navigate(Page.LOGS));
                ui.entry(session, Icon.DISTRO, "Distribution", "Fedora release details", () -> app.navigate(Page.DISTRO));
                ui.title(body, "ANDROID");
                LinearLayout host = ui.group(body);
                ui.entry(host, Icon.CHIP, "Kernel", "Isolation and system capabilities", () -> app.navigate(Page.KERNEL));
                ui.entry(host, Icon.BRIDGE, "Android values", "Environment passed to Linux", () -> app.navigate(Page.BRIDGE));
                ui.entry(host, Icon.STORAGE, "Mount table", "Raw Android filesystem paths", () -> app.navigate(Page.MOUNTS));
            }
            case DISTRO -> {
                ui.item(body, Icon.FILES, "Fedora 44 Minimal", "Open filesystem", () -> app.navigate(Page.FILES));
                TextView release = ui.code(ui.card(body), "");
                app.refresh = () -> update(release, (core.fedora.installed() ? "Installed" : "Not yet prepared")
                        + "\n\n" + core.distribution);
            }
            case KERNEL -> {
                ui.item(body, Icon.REFRESH, "Check capabilities", "Android app context", core::inspect);
                TextView details = ui.code(ui.card(body), "");
                app.refresh = () -> {
                    if (core.report != null) update(details, core.report.details() + "\n" + core.report.probe().reason());
                };
            }
            case MOUNTS -> {
                TextView mounts = ui.code(ui.card(body), "");
                app.refresh = () -> update(mounts, core.mounts);
            }
            case BRIDGE -> {
                ui.title(body, "ENVIRONMENT AT NEXT START");
                LinearLayout values = ui.card(body);
                core.bridge.snapshot().forEach((key, value) -> ui.code(values, key + "=" + value));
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
            app.byMemory = !app.byMemory;
            app.refresh.run();
        });
        ui.tool(tools, Icon.REFRESH, "Refresh", () -> core.send("P"));
        ui.space(body, 10);
        LinearLayout rows = ui.group(body);
        core.send("P");
        app.refresh = new Runnable() {
            Map<Integer, Session.Task> previous;
            boolean lastSort;
            @Override public void run() {
                Session session = core.session;
                boolean byMemory = app.byMemory;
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
                    LinearLayout row = ui.line(rows);
                    LinearLayout labels = ui.column();
                    row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
                    ui.single(ui.text(labels, task.name(), 15, INK, true));
                    ui.space(labels, 3);
                    String rss = task.rssKiB() > 0 ? Formatter.formatShortFileSize(app, task.rssKiB() * 1024) + " RSS" : "RSS unavailable";
                    ui.text(labels, "PID " + pid + "   /   " + rss, 13, SUB, false);
                    if (pid == session.shell) ui.badge(row, "Shell", TEAL);
                    ui.space(row, 8);
                    ui.icon(row, Icon.NEXT, SUB, 16);
                    ui.click(row, () -> {
                        app.selectedPid = pid;
                        app.selectedTask = task.name();
                        app.processSession = core.startedAt;
                        app.navigate(Page.PROCESS);
                    });
                });
            }
        };
    }

    private void process() {
        int pid = app.selectedPid;
        String name = app.selectedTask;
        Session session = core.session;
        LinearLayout card = ui.card(body);
        ui.text(card, name, 21, INK, true);
        ui.space(card, 6);
        ui.code(card, "PID " + pid);
        ui.space(card, 16);
        TextView usage = ui.text(card, "", 14, SUB, false);
        LinearLayout actions = ui.group(body);
        if (session != null && pid == session.shell) {
            ui.entry(actions, Icon.TERMINAL, "Open terminal", "Main session shell", () -> app.navigate(Page.TERMINAL));
        } else {
            ui.button(actions, "End process", ROSE, RED, () -> confirmEnd(session, pid, name))
                    .setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        }
        app.refresh = () -> {
            Session.Task task = core.running() && core.session == session && app.processSession == core.startedAt
                    ? session.processes().get(pid) : null;
            if (task == null || !task.name().equals(name)) {
                update(usage, "Process no longer visible");
                actions.removeAllViews();
                app.refresh = null;
                return;
            }
            update(usage, task.rssKiB() > 0
                    ? "Resident memory: " + Formatter.formatShortFileSize(app, task.rssKiB() * 1024) : "Memory unavailable");
        };
    }

    private void confirmEnd(Session session, int pid, String name) {
        new AlertDialog.Builder(app).setTitle("End " + name + "?")
                .setMessage("Send SIGTERM to process " + pid + ". Unsaved work may be lost.")
                .setNegativeButton("Cancel", null).setPositiveButton("End", (dialog, which) -> {
                    if (core.session == session && core.running()) core.send("T" + pid);
                }).show();
    }

    private void workloads(Page page) {
        boolean services = page != Page.APPS;
        if (!core.running()) {
            ui.text(ui.card(body), "Start Fedora to manage " + (services ? "services." : "applications."), 15, INK, false);
            ui.entry(ui.group(body), Icon.HOME, "Go to overview", "", () -> app.navigate(Page.OVERVIEW));
            app.refresh = () -> { if (core.running()) app.render(); };
            return;
        }
        if (services && core.backend == RuntimePolicy.Backend.CONSOLE) {
            new ServicePane(app, body, page);
            return;
        }
        if (core.backend == RuntimePolicy.Backend.CONSOLE) {
            ui.item(body, Icon.TERMINAL, "Open terminal", "Install tools with dnf install NAME",
                    () -> app.navigate(Page.TERMINAL));
            ui.title(body, "INSTALLED COMMANDS");
            app.files.execute(() -> {
                try {
                    List<GuestFiles.Entry> commands = GuestFiles.list(core.fedora.root, "opt/linoid/bin");
                    app.runOnUiThread(() -> {
                        if (!body.isAttachedToWindow()) return;
                        LinearLayout list = ui.card(body);
                        for (var entry : commands) {
                            if (entry.directory() || !entry.name().matches("[a-zA-Z0-9_][a-zA-Z0-9_.+-]*")) continue;
                            ui.pad(ui.code(list, entry.name()), 0, 7);
                        }
                        if (list.getChildCount() == 0) ui.text(list, "No added commands yet", 14, SUB, false);
                    });
                } catch (Exception error) {
                    app.runOnUiThread(() -> {
                        if (body.isAttachedToWindow()) ui.text(body, "No added commands available", 14, SUB, false);
                    });
                }
            });
            return;
        }
        Session session = core.session;
        if (page == Page.JOURNAL) {
            ui.text(ui.card(body), "The user journal is only available in the native console.", 14, SUB, false);
            return;
        }
        if (page == Page.SERVICE) {
            Workload service = Workload.service(app.selectedService);
            if (service == null) return;
            ui.text(body, service.name(), 21, INK, true);
            ui.code(body, service.executable());
            ui.space(body, 16);
            TextView status = ui.text(body, "", 15, SUB, true);
            LinearLayout actions = ui.row();
            body.addView(actions);
            app.refresh = () -> {
                if (!core.running() || core.session != session) { app.render(); return; }
                Integer pid = session.jobs().entrySet().stream().filter(e -> service.executable().equals(e.getValue()))
                        .map(Map.Entry::getKey).findFirst().orElse(null);
                String state = pid == null ? "Stopped" : "Running  /  PID " + pid;
                if (state.contentEquals(status.getText())) return;
                update(status, state);
                actions.removeAllViews();
                if (pid == null) ui.button(actions, "Start", TEAL, WHITE, () -> core.launchWorkload(service));
                else ui.button(actions, "Stop", ROSE, RED, () -> confirmEnd(session, pid, service.name()));
            };
            return;
        }
        ui.text(ui.card(body), services ? "Foreground executables in /" + Workload.SERVICES
                : "Simple desktop entries in /" + Workload.APPLICATIONS, 15, SUB, false);
        app.files.execute(() -> {
            try {
                List<Workload> catalog = GuestFiles.catalog(core.fedora.root, services);
                app.runOnUiThread(() -> {
                    if (!body.isAttachedToWindow()) return;
                    if (catalog.isEmpty()) ui.text(body, "No supported entries", 15, SUB, false);
                    LinearLayout rows = ui.group(body);
                    for (Workload item : catalog) ui.entry(rows, services ? Icon.SERVICES : Icon.APPS,
                            item.name(), services ? "" : item.executable(), () -> {
                                if (services) {
                                    app.selectedService = item.name();
                                    app.navigate(Page.SERVICE);
                                } else core.launchWorkload(item);
                            });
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
                if (!core.running() || session != core.session) { app.render(); return; }
                if (services) return;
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
        ui.item(body, Icon.CHIP, "Diagnostics", "Runtime logs and system details", () -> app.navigate(Page.DIAGNOSTICS));
    }
}

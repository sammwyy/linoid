package dev.linoid.core;

import static dev.linoid.core.MainActivity.Page;
import static dev.linoid.core.Ui.*;

import android.app.ActivityManager;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.StatFs;
import android.os.SystemClock;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

final class Dashboard {
    private final MainActivity app;
    private final Ui ui;
    private final ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
    private final StatFs disk;
    private final TextView state, detail, power, uptime, tasks, storage, ram;
    private final ProgressBar spaceBar, memoryBar;

    Dashboard(MainActivity app, LinearLayout body) {
        this.app = app;
        ui = app.ui;
        disk = new StatFs(app.getFilesDir().getPath());
        LinearLayout hero = ui.card(body);
        ui.pad(hero, 18, 18);
        GradientDrawable gradient = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff102336, 0xff103d46, 0xff095955});
        gradient.setCornerRadius(ui.dp(22));
        hero.setBackground(gradient);
        LinearLayout top = ui.row();
        ui.icon(top, Icon.DISTRO, MINT, 22);
        ui.space(top, 9);
        ui.expand(ui.text(top, "Fedora 44", 16, WHITE, true));
        ui.text(top, Build.SUPPORTED_ABIS[0], 12, 0xffb6d8d5, false);
        hero.addView(top);
        ui.space(hero, 18);
        state = ui.text(hero, "", 29, WHITE, true);
        ui.space(hero, 5);
        detail = ui.text(hero, "", 14, 0xffc9dede, false);
        ui.space(hero, 19);
        LinearLayout actions = ui.row();
        TextView shell = ui.button(actions, "Open terminal", MINT, INK, () -> app.navigate(Page.TERMINAL));
        ui.expand(shell);
        ui.space(actions, 10);
        power = ui.button(actions, "Start", 0x24ffffff, WHITE, app::toggle);
        power.setMinWidth(ui.dp(80));
        hero.addView(actions);

        LinearLayout stats = ui.row();
        body.addView(stats);
        tasks = metric(stats, "Processes", Icon.ACTIVITY, Page.PROCESSES);
        ui.space(stats, 10);
        uptime = metric(stats, "Uptime", Icon.CLOCK, Page.LOGS);
        ui.space(body, 12);
        LinearLayout resources = ui.card(body);
        storage = resource(resources, "Device storage", Icon.STORAGE);
        spaceBar = gauge(resources, TEAL);
        ui.space(resources, 18);
        ram = resource(resources, "Device memory", Icon.MEMORY);
        memoryBar = gauge(resources, BLUE);
        ui.click(resources, () -> app.navigate(Page.STORAGE));
        ui.item(body, Icon.FILES, "Filesystem", "Browse Fedora from /", () -> app.navigate(Page.FILES));
        ui.item(body, Icon.SERVICES, "Services", "Manage background programs", () -> app.navigate(Page.SERVICES));
        ui.item(body, Icon.LOGS, "Runtime logs", "Session and startup events", () -> app.navigate(Page.LOGS));
        app.refresh = this::refresh;
    }

    private TextView metric(LinearLayout parent, String name, Icon icon, Page target) {
        LinearLayout tile = ui.column();
        tile.setBackground(ui.fill(WHITE, 17));
        ui.pad(tile, 14, 13);
        LinearLayout row = ui.row();
        ui.icon(row, icon, TEAL, 19);
        ui.space(row, 7);
        ui.text(row, name, 14, SUB, true);
        tile.addView(row);
        ui.space(tile, 8);
        TextView number = ui.text(tile, "", 23, INK, true);
        ui.click(tile, () -> app.navigate(target));
        parent.addView(tile, new LinearLayout.LayoutParams(0, -2, 1));
        return number;
    }

    private TextView resource(LinearLayout parent, String title, Icon icon) {
        LinearLayout row = ui.row();
        ui.icon(row, icon, INK, 19);
        ui.space(row, 8);
        ui.expand(ui.text(row, title, 14, INK, true));
        TextView value = ui.text(row, "", 12, SUB, false);
        value.setGravity(Gravity.END);
        parent.addView(row);
        return value;
    }

    private ProgressBar gauge(LinearLayout parent, int color) {
        ProgressBar bar = new ProgressBar(app, null, android.R.attr.progressBarStyleHorizontal);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(color));
        bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(LINE));
        ui.space(parent, 6);
        parent.addView(bar, -1, ui.dp(9));
        return bar;
    }

    private void usage(ProgressBar bar, TextView value, long total, long free) {
        if (total == 0) return;
        long used = total - free;
        bar.setProgress((int) (100L * used / total));
        update(value, Formatter.formatShortFileSize(app, used) + " / " + Formatter.formatShortFileSize(app, total));
    }

    private void refresh() {
        CoreService core = app.core;
        boolean active = core.running();
        boolean stopped = core.mode == null;
        update(state, active ? "Running" : stopped ? "Stopped" : core.status);
        state.setTextColor(active ? MINT : WHITE);
        String description = core.backend == RuntimePolicy.Backend.ISOLATED
                ? "Isolated session" : "Compatibility mode  /  Android UID";
        update(detail, active ? description : stopped && core.status.equals("Stopped")
                ? "Press Start to resume Linux" : stopped ? core.status : "Setting up your environment");
        update(power, stopped ? "Start" : "Stop");
        update(tasks, String.valueOf(active ? core.session.processes().size() : 0));
        long elapsed = active && core.startedAt > 0 ? SystemClock.elapsedRealtime() - core.startedAt : 0;
        update(uptime, DateUtils.formatElapsedTime(elapsed / 1000));
        disk.restat(app.getFilesDir().getPath());
        usage(spaceBar, storage, disk.getTotalBytes(), disk.getAvailableBytes());
        app.getSystemService(ActivityManager.class).getMemoryInfo(memory);
        usage(memoryBar, ram, memory.totalMem, memory.availMem);
    }
}

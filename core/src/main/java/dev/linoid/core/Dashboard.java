package dev.linoid.core;

import static dev.linoid.core.MainActivity.Page;
import static dev.linoid.core.Ui.*;

import android.app.ActivityManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.os.StatFs;
import android.os.SystemClock;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

final class Dashboard {
    private final MainActivity app;
    private final Ui ui;
    private final ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
    private final StatFs disk;
    private final TextView state, detail, power, shell, uptime, tasks, storage, ram;
    private final ProgressBar spaceBar, memoryBar;

    Dashboard(MainActivity app, LinearLayout body) {
        this.app = app;
        ui = app.ui;
        disk = new StatFs(app.getFilesDir().getPath());
        LinearLayout hero = new LinearLayout(app) {
            private final Paint wave = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path contours = new Path();

            @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
                wave.setColor(0x3091efcf);
                wave.setStyle(Paint.Style.STROKE);
                wave.setStrokeWidth(ui.dp(1));
                contours.reset();
                for (int i = 0; i < 16; i++) {
                    float start = width - ui.dp(146 - 9 * i);
                    contours.moveTo(start, 0);
                    contours.cubicTo(start + ui.dp(18), ui.dp(80), width - ui.dp(60), ui.dp(12 + i * 6),
                            width, ui.dp(26 + i * 7));
                }
            }

            @Override protected void onDraw(Canvas canvas) { canvas.drawPath(contours, wave); }
        };
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setWillNotDraw(false);
        hero.setClipToOutline(true);
        body.addView(hero, -1, -2);
        ui.pad(hero, 18, 16);
        GradientDrawable gradient = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff102336, 0xff103d46, 0xff095955});
        gradient.setCornerRadius(ui.dp(22));
        hero.setBackground(gradient);
        LinearLayout top = ui.row();
        ui.icon(top, Icon.DISTRO, MINT, 22);
        ui.space(top, 9);
        ui.expand(ui.single(ui.text(top, "Fedora 44  /  " + app.core.username(), 15, WHITE, true)));
        hero.addView(top);
        ui.space(hero, 14);
        state = ui.text(hero, "", 28, WHITE, true);
        ui.space(hero, 5);
        detail = ui.text(hero, "", 14, 0xffc9dede, false);
        ui.space(hero, 16);
        LinearLayout actions = ui.row();
        shell = ui.button(actions, "Open terminal", MINT, INK, () -> app.navigate(Page.TERMINAL));
        ui.expand(shell);
        ((LinearLayout.LayoutParams) shell.getLayoutParams()).setMarginEnd(ui.dp(10));
        power = ui.button(actions, "", MINT, INK, app::toggle);
        power.setMinWidth(ui.dp(80));
        hero.addView(actions);

        ui.space(body, 12);
        LinearLayout cards = ui.row();
        body.addView(cards, -1, -2);
        LinearLayout resources = tile(cards, 1.25f);
        storage = resource(resources, "Device storage", Icon.STORAGE);
        spaceBar = gauge(resources, TEAL);
        ui.space(resources, 16);
        ram = resource(resources, "Device memory", Icon.MEMORY);
        memoryBar = gauge(resources, BLUE);
        ui.click(resources, () -> app.navigate(Page.STORAGE));
        ui.space(cards, 10);
        LinearLayout stats = tile(cards, 1);
        uptime = metric(stats, "Uptime", Icon.CLOCK);
        ui.space(stats, 16);
        tasks = metric(stats, "Processes", Icon.ACTIVITY);
        ui.click(stats, () -> app.navigate(Page.PROCESSES));

        ui.space(body, 14);
        shortcut(body, Icon.FILES, Page.FILES);
        shortcut(body, Icon.STORAGE, Page.STORAGE);
        shortcut(body, Icon.SERVICES, Page.SERVICES);
        shortcut(body, Icon.APPS, Page.APPS);
        shortcut(body, Icon.PACKAGE, Page.PACKAGES);
        shortcut(body, Icon.LOGS, Page.LOGS);
        app.refresh = this::refresh;
    }

    private LinearLayout tile(LinearLayout parent, float weight) {
        LinearLayout tile = ui.column();
        ui.pad(tile, 12, 14);
        tile.setBackground(ui.fill(WHITE, 17));
        tile.setMinimumHeight(ui.dp(148));
        parent.addView(tile, new LinearLayout.LayoutParams(0, -2, weight));
        return tile;
    }

    private void shortcut(LinearLayout body, Icon icon, Page page) {
        ui.entry(ui.group(body), icon, page.title, "", () -> app.navigate(page));
    }

    private void label(LinearLayout parent, String title, Icon icon) {
        LinearLayout row = ui.row();
        ui.icon(row, icon, TEAL, 18);
        ui.space(row, 6);
        ui.expand(ui.text(row, title, 13, SUB, true));
        parent.addView(row);
        ui.space(parent, 5);
    }

    private TextView metric(LinearLayout parent, String title, Icon icon) {
        label(parent, title, icon);
        return ui.text(parent, "", 21, INK, true);
    }

    private TextView resource(LinearLayout parent, String title, Icon icon) {
        label(parent, title, icon);
        return ui.text(parent, "", 13, INK, true);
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
                ? "Isolated session" : "Compatibility Mode / Not isolated";
        update(detail, active ? description : stopped && core.status.equals("Stopped")
                ? "Press Start to resume Linux" : stopped ? core.status : "Setting up your environment");
        String action = stopped ? "Start" : "Stop";
        if (!action.contentEquals(power.getText())) {
            update(power, action);
            power.setTextColor(stopped ? INK : WHITE);
            power.setBackground(ui.fill(stopped ? MINT : 0x24ffffff, 13));
            power.setLayoutParams(new LinearLayout.LayoutParams(stopped ? -1 : -2, -2));
            shell.setVisibility(stopped ? View.GONE : View.VISIBLE);
        }
        update(tasks, String.valueOf(active ? core.session.processes().size() : 0));
        long elapsed = active && core.startedAt > 0 ? SystemClock.elapsedRealtime() - core.startedAt : 0;
        update(uptime, DateUtils.formatElapsedTime(elapsed / 1000));
        disk.restat(app.getFilesDir().getPath());
        usage(spaceBar, storage, disk.getTotalBytes(), disk.getAvailableBytes());
        app.getSystemService(ActivityManager.class).getMemoryInfo(memory);
        usage(memoryBar, ram, memory.totalMem, memory.availMem);
    }
}

package dev.linoid.core;

import static dev.linoid.core.Ui.*;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.widget.ImageView;
import android.widget.LinearLayout;

final class ApplicationsPane {
    private final MainActivity app;
    private final Ui ui;

    ApplicationsPane(MainActivity app, LinearLayout body) {
        this.app = app;
        ui = app.ui;
        var core = app.core;
        int revision = core.shortcuts.revision();
        app.refresh = () -> {
            if (revision != core.shortcuts.revision()) app.render();
        };
        var status = ui.text(body, "Loading...", 14, SUB, false);
        app.files.execute(() -> {
            var catalog = new AppCatalog(core.fedora.root, core.username());
            var icons = new AppIcons(catalog);
            app.runOnUiThread(() -> {
                if (!body.isAttachedToWindow()) return;
                body.removeView(status);
                var list = ui.group(body);
                for (var item : catalog.items) row(list, item, icons);
                if (catalog.incomplete) ui.text(body, "Some apps could not be read.", 13, RED, false);
            });
        });
    }

    private void row(LinearLayout list, AppCatalog.Item item, AppIcons icons) {
        var row = ui.line(list);
        ImageView icon = new ImageView(app);
        row.addView(icon, ui.dp(36), ui.dp(36));
        app.files.execute(() -> {
            Bitmap bitmap = icons.image(item, ui.dp(36));
            icon.post(() -> icon.setImageBitmap(bitmap));
        });
        ui.space(row, 12);
        ui.expand(ui.single(ui.text(row, item.name(), 16, INK, true)));
        if (item.launchable()) {
            ui.click(row, () -> app.openApplication(item));
            ui.tool(row, Icon.PIN, "Add " + item.name() + " to Home screen",
                    () -> app.core.shortcuts.pin(app, item, icons));
        } else ui.click(row, () -> details(item.desktop()));
        if (item.desktop() != null) row.setOnLongClickListener(view -> { details(item.desktop()); return true; });
    }

    private void details(DesktopEntry entry) {
        String message = entry.terminal() ? "Terminal app" : entry.workload() == null ? "Launch unavailable" : entry.comment();
        if (!entry.command().isEmpty()) message += (message.isEmpty() ? "" : "\n\n") + entry.command();
        new AlertDialog.Builder(app).setTitle(entry.name()).setMessage(message)
                .setNegativeButton("Close", null).setNeutralButton("Open folder",
                        (d, which) -> app.openFolder(entry.path().substring(0, entry.path().lastIndexOf('/')))).show();
    }
}

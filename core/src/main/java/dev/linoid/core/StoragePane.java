package dev.linoid.core;

import static dev.linoid.core.Ui.*;

import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.text.format.Formatter;
import android.widget.LinearLayout;

import java.util.LinkedHashMap;
import java.util.Map;

final class StoragePane {
    private final MainActivity app;
    private final CoreService core;
    private final Ui ui;
    private final LinearLayout body;
    private int scan = -1, transfer = -1;
    private boolean console;

    StoragePane(MainActivity app, LinearLayout body) {
        this.app = app;
        this.body = body;
        core = app.core;
        ui = app.ui;
        core.scanStorage();
        app.refresh = this::refresh;
    }

    private void open(String path) {
        app.location = path;
        app.navigate(MainActivity.Page.FILES);
    }

    private void refresh() {
        AndroidStorage storage = core.storage;
        if (scan == storage.revision && transfer == app.transfers.revision && console == storage.direct) return;
        scan = storage.revision;
        transfer = app.transfers.revision;
        console = storage.direct;
        body.removeAllViews();
        ui.title(body, "SHARED WITH ANDROID APPS");
        ui.item(body, Icon.FILES, "Linoid", "/" + AndroidStorage.SHARED, () -> open(AndroidStorage.SHARED));
        ui.text(body, "Choose Linoid in Android's file picker to open or save these files directly. Changes are visible to both systems.", 14, SUB, false);
        LinearLayout head = ui.row();
        body.addView(head);
        ui.expand(ui.title(head, "ANDROID VOLUMES"));
        ui.tool(head, Icon.REFRESH, "Refresh storage", core::scanStorage);
        if (storage.error != null) ui.text(ui.card(body), storage.error, 14, RED, false);
        for (var volume : storage.volumes) {
            LinearLayout card = ui.card(body);
            LinearLayout line = ui.row();
            card.addView(line);
            ui.icon(line, Icon.STORAGE, TEAL, 26);
            ui.space(line, 10);
            ui.expand(ui.text(line, volume.label(), 16, INK, true));
            if (console && volume.folder() != null) ui.icon(line, Icon.NEXT, TEAL, 22);
            ui.space(card, 10);
            if (volume.total() > 0) {
                ui.text(card, Formatter.formatShortFileSize(app, volume.free()) + " free of "
                        + Formatter.formatShortFileSize(app, volume.total()), 13, SUB, false);
                ui.space(card, 6);
            }
            if (console && volume.folder() != null) {
                String path = AndroidStorage.BASE + "/" + volume.name();
                ui.code(card, "/" + path);
                ui.space(card, 6);
                ui.text(card, "Live app folder  /  " + (volume.writable() ? "Read and write" : "Read only"), 14, TEAL, true);
                ui.click(card, () -> open(path));
            } else {
                ui.text(card, console ? "No app directory available" : "Live folders require a running native console", 14, SUB, false);
            }
            if (console && volume.shared() != null) {
                String path = AndroidStorage.BASE + "/" + volume.storageName();
                ui.item(body, Icon.FILES, "Shared volume", "/" + path, () -> open(path));
            }
        }
        ui.item(body, Icon.BRIDGE, "Android access", Build.VERSION.SDK_INT >= 30
                        ? "Manage all files access and notifications" : "Manage notifications",
                () -> app.navigate(MainActivity.Page.ACCESS));
        ui.text(body, "Android removes Linoid's app folders on uninstall. " + (Build.VERSION.SDK_INT >= 30
                ? "Shared volumes require all files access." : "Use the picker for files outside these folders."), 14, SUB, false);
        ui.title(body, "FILE TRANSFER");
        LinearLayout card = ui.card(body);
        ui.text(card, "Import a copy from Android", 17, INK, true);
        ui.space(card, 6);
        ui.text(card, "Use the system picker for Downloads, SD cards or USB drives. To export, open a file in Filesystem.", 14, SUB, false);
        ui.space(card, 14);
        LinearLayout actions = ui.row();
        card.addView(actions);
        ui.expand(ui.button(actions, "Import file", TEAL, WHITE, () -> app.transfers.pick(null)));
        ui.space(actions, 8);
        ui.expand(ui.button(actions, "Save folder", PALE, TEAL, app.transfers::bookmark));
        if (!app.transfers.status.isEmpty()) {
            ui.space(card, 10);
            ui.text(card, app.transfers.status, 14, INK, false);
        }
        LinearLayout saved = ui.column();
        body.addView(saved);
        app.files.execute(() -> {
            Map<Uri, String> folders = new LinkedHashMap<>();
            for (var permission : app.getContentResolver().getPersistedUriPermissions()) {
                Uri uri = permission.getUri();
                if (permission.isReadPermission() && DocumentsContract.isTreeUri(uri)) {
                    folders.put(uri, DocumentsContract.getTreeDocumentId(uri));
                }
            }
            app.runOnUiThread(() -> {
                if (!saved.isAttachedToWindow() || folders.isEmpty()) return;
                ui.title(saved, "SAVED PICKER LOCATIONS");
                folders.forEach((uri, label) -> {
                    LinearLayout row = ui.row();
                    ui.card(saved).addView(row);
                    ui.expand(ui.text(row, label, 15, INK, true));
                    ui.tool(row, Icon.FILES, "Select file from folder", () -> app.transfers.pick(uri));
                    ui.tool(row, Icon.CLOSE, "Forget folder", () -> app.transfers.forget(uri));
                });
            });
        });
    }
}

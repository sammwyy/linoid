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

    private void refresh() {
        AndroidStorage storage = core.storage;
        if (scan == storage.revision && transfer == app.transfers.revision && console == storage.direct) return;
        scan = storage.revision;
        transfer = app.transfers.revision;
        console = storage.direct;
        body.removeAllViews();
        LinearLayout head = ui.row();
        body.addView(head);
        ui.expand(ui.title(head, "BROWSE FOLDERS"));
        ui.tool(head, Icon.REFRESH, "Refresh storage", core::scanStorage);
        LinearLayout places = ui.group(body);
        String home = "home/" + core.username();
        ui.entry(places, Icon.USER, "Fedora home", "/" + home, () -> app.openFolder(home));
        ui.entry(places, Icon.FILES, "Shared with Android apps", "/" + AndroidStorage.SHARED,
                () -> app.openFolder(AndroidStorage.SHARED));
        boolean primary = false;
        for (var volume : storage.volumes) {
            if (console && volume.shared() != null) {
                boolean phone = "internal".equals(volume.name());
                primary |= phone;
                String path = AndroidStorage.BASE + "/" + volume.storageName();
                String free = volume.total() > 0 ? "  /  " + Formatter.formatShortFileSize(app, volume.free()) + " free" : "";
                ui.entry(places, Icon.STORAGE, phone ? "Phone storage" : volume.label(),
                        "/" + path + (volume.writable() ? free : "  /  Read only"), () -> app.openFolder(path));
            }
        }
        if (!console) {
            ui.entry(places, Icon.STORAGE, "Phone storage", "Available in a running native console", null);
        } else if (Build.VERSION.SDK_INT >= 30 && !primary) {
            ui.entry(places, Icon.STORAGE, "Phone storage", "Review access to Downloads, photos and more",
                    () -> app.navigate(MainActivity.Page.ACCESS));
        }
        if (storage.error != null) ui.text(body, storage.error, 14, RED, false);
        ui.text(body, "In Android's file picker, choose Linoid to edit shared files without making a copy.", 13, SUB, false);
        ui.space(body, 10);
        ui.title(body, "IMPORT FROM ANDROID");
        LinearLayout picker = ui.group(body);
        ui.entry(picker, Icon.IMPORT, "Import file", "Copy a file into the shared folder", () -> app.transfers.pick(null));
        ui.entry(picker, Icon.BOOKMARK, "Save folder", "Remember a location for future imports", app.transfers::bookmark);
        if (!app.transfers.status.isEmpty()) ui.text(body, app.transfers.status, 14, INK, false);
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
                ui.title(saved, "SAVED LOCATIONS");
                folders.forEach((uri, label) -> {
                    LinearLayout row = ui.row();
                    ui.card(saved).addView(row);
                    ui.expand(ui.text(row, label, 15, INK, true));
                    ui.tool(row, Icon.FILES, "Select file from folder", () -> app.transfers.pick(uri));
                    ui.tool(row, Icon.CLOSE, "Forget folder", () -> app.transfers.forget(uri));
                });
            });
        });
        LinearLayout privateFolders = null;
        for (var volume : storage.volumes) {
            if (!console || volume.folder() == null) continue;
            if (privateFolders == null) {
                ui.title(body, "LINOID APP FOLDERS");
                privateFolders = ui.group(body);
            }
            String path = AndroidStorage.BASE + "/" + volume.name();
            String label = "internal".equals(volume.name()) ? "On this phone" : volume.label();
            ui.entry(privateFolders, Icon.FILES, label, "/" + path + (volume.writable() ? "" : "  /  Read only"),
                    () -> app.openFolder(path));
        }
        if (privateFolders != null) ui.text(body, "Android removes these folders when you uninstall Linoid.", 13, SUB, false);
        if (Build.VERSION.SDK_INT >= 30 && primary) {
            ui.space(body, 14);
            ui.entry(ui.group(body), Icon.SETTINGS, "Manage storage access", "", () -> app.navigate(MainActivity.Page.ACCESS));
        }
    }
}

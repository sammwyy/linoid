package dev.linoid.core;

import static dev.linoid.core.Ui.*;

import android.Manifest;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

final class AndroidAccess {
    private final MainActivity app;
    private final TextView service, storage, notifications;

    AndroidAccess(MainActivity app, LinearLayout body) {
        this.app = app;
        Ui ui = app.ui;
        service = ui.text(body, "Missing service permissions. Reinstall Linoid.", 14, RED, true);
        ui.title(body, "OPTIONAL PERMISSIONS");
        if (Build.VERSION.SDK_INT >= 30) {
            storage = option(body, Icon.STORAGE, "All files access",
                    "Let Linux apps read and write shared storage.",
                    this::manageStorage);
        } else {
            storage = null;
        }
        notifications = option(body, Icon.ACTIVITY, "Notifications",
                "Stop Fedora or open pending windows.",
                this::manageNotifications);
        ui.space(body, 14);
        refresh();
    }

    private TextView option(LinearLayout body, Icon icon, String name, String detail, Runnable action) {
        Ui ui = app.ui;
        LinearLayout card = ui.card(body);
        LinearLayout row = ui.row();
        card.addView(row);
        ui.icon(row, icon, TEAL, 24);
        ui.space(row, 9);
        ui.expand(ui.text(row, name, 16, INK, true));
        ui.space(card, 8);
        ui.text(card, detail, 14, SUB, false);
        ui.space(card, 10);
        TextView button = ui.button(card, "", PALE, TEAL, action);
        button.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        return button;
    }

    private boolean granted(String permission) {
        return app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    boolean ready() {
        return granted(Manifest.permission.FOREGROUND_SERVICE)
                && (Build.VERSION.SDK_INT < 34 || granted(Manifest.permission.FOREGROUND_SERVICE_SPECIAL_USE));
    }

    void refresh() {
        service.setVisibility(ready() ? View.GONE : View.VISIBLE);
        if (Build.VERSION.SDK_INT >= 30) {
            update(storage, Environment.isExternalStorageManager() ? "Manage access" : "Review access");
        }
        boolean enabled = app.getSystemService(NotificationManager.class).areNotificationsEnabled();
        update(notifications, enabled ? "Manage notifications" : "Enable notifications");
    }

    private void manageStorage() {
        if (Build.VERSION.SDK_INT < 30) return;
        Runnable open = () -> settings(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri()));
        if (Environment.isExternalStorageManager()) open.run();
        else new AlertDialog.Builder(app).setTitle("Allow direct file access?")
                .setMessage("All programs in compatibility mode will be able to read, change and delete personal files in shared storage. This does not grant root or access to other apps' private data. You can use the file picker instead.")
                .setNegativeButton("Not now", null)
                .setPositiveButton("Open Android settings", (dialog, which) -> open.run()).show();
    }

    private void manageNotifications() {
        if (Build.VERSION.SDK_INT >= 33) {
            String permission = Manifest.permission.POST_NOTIFICATIONS;
            if (!granted(permission) && (!app.prefs.getBoolean("askedNotifications", false)
                    || app.shouldShowRequestPermissionRationale(permission))) {
                app.prefs.edit().putBoolean("askedNotifications", true).apply();
                app.requestPermissions(new String[]{permission}, 31);
                return;
            }
        }
        settings(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, app.getPackageName()));
    }

    private Uri packageUri() { return Uri.parse("package:" + app.getPackageName()); }

    private void settings(Intent intent) {
        try {
            app.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            Toast.makeText(app, "Open Android settings to manage Linoid permissions", Toast.LENGTH_LONG).show();
        }
    }
}

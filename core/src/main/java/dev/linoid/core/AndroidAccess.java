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
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

final class AndroidAccess {
    private final MainActivity app;
    private final TextView service, storage, notifications;

    AndroidAccess(MainActivity app, LinearLayout body) {
        this.app = app;
        Ui ui = app.ui;
        ui.title(body, "REQUIRED FOR STARTUP");
        LinearLayout base = ui.card(body);
        service = ui.text(base, "", 16, TEAL, true);
        ui.space(base, 6);
        ui.text(base, "Android grants the foreground service permissions at install time. Fedora uses private app storage.", 14, SUB, false);
        ui.space(base, 9);
        ui.text(base, "Internet is included for DNF and network tools. Offline setup needs no connection.", 14, SUB, false);
        ui.title(body, "OPTIONAL ANDROID INTEGRATIONS");
        if (Build.VERSION.SDK_INT >= 30) {
            storage = option(body, Icon.STORAGE, "All files access",
                    "Use Download, DCIM and other shared folders directly in compatibility mode. Without this, use Linoid in Android's file picker.",
                    this::manageStorage);
        } else {
            storage = null;
            ui.text(ui.card(body), "Android 10 supports app folders and the file picker. Choose Linoid in the picker to share files with Fedora. No storage permission is needed.", 14, SUB, false);
        }
        notifications = option(body, Icon.ACTIVITY, "Session notifications",
                "See runtime status and stop Linux from the notification shade. Denying this does not prevent startup.",
                this::manageNotifications);
        ui.text(body, "You can change these choices later in Settings. Permissions apply to all Linux profiles.", 13, SUB, false);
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
        boolean required = ready();
        update(service, required ? "Session service  /  Granted" : "Missing service permissions. Reinstall Core.");
        service.setTextColor(required ? TEAL : RED);
        if (Build.VERSION.SDK_INT >= 30) {
            update(storage, Environment.isExternalStorageManager() ? "Allowed  /  Manage access" : "Review all files access");
        }
        boolean enabled = app.getSystemService(NotificationManager.class).areNotificationsEnabled();
        update(notifications, enabled ? "Allowed  /  Manage notifications" : "Enable notifications");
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

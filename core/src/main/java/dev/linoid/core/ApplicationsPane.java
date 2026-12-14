package dev.linoid.core;

import static dev.linoid.core.Ui.*;

import android.app.AlertDialog;
import android.system.ErrnoException;
import android.system.OsConstants;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class ApplicationsPane {
    private record Folder(String path, boolean exists) {}
    private static final int MAX_SIZE = 256 * 1024;
    private final MainActivity app;
    private final CoreService core;
    private final Ui ui;
    private final List<DesktopEntry> entries = new ArrayList<>();
    private final List<Folder> folders = new ArrayList<>();
    private final Set<String> seen = new HashSet<>();
    private int scanned;
    private boolean incomplete;

    ApplicationsPane(MainActivity app, LinearLayout body) {
        this.app = app;
        core = app.core;
        ui = app.ui;
        LinearLayout header = ui.row();
        body.addView(header);
        ui.expand(ui.title(header, "XDG APPLICATIONS"));
        ui.tool(header, Icon.REFRESH, "Refresh applications", app::render);
        TextView status = ui.text(body, "Looking for desktop entries...", 14, SUB, false);
        app.files.execute(() -> {
            scan("home/" + core.username() + "/.local/share/applications");
            for (String dir : DesktopEntry.DATA_DIRS.split(":")) scan(dir.substring(1) + "/applications");
            entries.sort(Comparator.comparing(DesktopEntry::name, String.CASE_INSENSITIVE_ORDER));
            app.runOnUiThread(() -> {
                if (!body.isAttachedToWindow()) return;
                body.removeView(status);
                LinearLayout list = ui.group(body);
                if (entries.isEmpty()) ui.text(ui.line(list), "No desktop applications found", 15, SUB, false);
                for (DesktopEntry entry : entries) {
                    ui.entry(list, Icon.APPS, entry.name(), entry.comment(), () -> details(entry));
                }
                if (incomplete) ui.text(body, "Some entries could not be read.", 13, RED, false);
                ui.title(body, "XDG PATHS");
                LinearLayout paths = ui.group(body);
                for (Folder folder : folders) {
                    ui.entry(paths, Icon.FILES, "/" + folder.path(), folder.exists() ? "" : "Not created",
                            folder.exists() ? () -> app.openFolder(folder.path()) : null);
                }
            });
        });
    }

    private void scan(String base) {
        ArrayDeque<String> pending = new ArrayDeque<>();
        pending.add(base);
        while (!pending.isEmpty()) {
            String folder = pending.remove();
            try {
                if (scanned >= 2048) { incomplete = true; return; }
                List<GuestFiles.Entry> files = GuestFiles.list(core.fedora.root, folder);
                if (folder.equals(base)) folders.add(new Folder(base, true));
                for (var file : files) {
                    if (++scanned > 2048) { incomplete = true; return; }
                    String path = folder + "/" + file.name();
                    if (file.directory()) pending.add(path);
                    if (file.directory() || !file.name().endsWith(".desktop")) continue;
                    // The first desktop ID wins, even when a user entry hides a system one.
                    if (!seen.add(path.substring(base.length() + 1).replace('/', '-'))) continue;
                    if (file.link() != null || file.size() > MAX_SIZE) { incomplete = true; continue; }
                    try {
                        int limit = (int) Math.max(1, file.size());
                        DesktopEntry item = DesktopEntry.parse(path, GuestFiles.inspect(core.fedora.root, path, limit).preview());
                        if (item != null) entries.add(item);
                    } catch (IOException | ErrnoException error) { incomplete = true; }
                }
            } catch (ErrnoException error) {
                if (error.errno == OsConstants.ENOENT && folder.equals(base)) folders.add(new Folder(base, false));
                else incomplete = true;
            } catch (IOException error) { incomplete = true; }
        }
    }

    private void details(DesktopEntry entry) {
        LinearLayout body = ui.column();
        ui.pad(body, 22, 14);
        ui.title(body, "DESKTOP ENTRY");
        ui.code(body, "/" + entry.path());
        if (!entry.command().isEmpty()) {
            ui.title(body, "EXEC");
            ui.code(body, entry.command());
        }
        var dialog = new AlertDialog.Builder(app).setTitle(entry.name()).setView(body)
                .setNegativeButton("Close", null).setNeutralButton("Open folder",
                        (d, which) -> app.openFolder(entry.path().substring(0, entry.path().lastIndexOf('/'))));
        Workload item = entry.workload();
        if (core.running() && core.backend == RuntimePolicy.Backend.ISOLATED && item != null) {
            dialog.setPositiveButton("Launch", (d, which) -> core.launchWorkload(item));
        }
        dialog.show();
    }
}

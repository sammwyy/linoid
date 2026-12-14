package dev.linoid.core;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import android.os.FileObserver;
import android.system.ErrnoException;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class AppShortcuts implements AutoCloseable {
    private final CoreService core;
    private final ShortcutManager manager;
    private final SharedPreferences settings;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable scan = this::scan;
    private volatile FileObserver observer;
    private Set<File> watching = new HashSet<>();
    private volatile boolean closed;
    private volatile int revision;

    AppShortcuts(CoreService core) {
        this.core = core;
        manager = core.getSystemService(ShortcutManager.class);
        settings = core.getSharedPreferences("shortcuts", Context.MODE_PRIVATE);
    }

    private static ComponentName component(Context context) {
        return new ComponentName(context, context.getPackageName() + ".Shortcut");
    }

    static String target(Context context, Intent intent) {
        // The exported launcher entry must never accept an arbitrary command.
        return component(context).equals(intent.getComponent()) && Intent.ACTION_VIEW.equals(intent.getAction())
                && (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0
                ? intent.getStringExtra("target") : null;
    }

    private ShortcutInfo shortcut(AppCatalog.Item item, AppIcons icons, int rank) {
        Intent intent = new Intent(Intent.ACTION_VIEW).setComponent(component(core))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("target", item.id());
        int size = Math.min(256, Math.min(manager.getIconMaxHeight(), manager.getIconMaxWidth()));
        // Android badges pinned shortcuts with the publisher's penguin.
        return new ShortcutInfo.Builder(core, item.id()).setShortLabel(item.name())
                .setIcon(Icon.createWithBitmap(icons.image(item, size)))
                .setActivity(new ComponentName(core, MainActivity.class)).setIntent(intent).setRank(rank).build();
    }

    void pin(MainActivity app, AppCatalog.Item item, AppIcons icons) {
        worker.execute(() -> {
            var shortcut = shortcut(item, icons, 0);
            core.main.post(() -> {
                if (app.core != core || !app.hasWindowFocus()) return;
                try {
                    if (manager.isRequestPinShortcutSupported() && manager.requestPinShortcut(shortcut, null)) return;
                } catch (IllegalStateException | IllegalArgumentException unavailable) {
                    Log.w("Linoid", "Could not pin shortcut", unavailable);
                }
                Toast.makeText(app, "Launcher cannot add this shortcut", Toast.LENGTH_SHORT).show();
            });
        });
    }

    boolean automatic() { return settings.getBoolean("automatic", true); }
    boolean suggest() { return settings.getBoolean("suggest", false); }

    void used(String id) {
        manager.reportShortcutUsed(id);
    }

    void configure(boolean automatic, boolean suggest) {
        var edit = settings.edit().putBoolean("automatic", automatic).putBoolean("suggest", suggest);
        if (!suggest) edit.remove("known:" + core.username()).remove("pending:" + core.username());
        edit.apply();
        refresh();
    }

    void refresh() {
        if (closed || core.username().isEmpty()) return;
        core.main.removeCallbacks(scan);
        core.main.postDelayed(scan, 450);
    }

    private void scan() {
        if (closed) return;
        worker.execute(() -> {
            try {
                if (closed || !core.fedora.installed()) return;
                var catalog = new AppCatalog(core.fedora.root, core.username());
                if (closed) return;
                observe(catalog);
                sync(catalog);
                revision++;
            } catch (RuntimeException unavailable) {
                Log.w("Linoid", "Could not refresh shortcuts", unavailable);
            }
        });
    }

    private void sync(AppCatalog catalog) {
        var icons = new AppIcons(catalog);
        Set<String> active = new HashSet<>(), pinned = new HashSet<>();
        List<ShortcutInfo> shortcuts = new ArrayList<>();
        for (var item : catalog.items) {
            if (!item.launchable()) continue;
            active.add(item.id());
            if (automatic() && shortcuts.size() < manager.getMaxShortcutCountPerActivity())
                shortcuts.add(shortcut(item, icons, shortcuts.size()));
        }
        List<String> removed = new ArrayList<>(), restored = new ArrayList<>();
        List<ShortcutInfo> updates = new ArrayList<>();
        for (var pin : manager.getPinnedShortcuts()) {
            String id = pin.getId();
            pinned.add(id);
            if (active.contains(id)) {
                if (!pin.isEnabled()) restored.add(id);
                if (shortcuts.stream().noneMatch(s -> s.getId().equals(id)))
                    updates.add(shortcut(catalog.find(id), icons, 0));
            } else if (pin.isEnabled() && id.startsWith("xdg:") && !catalog.incomplete) removed.add(id);
        }
        if (!removed.isEmpty()) manager.disableShortcuts(removed, "App no longer available");
        if (!restored.isEmpty()) manager.enableShortcuts(restored);
        if (!automatic()) manager.removeAllDynamicShortcuts();
        else if (!manager.setDynamicShortcuts(shortcuts)) Log.i("Linoid", "Launcher update deferred");
        if (!updates.isEmpty()) manager.updateShortcuts(updates);
        if (!suggest() || catalog.incomplete) return;
        String known = "known:" + catalog.profile, queue = "pending:" + catalog.profile;
        Set<String> pending = new HashSet<>(settings.getStringSet(queue, Set.of()));
        pending.retainAll(active);
        Set<String> previous = settings.getStringSet(known, null);
        if (previous != null) for (String id : active) {
            if (id.startsWith("xdg:") && !previous.contains(id)) pending.add(id);
        }
        pending.removeAll(pinned);
        settings.edit().putStringSet(known, active).putStringSet(queue, pending).apply();
    }

    int revision() { return revision; }

    void offerNext(MainActivity app) {
        if (!suggest() || !app.hasWindowFocus()) return;
        String queue = "pending:" + core.username();
        if (settings.getStringSet(queue, Set.of()).isEmpty()) return;
        worker.execute(() -> {
            var catalog = new AppCatalog(core.fedora.root, core.username());
            var pending = new HashSet<>(settings.getStringSet(queue, Set.of()));
            if (closed || pending.isEmpty() || !suggest()) return;
            String id = pending.iterator().next();
            pending.remove(id);
            settings.edit().putStringSet(queue, pending).apply();
            var item = catalog.find(id);
            if (item == null || !item.launchable()) return;
            var icons = new AppIcons(catalog);
            core.main.post(() -> {
                if (!closed && app.core == core && suggest()) pin(app, item, icons);
            });
        });
    }

    private synchronized void observe(AppCatalog catalog) {
        if (closed) return;
        var dirs = new HashSet<File>();
        for (String folder : catalog.directories) {
            // Watch the nearest existing parent for the first install into a new prefix.
            while (!folder.isEmpty() && dirs.size() < 128) {
                try (var ignored = GuestFiles.resolve(catalog.root, folder)) {
                    dirs.add(catalog.root.resolve(folder).toFile());
                    break;
                } catch (IOException | ErrnoException missing) {
                    int slash = folder.lastIndexOf('/');
                    if (slash < 0) break;
                    folder = folder.substring(0, slash);
                }
            }
        }
        if (dirs.equals(watching)) return;
        watching = dirs;
        if (observer != null) observer.stopWatching();
        if (dirs.isEmpty()) return;
        int mask = FileObserver.CREATE | FileObserver.CLOSE_WRITE
                | FileObserver.MOVED_TO | FileObserver.MOVED_FROM | FileObserver.DELETE
                | FileObserver.DELETE_SELF | FileObserver.MOVE_SELF;
        observer = new FileObserver(new ArrayList<>(dirs), mask) {
            @Override public void onEvent(int event, String path) {
                if ((event & mask) == 0) return;
                core.main.post(AppShortcuts.this::refresh);
            }
        };
        observer.startWatching();
    }

    @Override public synchronized void close() {
        closed = true;
        core.main.removeCallbacks(scan);
        if (observer != null) observer.stopWatching();
        worker.shutdownNow();
    }
}

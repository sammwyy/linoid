package dev.linoid.core;

import android.system.ErrnoException;
import android.system.OsConstants;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** A single view of XDG precedence for Applications and launcher intents. */
final class AppCatalog {
    record Item(String id, String name, DesktopEntry desktop) {
        boolean launchable() { return desktop == null || desktop.workload() != null; }
    }

    static final Item TERMINAL = new Item("terminal", "Terminal", null);
    static final Item FILES = new Item("files", "Files", null);
    final List<Item> items = new ArrayList<>();
    final List<String> bases = new ArrayList<>();
    final Set<String> directories = new HashSet<>();
    final Path root;
    final String profile;
    boolean incomplete;
    private final Set<String> seen = new HashSet<>();
    private int scanned;

    AppCatalog(Path root, String profile) {
        this.root = root;
        this.profile = profile;
        bases.add("home/" + profile + "/.local/share");
        for (String base : DesktopEntry.DATA_DIRS.split(":")) bases.add(base.substring(1));
        for (String base : bases) scan(base + "/applications");
        items.sort(Comparator.comparing(Item::name, String.CASE_INSENSITIVE_ORDER));
        items.add(0, FILES);
        items.add(0, TERMINAL);
    }

    Item find(String id) {
        for (Item item : items) if (item.id().equals(id)) return item;
        return null;
    }

    private void scan(String base) {
        ArrayDeque<String> pending = new ArrayDeque<>();
        pending.add(base);
        while (!pending.isEmpty()) {
            String folder = pending.remove();
            directories.add(folder);
            try {
                if (scanned >= 2048) { incomplete = true; return; }
                for (var file : GuestFiles.list(root, folder)) {
                    if (++scanned > 2048) { incomplete = true; return; }
                    String path = folder + "/" + file.name();
                    if (file.directory()) pending.add(path);
                    if (file.directory() || !file.name().endsWith(".desktop")) continue;
                    // Hidden user entries must shadow system entries too.
                    if (!seen.add(path.substring(base.length() + 1).replace('/', '-'))) continue;
                    if (file.link() != null || file.size() > 256 * 1024) { incomplete = true; continue; }
                    try {
                        int limit = (int) Math.max(1, file.size());
                        DesktopEntry entry = DesktopEntry.parse(path, GuestFiles.inspect(root, path, limit).preview());
                        if (entry != null) items.add(new Item("xdg:" + profile + ":" + entry.id(), entry.name(), entry));
                    } catch (IOException | ErrnoException error) { incomplete = true; }
                }
            } catch (ErrnoException error) {
                if (error.errno != OsConstants.ENOENT || !folder.equals(base)) incomplete = true;
            } catch (IOException error) { incomplete = true; }
        }
    }
}

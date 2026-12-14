package dev.linoid.core;

import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.DocumentsContract;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class AndroidStorage {
    static final String BASE = "mnt/android";
    static final String SHARED = BASE + "/" + StorageName.ROOT;
    record Volume(String label, String name, Path folder, Path shared, boolean writable, long free, long total) {
        String storageName() { return "internal".equals(name) ? "storage" : "storage-" + name; }
    }
    record Location(Path root, String relative) {}

    private final Context context;
    private final Path root;
    final StorageManager manager;
    volatile List<Volume> volumes = Collections.emptyList();
    volatile String error;
    volatile boolean direct;
    volatile int revision;

    AndroidStorage(Context context, Path root) {
        this.context = context;
        this.root = root;
        manager = context.getSystemService(StorageManager.class);
    }

    // Never trust a symlink created in the guest. The Android browser opens
    // the directory returned by the framework, not the guest's link target.
    Location locate(String relative) {
        if (direct) for (Volume volume : volumes) {
            String prefix = BASE + "/" + volume.name();
            Path target = volume.folder();
            if (relative.equals(BASE + "/" + volume.storageName()) || relative.startsWith(BASE + "/" + volume.storageName() + "/")) {
                target = volume.shared();
                prefix = BASE + "/" + volume.storageName();
            }
            if (target == null) continue;
            if (relative.equals(prefix)) return new Location(target, "");
            if (relative.startsWith(prefix + "/")) return new Location(target, relative.substring(prefix.length() + 1));
        }
        return new Location(root, relative);
    }

    private void ensureDirectory(String parent, String name) throws IOException, ErrnoException {
        try {
            GuestFiles.create(root, parent, name, true);
        } catch (ErrnoException exists) {
            if (exists.errno != OsConstants.EEXIST) throw exists;
            try (var dir = GuestFiles.resolve(root, parent + "/" + name)) {
                if (!OsConstants.S_ISDIR(Os.fstat(dir.getFileDescriptor()).st_mode)) {
                    throw new IOException("Not a directory: " + name);
                }
            }
        }
    }

    private boolean link(String name, File folder) throws IOException, ErrnoException {
        try (var dir = GuestFiles.resolve(root, BASE)) {
            String path = "/proc/self/fd/" + dir.getFd() + "/" + name;
            try {
                Os.symlink(folder.getAbsolutePath(), path);
                return true;
            } catch (ErrnoException exists) {
                if (exists.errno != OsConstants.EEXIST) throw exists;
                return OsConstants.S_ISLNK(Os.lstat(path).st_mode) && Os.readlink(path).equals(folder.getAbsolutePath());
            }
        }
    }

    void scan() {
        List<Volume> found = new ArrayList<>();
        error = null;
        try {
            ensureDirectory("mnt", "android");
            ensureDirectory(BASE, StorageName.ROOT);
            if (revision == 0) context.getContentResolver().notifyChange(
                    DocumentsContract.buildRootsUri(context.getPackageName() + ".documents"), null);
            File[] folders = direct ? context.getExternalFilesDirs(null) : new File[0];
            for (StorageVolume volume : manager.getStorageVolumes()) {
                String name = StorageName.volume(volume.isPrimary(), volume.getUuid());
                Path path = null;
                boolean writable = Environment.MEDIA_MOUNTED.equals(volume.getState());
                if (name != null && (writable || Environment.MEDIA_MOUNTED_READ_ONLY.equals(volume.getState()))) {
                    for (File folder : folders) {
                        if (folder == null || !volume.equals(manager.getStorageVolume(folder)) || !folder.isDirectory()) continue;
                        if (link(name, folder)) path = folder.toPath();
                        else error = "Path already in use: /" + BASE + "/" + name;
                        break;
                    }
                }
                long free = 0, total = 0;
                File dir = Build.VERSION.SDK_INT >= 30 ? volume.getDirectory() : path == null ? null : path.toFile();
                if (dir != null) {
                    try {
                        var stats = new StatFs(dir.getPath());
                        free = stats.getAvailableBytes();
                        total = stats.getTotalBytes();
                    } catch (IllegalArgumentException unavailable) {
                        // A removable device may disappear between enumeration and statfs.
                    }
                }
                Path shared = null;
                if (Build.VERSION.SDK_INT >= 30 && direct && name != null && dir != null
                        && Environment.isExternalStorageManager(dir) && dir.canRead()) {
                    String alias = volume.isPrimary() ? "storage" : "storage-" + name;
                    if (link(alias, dir)) shared = dir.toPath();
                    else error = "Path already in use: /" + BASE + "/" + alias;
                }
                found.add(new Volume(volume.getDescription(context), name, path, shared, writable, free, total));
            }
        } catch (IOException | ErrnoException | RuntimeException failure) {
            error = "Storage unavailable: " + failure.getMessage();
        }
        volumes = Collections.unmodifiableList(found);
        revision++;
    }
}

package dev.linoid.core;

import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

final class GuestFiles {
    record Page(String[] entries, String preview) {}
    record Entry(String name, boolean directory, String link, long size, int mode) {}

    static List<Workload> catalog(Path root, boolean services) throws IOException, ErrnoException {
        String folder = services ? Workload.SERVICES : Workload.APPLICATIONS;
        List<Workload> entries = new ArrayList<>();
        try {
            String[] names = inspect(root, folder).entries();
            if (names == null) throw new IOException("Invalid catalog directory");
            for (String file : names) {
                Workload item;
                if (services) item = Workload.service(file);
                else if (file.endsWith(".desktop")) {
                    try {
                        item = Workload.desktop(inspect(root, folder + "/" + file).preview());
                    } catch (ErrnoException | IOException unreadable) {
                        continue;
                    }
                } else continue;
                if (item != null) entries.add(item);
            }
        } catch (ErrnoException error) {
            if (error.errno != OsConstants.ENOENT) throw error;
        }
        return entries;
    }

    // Pin each parent before opening the next component. Guest paths may
    // change concurrently and absolute symlinks refer to a different root.
    private static ParcelFileDescriptor open(String path) throws IOException, ErrnoException {
        FileDescriptor fd;
        try {
            fd = Os.open(path, OsConstants.O_RDONLY | OsConstants.O_NOFOLLOW
                    | OsConstants.O_CLOEXEC | OsConstants.O_NONBLOCK, 0);
        } catch (ErrnoException e) {
            if (e.errno == OsConstants.ELOOP) {
                throw new IOException("Symbolic link (not followed): " + Os.readlink(path));
            }
            throw e;
        }
        try {
            return ParcelFileDescriptor.dup(fd);
        } finally {
            Os.close(fd);
        }
    }

    static ParcelFileDescriptor resolve(Path root, String relative) throws IOException, ErrnoException {
        ParcelFileDescriptor dir = open(root.toString());
        try {
            if (!relative.isEmpty()) {
                for (String part : relative.split("/")) {
                    if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                        throw new IOException("Invalid component");
                    }
                    ParcelFileDescriptor next = open("/proc/self/fd/" + dir.getFd() + "/" + part);
                    dir.close();
                    dir = next;
                }
            }
            return dir;
        } catch (Exception failure) {
            dir.close();
            throw failure;
        }
    }

    static void importFile(Path root, String directory, String name, InputStream source)
            throws IOException, ErrnoException {
        try (var dir = resolve(root, directory)) {
            String path = "/proc/self/fd/" + dir.getFd() + "/" + StorageName.checked(name);
            var fd = Os.open(path, OsConstants.O_WRONLY | OsConstants.O_CREAT | OsConstants.O_EXCL
                    | OsConstants.O_NOFOLLOW | OsConstants.O_CLOEXEC, 0600);
            try {
                byte[] buffer = new byte[65536];
                int count;
                while ((count = source.read(buffer)) != -1) {
                    for (int i = 0; i < count;) i += Os.write(fd, buffer, i, count - i);
                }
            } finally {
                Os.close(fd);
            }
        }
    }

    static void exportFile(Path root, String relative, OutputStream target) throws IOException, ErrnoException {
        try (var file = resolve(root, relative)) {
            var fd = file.getFileDescriptor();
            if (!OsConstants.S_ISREG(Os.fstat(fd).st_mode)) throw new IOException("Select a regular file");
            byte[] buffer = new byte[65536];
            int count;
            while ((count = Os.read(fd, buffer, 0, buffer.length)) > 0) target.write(buffer, 0, count);
        }
    }

    static List<Entry> list(Path root, String relative) throws IOException, ErrnoException {
        try (var dir = resolve(root, relative)) {
            String base = "/proc/self/fd/" + dir.getFd();
            String[] names = new File(base).list();
            if (names == null) throw new IOException("Directory unavailable");
            List<Entry> entries = new ArrayList<>(names.length);
            for (String name : names) {
                String path = base + "/" + name;
                try {
                    var stat = Os.lstat(path);
                    String link = OsConstants.S_ISLNK(stat.st_mode) ? Os.readlink(path) : null;
                    entries.add(new Entry(name, OsConstants.S_ISDIR(stat.st_mode), link,
                            stat.st_size, stat.st_mode & 0777));
                } catch (ErrnoException e) {
                    if (e.errno != OsConstants.ENOENT) throw e;
                }
            }
            entries.sort(Comparator.comparing(Entry::directory).reversed()
                    .thenComparing(Entry::name, String.CASE_INSENSITIVE_ORDER));
            return entries;
        }
    }

    static void create(Path root, String relative, String name, boolean folder) throws IOException, ErrnoException {
        if (name.codePoints().allMatch(Character::isWhitespace) || name.equals(".") || name.equals("..")
                || name.contains("/") || name.contains("\0")) {
            throw new IOException("Enter one file or directory name");
        }
        try (var dir = resolve(root, relative)) {
            String path = "/proc/self/fd/" + dir.getFd() + "/" + name;
            if (folder) Os.mkdir(path, 0700);
            else Os.close(Os.open(path, OsConstants.O_WRONLY | OsConstants.O_CREAT | OsConstants.O_EXCL
                    | OsConstants.O_NOFOLLOW | OsConstants.O_CLOEXEC, 0600));
        }
    }

    static Page inspect(Path root, String relative) throws IOException, ErrnoException {
        try (var dir = resolve(root, relative)) {
            int mode = Os.fstat(dir.getFileDescriptor()).st_mode;
            if (OsConstants.S_ISDIR(mode)) {
                String[] entries = new File("/proc/self/fd/" + dir.getFd()).list();
                if (entries == null) throw new IOException("Directory unavailable");
                Arrays.sort(entries);
                return new Page(entries, "");
            }
            if (!OsConstants.S_ISREG(mode)) throw new IOException("Not a regular file");
            byte[] data = new byte[8192];
            int count = Os.read(dir.getFileDescriptor(), data, 0, data.length);
            for (int i = 0; i < count; ++i) {
                if (data[i] == 0) return new Page(null, "Binary file");
            }
            return new Page(null, new String(data, 0, count, StandardCharsets.UTF_8));
        }
    }
}

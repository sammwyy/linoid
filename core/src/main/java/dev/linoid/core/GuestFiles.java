package dev.linoid.core;

import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class GuestFiles {
    record Page(String[] entries, String preview) {}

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

    static Page inspect(Path root, String relative) throws IOException, ErrnoException {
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
        } finally {
            dir.close();
        }
    }
}

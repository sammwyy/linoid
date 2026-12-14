package dev.linoid.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;

record Profile(String name) {
    Profile {
        if (name == null || !name.matches("[a-z][a-z0-9_-]{0,30}") || name.equals("root")) {
            throw new IllegalArgumentException("Use 1-31 lowercase letters, digits, - or _. Start with a letter. The name root is reserved.");
        }
    }

    String directory() { return "/home/" + name; }

    void enrollWheel(Path root) throws IOException {
        Path etc = root.resolve("etc");
        Path group = etc.resolve("group");
        if (!Files.isDirectory(etc, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(group, LinkOption.NOFOLLOW_LINKS) || Files.size(group) > 1024 * 1024) {
            throw new IOException("Invalid Fedora group file");
        }
        Path marker = etc.resolve(".linoid-wheel-" + name);
        if (Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) return;
        var lines = Files.readAllLines(group, StandardCharsets.UTF_8);
        for (int i = 0; i < lines.size(); i++) {
            String[] fields = lines.get(i).split(":", -1);
            if (fields.length != 4 || !fields[0].equals("wheel")) continue;
            if (!Arrays.asList(fields[3].split(",")).contains(name)) {
                lines.set(i, lines.get(i) + (fields[3].isEmpty() ? "" : ",") + name);
                Path temp = Files.createTempFile(etc, ".group-", ".tmp");
                try {
                    Files.write(temp, lines, StandardCharsets.UTF_8);
                    Files.setPosixFilePermissions(temp, Files.getPosixFilePermissions(group));
                    Files.move(temp, group, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temp);
                }
            }
            Files.createFile(marker);
            return;
        }
    }

    Path prepare(Path root) throws IOException {
        Path parent = root.resolve("home");
        if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Missing Fedora home directory");
        }
        Path home = parent.resolve(name);
        Path previous = root.resolveSibling("console");
        if (Files.isDirectory(previous, LinkOption.NOFOLLOW_LINKS)) {
            Path target = Files.exists(home, LinkOption.NOFOLLOW_LINKS) ? parent.resolve("previous-console") : home;
            Files.move(previous, target);
        }
        if (!Files.exists(home, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(home);
        if (!Files.isDirectory(home, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid profile directory");
        return home;
    }
}

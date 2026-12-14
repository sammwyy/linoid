package dev.linoid.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

record Profile(String name) {
    Profile {
        if (name == null || !name.matches("[a-z][a-z0-9_-]{0,30}") || name.equals("root")) {
            throw new IllegalArgumentException("Use 1-31 lowercase letters, digits, - or _. Start with a letter. The name root is reserved.");
        }
    }

    String directory() { return "/home/" + name; }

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

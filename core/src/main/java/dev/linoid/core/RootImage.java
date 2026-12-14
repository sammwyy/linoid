package dev.linoid.core;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class RootImage {
    static String readText(InputStream source) throws IOException {
        byte[] bytes = new byte[4096];
        int used = 0;
        while (used < bytes.length) {
            int count = source.read(bytes, used, bytes.length - used);
            if (count < 0) return new String(bytes, 0, used, StandardCharsets.UTF_8);
            used += count;
        }
        throw new IOException("Metadata exceeds 4095 bytes");
    }

    private static Path inside(Path root, String name) throws IOException {
        Path path = root.resolve(name);
        if (!path.normalize().equals(path) || !path.startsWith(root) || path.equals(root)) {
            throw new IOException("Invalid image path: " + name);
        }
        return path;
    }

    static void install(InputStream source, Path target) throws IOException {
        Path stage = Files.createTempDirectory(target.getParent(), "install-");
        Map<Path, Path> hard = new LinkedHashMap<>();
        Map<Path, Path> symbolic = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(source))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (name.length() < 3 || name.charAt(1) != '/') throw new IOException("Invalid record");
                Path path = inside(stage, name.substring(2));
                Files.createDirectories(path.getParent());
                switch (name.charAt(0)) {
                    case 'd' -> Files.createDirectories(path);
                    case 's', 'h' -> {
                        String link = readText(zip);
                        if (name.startsWith("s")) symbolic.put(path, Paths.get(link));
                        else hard.put(path, inside(stage, link));
                    }
                    case 'x', 'f' -> {
                        Files.copy(zip, path);
                        if (name.startsWith("x") && !path.toFile().setExecutable(true, true)) {
                            throw new IOException("Cannot mark executable: " + name);
                        }
                    }
                    default -> throw new IOException("Invalid image entry");
                }
            }
            if (!Files.isRegularFile(stage.resolve("usr/bin/bash"))) throw new IOException("Incomplete root");
            boolean linksSupported = true;
            for (var link : hard.entrySet()) {
                Path path = link.getKey();
                Path original = link.getValue();
                if (linksSupported) {
                    try {
                        Files.createLink(path, original);
                        continue;
                    } catch (IOException | UnsupportedOperationException unavailable) {
                        if (!Files.isRegularFile(original) || Files.exists(path)) throw unavailable;
                        linksSupported = false;
                    }
                }
                // Android app storage can reject hard links even within the same directory.
                try (var data = Files.newInputStream(original)) {
                    Files.copy(data, path);
                }
                if (Files.getPosixFilePermissions(original).contains(PosixFilePermission.OWNER_EXECUTE)
                        && !path.toFile().setExecutable(true, true)) {
                    throw new IOException("Cannot mark executable: " + path);
                }
            }
            for (var link : symbolic.entrySet()) Files.createSymbolicLink(link.getKey(), link.getValue());
            Files.move(stage, target, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            if (Files.exists(stage)) removeTree(stage);
        }
    }

    static void removeTree(Path path) throws IOException {
        if (Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            try (var children = Files.newDirectoryStream(path)) {
                for (Path child : children) removeTree(child);
            }
        }
        Files.delete(path);
    }
}

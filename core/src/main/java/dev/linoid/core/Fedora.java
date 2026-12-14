package dev.linoid.core;

import android.content.Context;
import android.content.res.AssetManager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;

final class Fedora {
    final Path root;
    final Path home;
    final Path payload;
    private final Path cache;
    private final AssetManager assets;

    Fedora(Context context) {
        Path files = context.getFilesDir().toPath();
        root = files.resolve("fedora44");
        home = root.resolve("home/linoid");
        cache = context.getCacheDir().toPath();
        payload = Path.of(context.getApplicationInfo().nativeLibraryDir);
        assets = context.getAssets();
    }

    boolean installed() {
        return Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS);
    }

    void install() throws IOException {
        if (!installed()) {
            try (var dirs = Files.newDirectoryStream(root.getParent(), "install-*")) {
                for (Path stage : dirs) RootImage.removeTree(stage);
            }
            RootImage.install(assets.open("fedora.zip"), root);
        }
        if (!Files.isDirectory(home.getParent(), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Missing Fedora home directory");
        }
        Path previous = root.resolveSibling("console");
        if (Files.isDirectory(previous, LinkOption.NOFOLLOW_LINKS)) {
            Path target = Files.exists(home, LinkOption.NOFOLLOW_LINKS) ? home.resolveSibling("previous-console") : home;
            Files.move(previous, target);
        }
        if (!Files.exists(home, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(home);
        if (!Files.isDirectory(home, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid console home");
    }

    String asset(String name) throws IOException {
        try (var stream = assets.open(name)) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8).trim();
        }
    }

    ProcessBuilder supervisor(String mode) {
        return new ProcessBuilder(payload.resolve("libsupervisor.so").toString(), mode);
    }

    Process start(boolean isolated, Map<String, String> bridge) throws IOException {
        ProcessBuilder builder = supervisor(isolated ? "isolated" : "console");
        Map<String, String> env = builder.environment();
        env.clear();
        env.putAll(bridge);
        env.put("LANG", "C");
        // Do not request optional restartable sequences under Android app seccomp.
        env.put("GLIBC_TUNABLES", "glibc.pthread.rseq=0");
        env.put("TERM", "xterm-256color");
        env.put("PS1", "fedora $ ");
        env.put("HISTFILE", "");
        if (isolated) {
            if (!installed()) throw new IOException("Prepare the Fedora root first");
            builder.directory(root.toFile());
            env.put("HOME", "/root");
            env.put("PATH", "/usr/local/bin:/usr/bin");
        } else {
            boolean compat = Files.isRegularFile(payload.resolve("libcompat-loader.so"));
            env.put("LOADER", payload.resolve(compat ? "libcompat-loader.so" : "libloader.so").toString());
            env.put("LINOID_ROOT", root.toString());
            env.put("TERMINFO", root.resolve("usr/share/terminfo").toString());
            Path libs = cache.resolve("console-libs");
            if (Files.exists(libs, LinkOption.NOFOLLOW_LINKS)) RootImage.removeTree(libs);
            Files.createDirectory(libs);
            for (String lib : asset("libraries").split(" ")) {
                String target = "lib" + lib + ".so";
                if (compat && lib.equals("libc.so.6")) target = "libcompat-c.so";
                if (compat && lib.equals("libtinfo.so.6")) target = "libcompat-tinfo.so";
                Files.createSymbolicLink(libs.resolve(lib), payload.resolve(target));
            }
            Path rc = libs.resolve("console.rc");
            try (var script = assets.open("console.rc")) {
                Files.copy(script, rc);
            }
            env.put("CONSOLE_RC", rc.toString());
            env.put("LIBS", libs.toString());
            env.put("PAYLOAD", payload.toString());
            env.put("HOME", home.toString());
            env.put("PWD", home.toString());
            env.put("PATH", "/nonexistent");
            env.put("TMPDIR", root.resolve("tmp").toString());
            builder.directory(home.toFile());
        }
        return builder.start();
    }
}

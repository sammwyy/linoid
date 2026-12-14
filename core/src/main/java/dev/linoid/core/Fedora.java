package dev.linoid.core;

import android.content.Context;
import android.content.res.AssetManager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

final class Fedora {
    final Path root;
    final Path payload;
    private final Path cache;
    private final AssetManager assets;
    private volatile Map<String, String> console = Collections.emptyMap();

    Fedora(Context context) {
        Path files = context.getFilesDir().toPath();
        root = files.resolve("fedora44");
        cache = context.getCacheDir().toPath();
        payload = Paths.get(context.getApplicationInfo().nativeLibraryDir);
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
    }

    String asset(String name) throws IOException {
        try (var stream = assets.open(name)) {
            return RootImage.readText(stream).trim();
        }
    }

    ProcessBuilder supervisor(String mode) {
        return new ProcessBuilder(payload.resolve("libsupervisor.so").toString(), mode);
    }

    private static Path directory(Path parent, String relative) throws IOException {
        for (String part : relative.split("/")) {
            parent = parent.resolve(part);
            if (!Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(parent);
            if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Not a directory: " + part);
        }
        return parent;
    }

    private void userManager(Map<String, String> env, Path home, Path libs) throws IOException {
        Path id = directory(root, "etc").resolve("machine-id");
        if (!Files.exists(id, LinkOption.NOFOLLOW_LINKS)) Files.createFile(id);
        if (!Files.isRegularFile(id, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid Fedora machine ID file");
        if (Files.size(id) == 0) {
            Files.write(id, (UUID.randomUUID().toString().replace("-", "") + "\n").getBytes(StandardCharsets.US_ASCII),
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        }
        directory(home, ".config/systemd/user");
        Path journal = directory(home, ".local/state/linoid");
        directory(libs, "systemd");
        Path bin = directory(libs, "bin");
        Files.createSymbolicLink(libs.resolve("systemctl"), payload.resolve("libsystemctl.so"));
        try (var script = assets.open("systemctl")) {
            Files.copy(script, bin.resolve("systemctl"));
        }
        if (!bin.resolve("systemctl").toFile().setExecutable(true, true)) throw new IOException("Cannot prepare systemctl");
        for (String name : new String[]{"journalctl", "systemd-notify"}) {
            Files.createSymbolicLink(bin.resolve(name), payload.resolve("lib" + name + ".so"));
        }
        String shared = "libsystemd-shared-259.5-1.fc44.so";
        Files.createSymbolicLink(libs.resolve(shared), payload.resolve(shared));
        env.put("XDG_RUNTIME_DIR", libs.toString());
        env.put("SYSTEMD_PAGER", "cat");
        env.put("SYSTEMD_OFFLINE", "0");
        env.put("LINOID_JOURNAL", journal.toString());
        env.put("LINOID_LIBRARIES", libs + ":" + root + "/usr/lib64:" + root + "/opt/linoid/lib64:" + root + "/opt/linoid/lib");
        env.put("PATH", bin + ":" + root + "/opt/linoid/bin:" + root + "/usr/local/bin:" + root + "/usr/bin");
        env.put("BASH_ENV", env.get("CONSOLE_RC"));
        env.put("LINOID_MANAGER", payload.resolve("libuser-manager.so").toString());
    }

    Process start(boolean isolated, Map<String, String> bridge, Profile profile) throws IOException {
        console = Collections.emptyMap();
        Path home = profile.prepare(root);
        Path sudo = directory(root, "usr/local/bin").resolve("sudo");
        if (!Files.exists(sudo, LinkOption.NOFOLLOW_LINKS)) {
            try (var script = assets.open("sudo")) {
                Files.copy(script, sudo);
            }
            if (!sudo.toFile().setExecutable(true, true)) throw new IOException("Cannot prepare sudo command");
        }
        profile.enrollWheel(root);
        ProcessBuilder builder = supervisor(isolated ? "isolated" : "console");
        Map<String, String> env = builder.environment();
        env.clear();
        env.putAll(bridge);
        env.put("LANG", "C.UTF-8");
        // Do not request optional restartable sequences under Android app seccomp.
        env.put("GLIBC_TUNABLES", "glibc.pthread.rseq=0");
        env.put("TERM", "xterm-256color");
        env.put("COLORTERM", "truecolor");
        env.put("LINOID_PROFILE", profile.name());
        env.put("USER", isolated ? "root" : profile.name());
        env.put("LOGNAME", env.get("USER"));
        env.put("XDG_DATA_HOME", profile.directory() + "/.local/share");
        env.put("XDG_DATA_DIRS", DesktopEntry.DATA_DIRS);
        env.put("PS1", "\\[\\e[1;32m\\]" + profile.name() + "@fedora " + (isolated ? "# " : "$ ")
                + "\\[\\e[0m\\]");
        env.put("HISTFILE", "");
        if (isolated) {
            if (!installed()) throw new IOException("Prepare the Fedora root first");
            builder.directory(root.toFile());
            env.put("HOME", profile.directory());
            env.put("PATH", "/usr/local/bin:/usr/bin");
        } else {
            boolean compat = Files.isRegularFile(payload.resolve("libcompat-loader.so"));
            env.put("LOADER", payload.resolve(compat ? "libcompat-loader.so" : "libloader.so").toString());
            env.put("LINOID_ROOT", root.toString());
            env.put("LINOID_REPOS", root.resolveSibling("linoid-repositories").toString());
            if (compat) env.put("LINOID_PATHS", payload.resolve("libpaths.so").toString());
            env.put("TERMINFO", root.resolve("usr/share/terminfo").toString());
            env.put("LOCPATH", root.resolve("usr/lib/locale").toString());
            if (compat && env.containsKey("LINOID_DNS")) {
                env.put("LINOID_NSS", payload.resolve("libresolver.so").toString());
            }
            Path libs = cache.resolve("console-libs");
            if (Files.exists(libs, LinkOption.NOFOLLOW_LINKS)) RootImage.removeTree(libs);
            Files.createDirectory(libs);
            if (compat) Files.createSymbolicLink(libs.resolve("libncursesw.so.6"), payload.resolve("libcompat-ncursesw.so"));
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
            if (compat) {
                try {
                    userManager(env, home, libs);
                } catch (IOException unavailable) {
                    env.put("LINOID_MANAGER_ERROR", "Cannot prepare user services; check profile directories");
                }
            }
            builder.directory(home.toFile());
        }
        Process process = builder.start();
        if (!isolated) console = Collections.unmodifiableMap(new HashMap<>(env));
        return process;
    }

    ProcessBuilder packageCommand(String command, String argument) throws IOException {
        var env = console;
        if (!env.containsKey("LINOID_PATHS")) throw new IOException("Package tools unavailable");
        var builder = new ProcessBuilder(env.get("LOADER"), "--library-path", env.get("LIBS"),
                "--preload", env.get("LINOID_PATHS"), "--argv0", "bash", payload.resolve("libbash.so").toString(),
                "--noprofile", "--norc", "-c", command, "linoid-packages", argument);
        builder.environment().clear();
        builder.environment().putAll(env);
        builder.environment().put("BASH_ENV", env.get("CONSOLE_RC"));
        builder.environment().put("TERM", "dumb");
        builder.environment().put("LC_ALL", "C.UTF-8");
        return builder.directory(root.toFile()).redirectErrorStream(true);
    }

    String serviceCommand(String action, String unit) throws IOException, InterruptedException {
        var env = console;
        if (!env.containsKey("LINOID_MANAGER")) {
            throw new IOException(env.getOrDefault("LINOID_MANAGER_ERROR", "User manager unavailable"));
        }
        boolean logs = action.equals("journal");
        boolean startup = action.equals("enable") || action.equals("disable");
        String client = logs ? "journalctl" : startup ? "bash" : "systemctl";
        var builder = new ProcessBuilder(env.get("LOADER"), "--library-path", env.get("LINOID_LIBRARIES"),
                "--preload", env.get("LINOID_PATHS"), "--argv0", client, payload.resolve("lib" + client + ".so").toString());
        builder.environment().clear();
        builder.environment().putAll(env);
        builder.environment().put("SYSTEMD_COLORS", "0");
        builder.environment().put("TERM", "dumb");
        builder.directory(root.toFile()).redirectErrorStream(true);
        var args = builder.command();
        if (startup) Collections.addAll(args, "--noprofile", "--norc", env.get("LIBS") + "/bin/systemctl");
        else args.add("--no-pager");
        if (!logs) args.add("--user");
        if (unit != null && !ServiceUnit.valid(unit)) {
            throw new IOException("Invalid unit name");
        }
        switch (action) {
            case "journal" -> {
                Path journal = Paths.get(env.get("LINOID_JOURNAL"));
                if (Files.notExists(journal.resolve("user.journal")) && Files.notExists(journal.resolve("previous.journal"))) return "";
                Collections.addAll(args, "--file=" + journal + "/*.journal", "-n40", "--reverse", "--output=short-iso");
                if (unit != null) args.add("--unit=" + unit);
            }
            case "list-units" -> Collections.addAll(args, "list-units", "--plain", "--all", "--no-legend", "--full");
            case "daemon-reload" -> args.add(action);
            case "start", "stop", "restart", "enable", "disable", "show" -> {
                if (unit == null) throw new IOException("Missing unit name");
                args.add(action);
                if (action.equals("show")) {
                    args.add("--property=Id,Description,LoadState,ActiveState,SubState,MainPID,ExecMainStatus,StatusText,UnitFileState");
                }
                args.add(unit);
            }
            default -> throw new IOException("Unknown service action");
        }
        Process process = builder.start();
        try (var output = process.getInputStream()) {
            process.getOutputStream().close();
            byte[] bytes = new byte[32768];
            int count = 0;
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(14);
            while (process.isAlive() || output.available() > 0) {
                if (System.nanoTime() > until) throw new IOException("Service request timed out; refresh to check state");
                if (count == bytes.length) throw new IOException("Service response too large");
                if (output.available() == 0) {
                    process.waitFor(40, TimeUnit.MILLISECONDS);
                    continue;
                }
                int n = output.read(bytes, count, bytes.length - count);
                if (n < 0) break;
                count += n;
            }
            String result = new String(bytes, 0, count, StandardCharsets.UTF_8).trim();
            if (process.exitValue() != 0) throw new IOException(result.isEmpty()
                    ? client + " exited with status " + process.exitValue() : result);
            return result;
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}

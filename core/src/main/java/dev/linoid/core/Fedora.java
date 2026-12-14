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
        env.put("LINOID_LIBRARIES", libs + ":" + root + "/usr/lib64:" + root + "/usr/lib64/libproxy:"
                + root + "/opt/linoid/lib64:" + root + "/opt/linoid/lib");
        env.put("PATH", bin + ":" + root + "/usr/local/bin:" + root + "/usr/bin:" + root + "/opt/linoid/bin");
        env.put("BASH_ENV", env.get("CONSOLE_RC"));
        env.put("LINOID_MANAGER", payload.resolve("libuser-manager.so").toString());
    }

    private void desktop(Map<String, String> env, Path libs) throws IOException {
        Path bin = directory(libs, "bin");
        Path theme = directory(libs, "share/icons/Adwaita");
        directory(theme, "16x16/ui");
        for (String name : new String[]{"index.theme", "icon-theme.cache"}) {
            try (var data = assets.open(name)) {
                Files.copy(data, theme.resolve(name));
            }
        }
        StringBuilder data = new StringBuilder(libs + "/share");
        for (String dir : DesktopEntry.DATA_DIRS.split(":")) data.append(':').append(root).append(dir);
        env.put("XDG_DATA_DIRS", data.toString());
        env.put("XDG_DATA_HOME", env.get("HOME") + "/.local/share");
        env.put("GSETTINGS_BACKEND", "memory");
        env.put("XKB_CONFIG_ROOT", root + "/usr/share/xkeyboard-config-2");
        env.put("QT_QPA_PLATFORM", "wayland");
        env.put("GDK_BACKEND", "wayland");
        Files.createSymbolicLink(libs.resolve("libwayland-client.so.0"), payload.resolve("libwayland-client.so"));
        Files.createSymbolicLink(libs.resolve("libexpat.so.1"), payload.resolve("libexpat.so"));
        Files.createSymbolicLink(libs.resolve("libdbus-1.so.3"), payload.resolve("libdbus.so"));
        Files.createSymbolicLink(bin.resolve("linoid-window"), payload.resolve("liblinoid-window.so"));
        String address = "unix:path=" + libs.resolve("bus");
        Path config = libs.resolve("session.conf");
        String policy = "<busconfig><type>session</type><listen>" + address + "</listen>"
                + "<auth>EXTERNAL</auth><policy context=\"default\"><allow own=\"*\"/>"
                + "<allow send_destination=\"*\"/><allow receive_sender=\"*\"/></policy></busconfig>";
        Files.write(config, policy.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW);
        env.put("LINOID_DBUS", payload.resolve("libdbus-daemon.so").toString());
        env.put("LINOID_DBUS_CONFIG", config.toString());
        env.put("DBUS_SESSION_BUS_ADDRESS", address);
        env.put("XDG_SESSION_TYPE", "tty");
        env.put("WAYLAND_DISPLAY", "wayland-0");
        Path kit = root.resolve("opt/linoid-graphics");
        if (Files.isDirectory(kit, LinkOption.NOFOLLOW_LINKS) && Files.isRegularFile(kit.resolve("toolkits.sha256"))) {
            for (String name : new String[]{"linoid-calculator", "linoid-analogclock", "yad"}) {
                Files.createSymbolicLink(bin.resolve(name), kit.resolve("bin/" + name));
            }
            env.put("LINOID_LIBRARIES", env.get("LINOID_LIBRARIES") + ":" + kit + "/lib64");
            env.put("QT_PLUGIN_PATH", kit + "/lib64/qt6/plugins");
            env.put("QT_WAYLAND_DISABLE_WINDOWDECORATION", "1");
            env.put("XKB_CONFIG_ROOT", kit + "/share/xkeyboard-config-2");
            env.put("GSETTINGS_SCHEMA_DIR", kit + "/share/glib-2.0/schemas");
            String fonts = "<fontconfig><include ignore_missing=\"yes\">" + root + "/etc/fonts/fonts.conf</include>"
                    + "<dir>" + kit + "/share/fonts</dir><cachedir>" + libs + "</cachedir></fontconfig>";
            Path fontconfig = libs.resolve("fonts.conf");
            Files.write(fontconfig, fonts.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW);
            env.put("FONTCONFIG_FILE", fontconfig.toString());
        }
    }

    Path runtimeDir() { return cache.resolve("console-libs"); }

    private void audio(Map<String, String> env, Path libs) throws IOException {
        Path pulse = directory(libs, "pulse");
        Path modules = directory(pulse, "lib");
        for (String name : asset("audio-libraries").split(" ")) {
            Files.createSymbolicLink(modules.resolve(name), payload.resolve("libaudio-" + name + ".so"));
        }
        for (String name : new String[]{"pacat", "paplay", "parec", "parecord", "pactl", "aplay", "arecord"}) {
            String binary = name.startsWith("a") ? "aplay" : name.equals("pactl") ? "pactl" : "pacat";
            Files.createSymbolicLink(libs.resolve("bin/" + name), payload.resolve("libaudio-" + binary + ".so"));
        }
        // Private local socket only. The daemon checks peer credentials; there
        // is no network listener, shared-memory transport or module loading API.
        String script = "load-module module-pipe-sink sink_name=android file=" + pulse + "/out"
                + " format=s16le channels=2 rate=48000 use_system_clock_for_timing=no\n"
                + "load-module module-pipe-source source_name=microphone file=" + pulse + "/in"
                + " format=s16le channels=1 rate=48000\n"
                + "load-module module-native-protocol-unix auth-cookie-enabled=no socket=" + pulse + "/native\n"
                + "set-default-sink android\nset-default-source microphone\n";
        Files.write(pulse.resolve("start.pa"), script.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW);
        Files.write(pulse.resolve("client.conf"), "enable-shm = no\nautospawn = no\n".getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.CREATE_NEW);
        String alsa = "pcm.pulse { type pulse }\nctl.pulse { type pulse }\n"
                + "pcm.!default { type pulse }\nctl.!default { type pulse }\n";
        Files.write(pulse.resolve("alsa.conf"), alsa.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW);
        env.put("PULSE_RUNTIME_PATH", pulse.toString());
        env.put("PULSE_STATE_PATH", pulse.toString());
        env.put("PULSE_CLIENTCONFIG", pulse + "/client.conf");
        env.put("PULSE_SERVER", "unix:" + pulse + "/native");
        env.put("PULSE_SOURCE", "microphone");
        env.put("PULSE_SINK", "android");
        env.put("ALSA_CONFIG_PATH", pulse + "/alsa.conf");
        env.put("ALSA_PLUGIN_DIR", modules.toString());
        env.put("LINOID_LIBRARIES", env.get("LINOID_LIBRARIES") + ":" + root + "/usr/lib64/pulseaudio:" + modules);
        env.put("LINOID_PULSE", payload.resolve("libaudio-pulseaudio.so").toString());
    }

    Process watchAudio() throws IOException {
        var env = console;
        if (!env.containsKey("LINOID_PULSE")) throw new IOException("Audio not configured");
        var builder = new ProcessBuilder(env.get("LOADER"), "--library-path", env.get("LINOID_LIBRARIES"),
                "--preload", env.get("LINOID_PRELOAD"), "--argv0", "linoid-audio",
                payload.resolve("libsource-watch.so").toString());
        builder.environment().clear();
        builder.environment().putAll(env);
        return builder.start();
    }

    Process graphics() throws IOException {
        var builder = supervisor("graphics");
        var env = builder.environment();
        env.clear();
        env.putAll(console);
        if (!env.containsKey("LINOID_LIBRARIES")) throw new IOException("Session environment unavailable");
        env.put("XDG_SESSION_TYPE", "wayland");
        env.put("XDG_CURRENT_DESKTOP", "Linoid");
        env.put("XDG_SESSION_DESKTOP", "linoid");
        env.put("GDK_BACKEND", "wayland");
        env.put("QT_QPA_PLATFORM", "wayland");
        env.put("SDL_VIDEODRIVER", "wayland");
        env.put("GSK_RENDERER", "cairo");
        env.put("QT_QUICK_BACKEND", "software");
        return builder.directory(Paths.get(env.get("HOME")).toFile()).start();
    }

    Process start(boolean isolated, Map<String, String> bridge, Profile profile) throws IOException {
        console = Collections.emptyMap();
        directory(root, "tmp");
        directory(root, "var/tmp");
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
            if (compat) {
                env.put("LINOID_NSS", payload.resolve("libresolver.so").toString());
                env.put("LINOID_PRELOAD", env.get("LINOID_PATHS") + ":" + env.get("LINOID_NSS"));
            }
            Path libs = runtimeDir();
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
                    desktop(env, libs);
                } catch (IOException unavailable) {
                    env.put("LINOID_MANAGER_ERROR", "Cannot prepare user services; check profile directories");
                }
                if (env.containsKey("LINOID_LIBRARIES")) {
                    try {
                        audio(env, libs);
                    } catch (IOException unavailable) {
                        android.util.Log.w("Linoid", "Audio setup failed", unavailable);
                    }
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

package dev.linoid.core;

import android.os.Build;
import android.system.Os;
import android.system.OsConstants;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

final class Diagnostics {
    record Report(String details, RuntimePolicy.Probe probe) {}

    private static String read(String path) {
        try {
            return new String(Files.readAllBytes(Path.of(path))).trim();
        } catch (IOException e) {
            return "Unavailable: " + e.getMessage();
        }
    }

    static Report inspect(Fedora fedora) {
        StringBuilder text = new StringBuilder();
        text.append("Android ").append(Build.VERSION.RELEASE).append(" / API ").append(Build.VERSION.SDK_INT)
                .append("\n").append(Build.SUPPORTED_ABIS[0]).append(" / ").append(Os.uname().release)
                .append("\nPage size: ").append(Os.sysconf(OsConstants._SC_PAGESIZE))
                .append("\nApp UID: ").append(Os.getuid())
                .append("\nSELinux: ").append(read("/proc/self/attr/current")).append("\n");
        for (String line : read("/proc/self/status").split("\n")) {
            if (line.matches("(Seccomp.*|CapEff|NoNewPrivs):.*")) text.append(line).append('\n');
        }
        String[] namespaces = Path.of("/proc/self/ns").toFile().list();
        text.append("Namespaces: ").append(Arrays.toString(namespaces)).append('\n');
        return new Report(text.toString(), probe(fedora, namespaces));
    }

    private static RuntimePolicy.Probe probe(Fedora fedora, String[] namespaces) {
        if (RuntimePolicy.missingNamespaces(namespaces)) {
            return new RuntimePolicy.Probe(false, "Missing user, PID or mount namespace");
        }
        try {
            Process probe = fedora.supervisor("probe").redirectErrorStream(true).start();
            if (!probe.waitFor(4, TimeUnit.SECONDS)) {
                probe.destroyForcibly();
                return new RuntimePolicy.Probe(false, "Namespace probe timed out");
            }
            try (var output = probe.getInputStream()) {
                return probe.exitValue() == 0
                        ? new RuntimePolicy.Probe(true, "Namespace creation succeeded")
                        : new RuntimePolicy.Probe(false, "Namespace probe exited " + probe.exitValue()
                                + ": " + new String(output.readAllBytes()).trim());
            }
        } catch (IOException | InterruptedException e) {
            return new RuntimePolicy.Probe(false, "Probe failed: " + e.getMessage());
        }
    }

    static String mounts() {
        return read("/proc/self/mounts");
    }
}

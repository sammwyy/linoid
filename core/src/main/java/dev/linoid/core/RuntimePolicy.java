package dev.linoid.core;

import java.util.Arrays;

final class RuntimePolicy {
    enum Backend { ISOLATED, CONSOLE }

    record Probe(boolean supported, String reason) {
        Backend choose(boolean strict) {
            if (supported) return Backend.ISOLATED;
            if (strict) throw new IllegalStateException("Isolation required: " + reason);
            return Backend.CONSOLE;
        }
    }

    static boolean missingNamespaces(String[] entries) {
        if (entries == null) return false;
        var names = Arrays.asList(entries);
        return !names.contains("user") || !names.contains("pid") || !names.contains("mnt");
    }

    static boolean canRetry(Backend backend, boolean strict, boolean ready, int code) {
        // Supervisor setup failure or SIGSYS, never a running guest's exit.
        return backend == Backend.ISOLATED && !strict && !ready && (code == 125 || code == 159);
    }
}

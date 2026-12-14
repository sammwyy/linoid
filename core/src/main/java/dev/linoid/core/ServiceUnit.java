package dev.linoid.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

record ServiceUnit(String name, String load, String active, String sub, String description) {
    private static final Pattern NAME = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9_.@-]{0,119}\\.service");

    static boolean valid(String name) { return name != null && NAME.matcher(name).matches(); }

    static List<ServiceUnit> list(String output) {
        List<ServiceUnit> units = new ArrayList<>();
        for (String line : output.split("\n")) {
            String[] fields = line.trim().split("\\s+", 5);
            if (fields.length >= 4 && valid(fields[0])) {
                units.add(new ServiceUnit(fields[0], fields[1], fields[2], fields[3], fields.length == 5 ? fields[4] : ""));
            }
        }
        return units;
    }

    static Map<String, String> properties(String output) {
        Map<String, String> values = new HashMap<>();
        for (String line : output.split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0) values.put(line.substring(0, eq), line.substring(eq + 1));
        }
        return values;
    }

    String title() { return name.substring(0, name.length() - ".service".length()); }
    boolean loaded() { return load.equals("loaded"); }
    boolean running() { return active.equals("active"); }
    boolean canStop() { return running() || active.equals("activating"); }
    boolean issue() { return !loaded() || active.equals("failed"); }

    String state() {
        if (!loaded() && !canStop()) return load.equals("not-found") ? "Missing" : "Invalid";
        return switch (active) {
            case "active" -> "Running";
            case "activating" -> sub.equals("auto-restart") ? "Restarting" : "Starting";
            case "deactivating" -> "Stopping";
            case "failed" -> "Failed";
            case "inactive" -> "Stopped";
            default -> "Unknown";
        };
    }
}

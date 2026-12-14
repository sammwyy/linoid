package dev.linoid.core;

import java.util.HashMap;
import java.util.Map;

record DesktopEntry(String path, String name, String comment, String command, boolean terminal) {
    static final String DATA_DIRS = "/usr/local/share:/opt/linoid/share:/usr/share";

    static DesktopEntry parse(String path, String text) {
        Map<String, String> entry = new HashMap<>();
        boolean active = false;
        for (String line : text.split("\\r?\\n")) {
            if (line.startsWith("[")) active = line.equals("[Desktop Entry]");
            int separator = line.indexOf('=');
            if (active && separator > 0) entry.put(line.substring(0, separator), line.substring(separator + 1));
        }
        String name = entry.getOrDefault("Name", "").trim();
        String command = entry.getOrDefault("Exec", "");
        if (!"Application".equals(entry.get("Type")) || name.isEmpty()
                || Boolean.parseBoolean(entry.get("Hidden")) || Boolean.parseBoolean(entry.get("NoDisplay"))
                || command.isEmpty() && !Boolean.parseBoolean(entry.get("DBusActivatable"))) return null;
        return new DesktopEntry(path, name, entry.getOrDefault("Comment", ""), command,
                Boolean.parseBoolean(entry.get("Terminal")));
    }

    Workload workload() { return terminal ? null : Workload.application(name, command); }
}

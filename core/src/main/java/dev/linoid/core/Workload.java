package dev.linoid.core;

import java.util.HashMap;
import java.util.Map;

record Workload(String name, String executable) {
    static final String SERVICES = "etc/linoid/services";
    static final String APPLICATIONS = "usr/share/applications";

    static Workload service(String file) {
        if (!file.matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127}")) return null;
        return new Workload(file, "/" + SERVICES + "/" + file);
    }

    static Workload desktop(String text) {
        Map<String, String> entry = new HashMap<>();
        boolean active = false;
        for (String line : text.split("\\r?\\n")) {
            if (line.startsWith("[")) active = line.equals("[Desktop Entry]");
            int separator = line.indexOf('=');
            if (active && separator > 0) entry.put(line.substring(0, separator), line.substring(separator + 1));
        }
        String name = entry.getOrDefault("Name", "");
        String command = entry.getOrDefault("Exec", "");
        if (!"Application".equals(entry.get("Type")) || name.codePoints().allMatch(Character::isWhitespace)
                || Boolean.parseBoolean(entry.get("Hidden")) || Boolean.parseBoolean(entry.get("NoDisplay"))
                || Boolean.parseBoolean(entry.get("Terminal"))) return null;
        // Only accept single executables. Never evaluate desktop entries as shell input.
        if (!command.matches("(/usr/bin/)?[a-zA-Z0-9_][a-zA-Z0-9_.+-]*( %[fFuU])?")) return null;
        String program = command.split(" ")[0];
        return new Workload(name, program.startsWith("/") ? program : "/usr/bin/" + program);
    }
}

package dev.linoid.core;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

record DesktopEntry(String path, String name, String comment, String command, String icon, boolean terminal) {
    static final String DATA_DIRS = "/usr/local/share:/opt/linoid/share:/opt/linoid-graphics/share:/usr/share";

    static DesktopEntry parse(String path, String text) {
        return parse(path, text, Locale.getDefault());
    }

    static DesktopEntry parse(String path, String text, Locale locale) {
        Map<String, String> entry = new HashMap<>();
        boolean active = false;
        for (String line : text.split("\\r?\\n")) {
            if (line.startsWith("[")) active = line.equals("[Desktop Entry]");
            int separator = line.indexOf('=');
            if (active && separator > 0) entry.put(line.substring(0, separator), line.substring(separator + 1));
        }
        String name = localized(entry, "Name", locale).trim();
        String command = entry.getOrDefault("Exec", "").trim();
        if (!"Application".equals(entry.get("Type")) || name.isEmpty()
                || Boolean.parseBoolean(entry.get("Hidden")) || Boolean.parseBoolean(entry.get("NoDisplay"))
                || command.isEmpty() && !Boolean.parseBoolean(entry.get("DBusActivatable"))) return null;
        return new DesktopEntry(path, name, localized(entry, "Comment", locale), command,
                localized(entry, "Icon", locale).trim(),
                Boolean.parseBoolean(entry.get("Terminal")));
    }

    private static String localized(Map<String, String> entry, String key, Locale locale) {
        String lang = locale.getLanguage();
        String local = entry.getOrDefault(key + "[" + lang + "_" + locale.getCountry() + "]",
                entry.getOrDefault(key + "[" + lang + "]", entry.getOrDefault(key, "")));
        return local.replace("\\s", " ").replace("\\\\", "\\");
    }

    String id() {
        String marker = "/applications/";
        int base = path.indexOf(marker);
        return (base < 0 ? path : path.substring(base + marker.length())).replace('/', '-');
    }

    Workload workload() { return terminal ? null : Workload.application(name, command); }
}

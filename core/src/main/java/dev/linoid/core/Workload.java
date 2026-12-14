package dev.linoid.core;

record Workload(String name, String executable) {
    static final String SERVICES = "etc/linoid/services";

    static Workload service(String file) {
        if (!file.matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127}")) return null;
        return new Workload(file, "/" + SERVICES + "/" + file);
    }

    static Workload desktop(String text) {
        DesktopEntry entry = DesktopEntry.parse("", text);
        return entry == null ? null : entry.workload();
    }

    static Workload application(String name, String command) {
        // Only accept single executables. Never evaluate desktop entries as shell input.
        if (!command.matches("(/usr/bin/)?[a-zA-Z0-9_][a-zA-Z0-9_.+-]*( %[fFuU])?")) return null;
        String program = command.split(" ")[0];
        return new Workload(name, program.startsWith("/") ? program : "/usr/bin/" + program);
    }
}

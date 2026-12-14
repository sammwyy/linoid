package dev.linoid.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

final class Session {
    private static final int LIMIT = 32768;
    final Process process;
    private final StringBuilder terminal = new StringBuilder();
    private final StringBuilder events = new StringBuilder();
    private final Map<Integer, String> jobs = new LinkedHashMap<>();
    private volatile Map<Integer, String> processes = Map.of();
    volatile boolean ready;
    volatile int shell;

    Session(Process process) {
        this.process = process;
    }

    static boolean valid(String line) {
        return !line.isEmpty() && line.indexOf('\n') < 0 && line.indexOf('\r') < 0
                && line.indexOf('\0') < 0 && line.getBytes(StandardCharsets.UTF_8).length < 4096;
    }

    void send(String line) {
        if (!valid(line)) throw new IllegalArgumentException("Invalid control record");
        if (line.startsWith("I")) {
            synchronized (this) {
                append(terminal, line.substring(1) + "\n");
            }
        }
        try {
            process.getOutputStream().write((line + "\n").getBytes(StandardCharsets.UTF_8));
            process.getOutputStream().flush();
        } catch (IOException e) {
            event("Control pipe: " + e.getMessage());
        }
    }

    private static void append(StringBuilder text, String value) {
        text.append(value);
        if (text.length() > LIMIT) text.delete(0, text.length() - LIMIT);
    }

    private synchronized void event(String value) {
        append(events, value + "\n");
    }

    synchronized String output() { return terminal.toString(); }
    synchronized String log() { return events.toString(); }
    synchronized Map<Integer, String> jobs() { return Map.copyOf(jobs); }
    Map<Integer, String> processes() { return processes; }

    void readOutput() {
        try (var input = new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
            char[] buffer = new char[2048];
            int n;
            while ((n = input.read(buffer)) != -1) {
                synchronized (this) {
                    append(terminal, new String(buffer, 0, n));
                    if (!ready && terminal.indexOf("fedora $ ") >= 0) ready = true;
                }
            }
        } catch (IOException e) {
            event("Output: " + e.getMessage());
        }
    }

    void readEvents() {
        Map<Integer, String> listing = new LinkedHashMap<>();
        try (var reader = new BufferedReader(new InputStreamReader(process.getErrorStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] fields = line.split(" ", 3);
                switch (fields[0]) {
                    case "BEGIN" -> listing.clear();
                    case "PID" -> listing.put(Integer.parseInt(fields[1]), fields[2]);
                    case "END" -> processes = Map.copyOf(listing);
                    default -> {
                        synchronized (this) {
                            event(line);
                            switch (fields[0]) {
                                case "SHELL" -> shell = Integer.parseInt(fields[1]);
                                case "RUN" -> jobs.put(Integer.parseInt(fields[1]), fields[2]);
                                case "EXIT" -> jobs.remove(Integer.parseInt(fields[1]));
                            }
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            event("Supervisor: " + e.getMessage());
        }
    }
}

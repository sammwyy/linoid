package dev.linoid.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

final class Session {
    private static final int LIMIT = 32768;
    final Process process;
    private final StringBuilder terminal = new StringBuilder();
    private final StringBuilder events = new StringBuilder();
    private long offset;
    private final Map<Integer, String> jobs = new LinkedHashMap<>();
    record Task(String name, long rssKiB) {}
    private volatile Map<Integer, Task> processes = Collections.emptyMap();
    volatile boolean ready;
    volatile int shell;
    volatile String tty;
    volatile String bus = "Unavailable";
    volatile Runnable listener;

    Session(Process process) {
        this.process = process;
    }

    static boolean valid(String line) {
        return !line.isEmpty() && line.indexOf('\n') < 0 && line.indexOf('\r') < 0
                && line.indexOf('\0') < 0 && line.getBytes(StandardCharsets.UTF_8).length < 4096;
    }

    void input(String keys) {
        byte[] bytes = keys.getBytes(StandardCharsets.UTF_8);
        String digits = "0123456789abcdef";
        for (int i = 0; i < bytes.length;) {
            StringBuilder frame = new StringBuilder("K");
            int end = Math.min(bytes.length, i + 1024);
            while (i < end) {
                int value = bytes[i++] & 255;
                frame.append(digits.charAt(value >> 4)).append(digits.charAt(value & 15));
            }
            send(frame.toString());
        }
    }

    void send(String line) {
        if (!valid(line)) throw new IllegalArgumentException("Invalid control record");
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
    record Chunk(long end, String text) {}

    synchronized Chunk since(long cursor) {
        if (cursor == offset) return null;
        int length = (int) Math.min(terminal.length(), offset - cursor);
        return new Chunk(offset, terminal.substring(terminal.length() - length));
    }
    synchronized String log() { return events.toString(); }
    synchronized Map<Integer, String> jobs() { return Collections.unmodifiableMap(new LinkedHashMap<>(jobs)); }
    Map<Integer, Task> processes() { return processes; }

    void readOutput() {
        try (var input = new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
            char[] buffer = new char[2048];
            int n;
            while ((n = input.read(buffer)) != -1) {
                synchronized (this) {
                    append(terminal, new String(buffer, 0, n));
                    offset += n;
                    if (!ready && (terminal.indexOf("@fedora $ ") >= 0 || terminal.indexOf("@fedora # ") >= 0)) {
                        ready = true;
                    }
                }
                Runnable changed = listener;
                if (changed != null) changed.run();
            }
        } catch (IOException e) {
            event("Output: " + e.getMessage());
        }
    }

    void readEvents() {
        Map<Integer, Task> listing = new LinkedHashMap<>();
        try (var reader = new BufferedReader(new InputStreamReader(process.getErrorStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] fields = line.split(" ", 3);
                switch (fields[0]) {
                    case "BEGIN" -> listing = new LinkedHashMap<>();
                    case "PID" -> {
                        String[] stats = fields[2].split(" ", 2);
                        listing.put(Integer.parseInt(fields[1]), new Task(stats[1], Long.parseLong(stats[0])));
                    }
                    case "END" -> processes = Collections.unmodifiableMap(listing);
                    default -> {
                        synchronized (this) {
                            event(line);
                            switch (fields[0]) {
                                case "SHELL" -> shell = Integer.parseInt(fields[1]);
                                case "BUS" -> bus = fields[1];
                                case "DISPLAY" -> {
                                    tty = fields[1];
                                    ready = true;
                                }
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

package dev.linoid.core;

import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

final class PackageJobs {
    private static final String FORMAT = " --queryformat '%{name}\\t%{evr}\\t%{arch}\\t%{summary}\\n'";
    private static final Pattern NAME = Pattern.compile("[a-zA-Z0-9_][a-zA-Z0-9_+.-]{0,199}");
    enum Action {
        INSTALLED("Reading installed packages", "dnf -q repoquery --installed" + FORMAT),
        SEARCH("Searching repositories", "dnf -q repoquery --available --latest-limit=1" + FORMAT + " \"*$1*\""),
        INSTALL("Installing", "dnf install -y \"$1\" && rpm -q \"$1\""),
        CHECK("Checking dependencies", "dnf check"),
        REPOS("Reading repositories", "dnf -q repo list --all --json"),
        REFRESH("Refreshing metadata", "dnf --refresh makecache");

        final String label, command;
        Action(String label, String command) { this.label = label; this.command = command; }
    }

    record Item(String name, String version, String arch, String summary) {}
    record Repos(boolean fedora, boolean updates) {
        String selection() { return fedora ? updates ? "all" : "fedora" : updates ? "updates" : "none"; }
    }

    private final Fedora fedora;
    private final CoreService core;
    private List<Item> installed;
    private List<Item> matches = Collections.emptyList();
    Repos repos;
    Action active;
    String message = "";
    String query = "";
    boolean error;
    int revision;

    PackageJobs(CoreService core, Fedora fedora) {
        this.core = core;
        this.fedora = fedora;
    }

    static boolean valid(String name) { return NAME.matcher(name).matches(); }
    boolean loaded() { return installed != null; }
    List<Item> items(boolean search) {
        return search ? matches : loaded() ? installed : Collections.emptyList();
    }
    boolean installed(String name) {
        return loaded() && installed.stream().anyMatch(item -> item.name().equals(name));
    }

    void run(Action action, String argument) { start(action, argument, null); }
    void configure(Repos selection) { start(Action.REPOS, "", selection); }

    private void start(Action action, String argument, Repos selection) {
        if (active != null || !core.running() || core.packages != this) return;
        if ((action == Action.SEARCH || action == Action.INSTALL) && !valid(argument)) {
            complete("Enter a package name, for example tree.", true);
            return;
        }
        if (action == Action.SEARCH) {
            query = argument;
            matches = Collections.emptyList();
        }
        active = action;
        message = action.label + (argument.isEmpty() ? "" : " " + argument) + "...";
        error = false;
        revision++;
        new Thread(() -> {
            try {
                if (selection != null) save(selection);
                String result = execute(action, argument);
                List<Item> rows = switch (action) {
                    case INSTALLED, SEARCH -> parse(result);
                    case INSTALL -> parse(execute(Action.INSTALLED, ""));
                    default -> null;
                };
                Repos sources = action == Action.REPOS ? repositories(result) : null;
                core.main.post(() -> {
                    if (rows != null && action != Action.SEARCH) installed = rows;
                    if (action == Action.SEARCH) matches = rows;
                    if (sources != null) {
                        if (!sources.equals(repos)) { matches = Collections.emptyList(); query = ""; }
                        repos = sources;
                    }
                    complete(switch (action) {
                        case INSTALL -> argument + " installed";
                        case CHECK -> "Dependency check passed";
                        case REFRESH -> "Metadata refreshed";
                        default -> "";
                    }, false);
                });
            } catch (Exception e) {
                core.main.post(() -> {
                    if (action == Action.REPOS) repos = null;
                    complete(e.getMessage() == null ? "Package operation failed" : e.getMessage(), true);
                });
            }
        }, "linoid-packages").start();
    }

    private void complete(String text, boolean failed) {
        active = null;
        message = text;
        error = failed;
        revision++;
        core.packagesFinished();
    }

    private void save(Repos selection) throws IOException {
        AtomicFile settings = new AtomicFile(fedora.root.resolveSibling("linoid-repositories").toFile());
        FileOutputStream output = settings.startWrite();
        try {
            output.write((selection.selection() + "\n").getBytes(StandardCharsets.US_ASCII));
            settings.finishWrite(output);
        } catch (IOException e) {
            settings.failWrite(output);
            throw e;
        }
    }

    private String execute(Action action, String argument) throws IOException, InterruptedException {
        Process process = fedora.packageCommand(action.command, argument).start();
        try (var input = new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
            process.getOutputStream().close();
            StringBuilder output = new StringBuilder();
            char[] buffer = new char[4096];
            boolean truncated = false;
            for (int n; (n = input.read(buffer)) != -1;) {
                output.append(buffer, 0, n);
                if (output.length() > 1024 * 1024) {
                    truncated = true;
                    output.delete(0, 32768);
                }
            }
            int code = process.waitFor();
            if (code != 0) {
                String reason = output.substring(Math.max(0, output.length() - 1200)).trim();
                throw new IOException(reason.isEmpty() ? "DNF exited with status " + code : reason);
            }
            if (truncated && (action == Action.SEARCH || action == Action.INSTALLED)) {
                throw new IOException("Too many results. Try a more specific name.");
            }
            return output.toString().trim();
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    static List<Item> parse(String output) throws IOException {
        List<Item> result = new ArrayList<>();
        for (String line : output.split("\n")) {
            String[] fields = line.split("\t", 4);
            if (fields.length >= 3 && valid(fields[0])) {
                result.add(new Item(fields[0], fields[1], fields[2], fields.length == 4 ? fields[3] : ""));
            }
        }
        if (result.isEmpty() && !output.isEmpty()) throw new IOException("Unexpected DNF output: " + output.substring(0, Math.min(output.length(), 240)));
        result.sort(Comparator.comparing(Item::name, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    private static Repos repositories(String output) throws JSONException {
        JSONArray rows = new JSONArray(output);
        boolean base = false, updates = false;
        for (int i = 0; i < rows.length(); i++) {
            var item = rows.getJSONObject(i);
            switch (item.getString("id")) {
                case "fedora" -> base = item.getBoolean("is_enabled");
                case "updates" -> updates = item.getBoolean("is_enabled");
            }
        }
        return new Repos(base, updates);
    }
}

package dev.linoid.core;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int INK = 0xff143d37, PAPER = 0xfff1f4f0, WHITE = 0xffffffff;
    private static final int MUTED = 0xff506760, MINT = 0xffaef3ba, ERROR = 0xff9c4325;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private CoreService core;
    private LinearLayout frame, body;
    private ScrollView scroll;
    private String screen = "Overview";
    private Runnable refresh;
    private boolean strict;
    private Path fileRoot;
    private String location;
    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            core = ((CoreService.Local) binder).service();
            show(screen);
            tick.run();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            core = null;
            main.removeCallbacks(tick);
        }
    };
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (core == null) return;
            if (refresh != null) refresh.run();
            main.postDelayed(this, 600);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        strict = getPreferences(MODE_PRIVATE).getBoolean("strict", false);
        if (state != null) screen = state.getString("screen", screen);
        frame = column();
        frame.setBackgroundColor(PAPER);
        frame.setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime()
                    | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        setContentView(frame);
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0, this::back);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("screen", screen);
    }

    @Override protected void onStart() {
        super.onStart();
        bindService(new Intent(this, CoreService.class), connection, BIND_AUTO_CREATE);
    }

    @Override protected void onStop() {
        main.removeCallbacks(tick);
        unbindService(connection);
        core = null;
        super.onStop();
    }

    @Override protected void onDestroy() {
        files.shutdownNow();
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private GradientDrawable fill(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(14));
        shape.setColor(color);
        return shape;
    }

    private TextView label(LinearLayout parent, String text, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(Typeface.create("sans-serif-medium", bold ? Typeface.BOLD : Typeface.NORMAL));
        view.setPadding(dp(14), dp(10), dp(14), dp(10));
        parent.addView(view, -1, -2);
        return view;
    }

    private TextView action(LinearLayout parent, String name, Runnable task) {
        TextView item = label(parent, name, 16, INK, true);
        item.setBackground(fill(WHITE));
        item.setMinHeight(dp(48));
        item.setGravity(Gravity.CENTER_VERTICAL);
        ((LinearLayout.LayoutParams) item.getLayoutParams()).topMargin = dp(6);
        item.setOnClickListener(v -> task.run());
        return item;
    }

    private TextView code(String text) {
        TextView view = label(body, text, 13, INK, false);
        view.setTypeface(Typeface.MONOSPACE);
        view.setBackground(fill(WHITE));
        view.setTextIsSelectable(true);
        return view;
    }

    private void back() {
        if (core == null || screen.equals("Overview")) finish();
        else if (screen.equals("Files") && fileRoot != null) {
            if (location.isEmpty()) fileRoot = null;
            else location = location.substring(0, Math.max(0, location.lastIndexOf('/')));
            show(screen);
        } else show("Overview");
    }

    private void show(String page) {
        screen = page;
        refresh = null;
        frame.removeAllViews();
        if (page.equals("Overview")) {
            label(frame, "Linoid Core", 27, INK, true);
        } else {
            TextView title = label(frame, "<    " + page, 21, INK, true);
            title.setOnClickListener(v -> back());
        }
        scroll = new ScrollView(this);
        body = column();
        body.setPadding(dp(12), dp(4), dp(12), dp(24));
        scroll.addView(body);
        frame.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        switch (page) {
            case "Overview" -> overview();
            case "Shell" -> shell();
            case "Processes" -> processes();
            case "Services", "Applications" -> workloads(page.equals("Services"));
            case "Files" -> browse();
            case "Distribution" -> {
                TextView details = code("");
                action(body, "Prepare Fedora root", () -> start(CoreService.INSTALL));
                refresh = () -> update(details, core.status + "\nRoot: "
                        + (core.fedora.installed() ? "prepared" : "not extracted") + "\n\n" + core.distribution);
            }
            case "Kernel" -> {
                action(body, "Refresh probes", core::inspect);
                TextView details = code("");
                refresh = () -> {
                    if (core.report != null) update(details, core.report.details() + "\n"
                            + core.report.probe().reason() + "\n\nAndroid app mounts\n" + core.mounts);
                };
            }
            case "Bridge" -> {
                label(body, "Read-only snapshot at launch. No camera, audio, location or storage grants.", 15, MUTED, false);
                core.bridge.snapshot().forEach((key, value) -> code(key + "=" + value));
            }
            case "Logs" -> {
                TextView logs = code("");
                refresh = () -> update(logs, core.status + "\n" + core.selection + "\n\n"
                        + (core.session == null ? "" : core.session.log()
                        + (core.session.ready ? "" : "\n" + core.session.output())));
            }
        }
        if (refresh != null) refresh.run();
    }

    private void update(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private void start(String mode) {
        if (core.mode != null) {
            Toast.makeText(this, "Stop the current session first", Toast.LENGTH_SHORT).show();
            return;
        }
        startForegroundService(new Intent(this, CoreService.class).setAction(mode));
    }

    private void overview() {
        LinearLayout panel = column();
        panel.setBackground(fill(INK));
        panel.setPadding(dp(4), dp(6), dp(4), dp(6));
        body.addView(panel);
        label(panel, "FEDORA   /   44", 12, MINT, true);
        TextView status = label(panel, "", 22, WHITE, true);
        TextView reason = label(panel, "", 14, MINT, false);
        TextView toggle = action(body, "Start", () -> {
            if (core.mode == null) start(strict ? CoreService.STRICT : CoreService.AUTO);
            else core.stopRuntime();
        });
        toggle.setGravity(Gravity.CENTER);
        toggle.setBackground(fill(MINT));
        Switch policy = new Switch(this);
        policy.setChecked(strict);
        policy.setText(R.string.strict);
        policy.setTextSize(16);
        policy.setTextColor(INK);
        policy.setPadding(dp(12), dp(10), dp(12), dp(4));
        policy.setOnCheckedChangeListener((button, checked) -> {
            strict = checked;
            getPreferences(MODE_PRIVATE).edit().putBoolean("strict", checked).apply();
        });
        body.addView(policy);
        TextView warning = label(body, "", 14, MUTED, false);
        for (String page : new String[]{"Shell", "Processes", "Files", "Distribution", "Kernel", "Bridge", "Logs",
                "Services", "Applications"}) {
            action(body, page, () -> show(page));
        }
        refresh = () -> {
            boolean idle = core.mode == null;
            boolean installing = CoreService.INSTALL.equals(core.mode);
            policy.setEnabled(idle);
            toggle.setEnabled(!installing && core.report != null);
            update(status, core.status);
            update(toggle, idle ? "Start" : installing ? "Preparing..." : "Stop");
            update(reason, core.report == null ? "Inspecting kernel..." : !core.selection.isEmpty()
                    ? core.selection : !strict && !core.report.probe().supported()
                    ? "Native console available" : core.report.probe().reason());
            update(warning, strict ? "Strict: refuse to start without an isolated root."
                    : "Automatic: prefer isolation. Native console fallback shares Core's Android UID. Trusted commands only.");
        };
    }

    private void shell() {
        TextView output = code("");
        output.setBackground(fill(INK));
        output.setTextColor(MINT);
        LinearLayout controls = new LinearLayout(this);
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        input.setSingleLine();
        input.setHint("Command");
        input.setTypeface(Typeface.MONOSPACE);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        controls.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
        Runnable submit = () -> {
            String line = "I" + input.getText();
            if (core != null && input.isEnabled() && Session.valid(line)) {
                core.input(input.getText() + "\r");
                input.setText("");
            }
        };
        input.setOnEditorActionListener((view, id, event) -> {
            submit.run();
            return true;
        });
        TextView send = action(controls, "Send", submit);
        send.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        action(controls, "^C", () -> core.send("C")).setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        frame.addView(controls);
        refresh = () -> {
            Session session = core.session;
            input.setEnabled(core.mode != null && session != null && session.ready);
            String text = core.status + "\n\n" + (session == null ? "Start a session from Overview." : session.output());
            if (!text.contentEquals(output.getText())) {
                output.setText(text);
                scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
            }
        };
    }

    private void processes() {
        action(body, "Refresh processes", () -> core.send("P"));
        LinearLayout rows = column();
        body.addView(rows);
        core.send("P");
        refresh = new Runnable() {
            private Map<Integer, String> previous;
            @Override public void run() {
                Session session = core.session;
                Map<Integer, String> listing = session == null || core.mode == null ? Map.of() : session.processes();
                if (listing.equals(previous)) return;
                previous = listing;
                rows.removeAllViews();
                if (listing.isEmpty()) label(rows, "No visible session processes", 15, MUTED, false);
                listing.forEach((pid, name) -> {
                    if (pid == session.shell) label(rows, pid + "   " + name + "   /   shell", 16, INK, true);
                    else action(rows, "Terminate   " + pid + "   " + name, () -> {
                        core.send("T" + pid);
                        main.postDelayed(() -> { if (core != null) core.send("P"); }, 400);
                    }).setTextColor(ERROR);
                });
            }
        };
    }

    private void workloads(boolean services) {
        if (core.backend != RuntimePolicy.Backend.ISOLATED || core.mode == null || core.session == null) {
            label(body, "Requires a running isolated Fedora root. Native console mode cannot start system workloads.",
                    15, MUTED, false);
            return;
        }
        LinearLayout page = body;
        Session session = core.session;
        Path root = core.fedora.root;
        label(page, services ? "Foreground executables in /" + Workload.SERVICES
                : "Simple desktop entries in /" + Workload.APPLICATIONS, 15, MUTED, false);
        files.execute(() -> {
            try {
                var catalog = GuestFiles.catalog(root, services);
                main.post(() -> {
                    if (core == null || page != body) return;
                    if (catalog.isEmpty()) label(page, "No supported entries", 15, MUTED, false);
                    for (Workload item : catalog) {
                        action(page, "Start   " + item.name(), () -> core.launchWorkload(item));
                    }
                });
            } catch (Exception e) {
                main.post(() -> { if (page == body) label(page, e.getMessage(), 14, ERROR, false); });
            }
        });
        LinearLayout running = column();
        page.addView(running);
        refresh = new Runnable() {
            private Map<Integer, String> previous = Map.of();
            @Override public void run() {
                Map<Integer, String> jobs = core.mode == null ? Map.of() : session.jobs();
                if (jobs.equals(previous)) return;
                previous = jobs;
                running.removeAllViews();
                jobs.forEach((pid, path) -> {
                    if (services == path.startsWith("/" + Workload.SERVICES + "/")) {
                        action(running, "Stop   " + pid + "   " + path, () -> core.send("T" + pid));
                    }
                });
            }
        };
    }

    private void browse() {
        if (fileRoot == null) {
            action(body, "Console home", () -> open(core.fedora.home, ""));
            if (core.fedora.installed()) action(body, "Fedora root", () -> open(core.fedora.root, ""));
            label(body, "Read-only previews up to 8 KiB. Links are not followed.", 14, MUTED, false);
            return;
        }
        LinearLayout page = body;
        Path root = fileRoot;
        String path = location;
        label(page, "/" + path, 16, INK, true);
        files.execute(() -> {
            try {
                var result = GuestFiles.inspect(root, path);
                main.post(() -> {
                    if (page != body) return;
                    if (result.entries() == null) code(result.preview());
                    else for (String name : result.entries()) {
                        action(page, name, () -> open(root, path.isEmpty() ? name : path + "/" + name));
                    }
                });
            } catch (Exception e) {
                main.post(() -> { if (page == body) label(page, e.getMessage(), 14, ERROR, false); });
            }
        });
    }

    private void open(Path root, String path) {
        fileRoot = root;
        location = path;
        show("Files");
    }
}

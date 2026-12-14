package dev.linoid.core;

import static dev.linoid.core.Ui.*;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedDispatcher;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.drawerlayout.widget.DrawerLayout;

import java.util.ArrayDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    enum Page {
        OVERVIEW("Overview", Icon.HOME), TERMINAL("Terminal", Icon.TERMINAL),
        SESSIONS("Sessions", Icon.SESSIONS),
        FILES("Filesystem", Icon.FILES), STORAGE("Storage", Icon.STORAGE),
        PROCESSES("Processes", Icon.ACTIVITY), SERVICES("Services", Icon.SERVICES),
        APPS("Applications", Icon.APPS), PACKAGES("Packages", Icon.PACKAGE),
        DIAGNOSTICS("Diagnostics", Icon.CHIP), SETTINGS("Settings", Icon.SETTINGS),
        DISTRO("Distribution", Icon.DISTRO), KERNEL("Kernel", Icon.CHIP), MOUNTS("Mount table", Icon.STORAGE),
        BRIDGE("Android values", Icon.BRIDGE), LOGS("Runtime logs", Icon.LOGS), ACCESS("Android access", Icon.BRIDGE),
        SERVICE("Service details", Icon.SERVICES), JOURNAL("Service journal", Icon.LOGS),
        FOLDER("Filesystem", Icon.FILES), PROCESS("Process details", Icon.ACTIVITY);

        final String title;
        final Icon icon;
        Page(String title, Icon icon) { this.title = title; this.icon = icon; }
    }

    private final ArrayDeque<Page> stack = new ArrayDeque<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    final ExecutorService files = Executors.newSingleThreadExecutor();
    private DrawerLayout drawer;
    private ScrollView drawerView;
    private LinearLayout inset, frame, menu;
    private TerminalPane terminal;
    private FilesPane browser;
    final Transfers transfers = new Transfers(this);
    private boolean setup;
    boolean accessStep;
    AndroidAccess access;
    String draft = "";
    private boolean resumed;
    private AudioBridge microphoneRequest;
    private static final int REQUEST_MIC = 32;
    private boolean attempted;
    private String shortcutId;
    private AppCatalog.Item pendingApp;
    private long launchDeadline;
    private boolean waitingForDisplay;
    private int ticks;
    Ui ui;
    CoreService core;
    SharedPreferences prefs;
    Runnable refresh;
    String location = "";
    String shortcut = "";
    String selectedService;
    int serviceFilter;
    int serviceScroll;
    int packageTab;
    boolean byMemory;
    int selectedPid;
    String selectedTask;
    long processSession;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            core = ((CoreService.Local) binder).service();
            core.graphics.visible(true);
            if (core.running()) core.scanStorage();
            transfers.resume();
            maybeStart();
            render();
            handleShortcut();
            main.removeCallbacks(tick);
            tick.run();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            main.removeCallbacks(tick);
            core = null;
            dispose();
        }
    };

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (core == null) return;
            if (core.running() && (stack.peek() == Page.PROCESSES || stack.peek() == Page.PROCESS || stack.peek() == Page.OVERVIEW)
                    && ticks++ % prefs.getInt("interval", 2) == 0) core.send("P");
            if (refresh != null) refresh.run();
            if (pendingApp != null) launchPending();
            else if (resumed && !setup && core.running()) core.shortcuts.offerNext(MainActivity.this);
            main.postDelayed(this, 1000);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getPreferences(MODE_PRIVATE);
        ui = new Ui(this);
        if (state != null) {
            for (String page : state.getStringArray("stack")) stack.addLast(Page.valueOf(page));
            location = state.getString("path", "");
            shortcut = state.getString("shortcut", "");
            selectedService = state.getString("service");
            serviceFilter = state.getInt("serviceFilter");
            serviceScroll = state.getInt("serviceScroll");
            packageTab = state.getInt("packageTab");
            selectedPid = state.getInt("pid");
            selectedTask = state.getString("task");
            processSession = state.getLong("processSession");
            byMemory = state.getBoolean("byMemory");
            transfers.source = state.getString("export");
            setup = state.getBoolean("setup");
            accessStep = state.getBoolean("accessStep");
            draft = state.getString("draft", "");
        }
        if (stack.isEmpty()) stack.push(Page.OVERVIEW);
        if (state == null) shortcutId = AppShortcuts.target(this, getIntent());
        inset = ui.column();
        inset.setBackgroundColor(PAPER);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        ViewCompat.setOnApplyWindowInsetsListener(inset, (view, insets) -> {
            var bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime()
                    | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
        drawer = new DrawerLayout(this);
        drawer.setScrimColor(0x66061727);
        frame = ui.column();
        drawer.addView(frame, new DrawerLayout.LayoutParams(-1, -1));
        drawerView = new ScrollView(this);
        drawerView.setBackgroundColor(WHITE);
        menu = ui.column();
        ui.pad(menu, 12, 14);
        drawerView.addView(menu);
        drawer.addView(drawerView, new DrawerLayout.LayoutParams(ui.dp(292), -1, Gravity.START));
        inset.addView(drawer, -1, -1);
        setContentView(inset);
        appearance(false);
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
        }
    }

    private void appearance(boolean dark) {
        inset.setBackgroundColor(dark ? NIGHT : PAPER);
        var controller = WindowCompat.getInsetsController(getWindow(), inset);
        controller.setAppearanceLightStatusBars(!dark);
        controller.setAppearanceLightNavigationBars(!dark);
    }

    void hideKeyboard() {
        WindowCompat.getInsetsController(getWindow(), inset).hide(WindowInsetsCompat.Type.ime());
    }

    private void rotateTerminal() {
        boolean wide = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        if (!wide) hideKeyboard();
        setRequestedOrientation(wide ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putStringArray("stack", stack.stream().map(Enum::name).toArray(String[]::new));
        state.putString("path", location);
        state.putString("shortcut", shortcut);
        state.putString("service", selectedService);
        state.putInt("serviceFilter", serviceFilter);
        state.putInt("serviceScroll", serviceScroll);
        state.putInt("packageTab", packageTab);
        state.putInt("pid", selectedPid);
        state.putString("task", selectedTask);
        state.putLong("processSession", processSession);
        state.putBoolean("byMemory", byMemory);
        state.putString("export", transfers.source);
        state.putString("draft", draft);
        state.putBoolean("setup", setup);
        state.putBoolean("accessStep", accessStep);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result == RESULT_OK && data != null) transfers.receive(request, data.getData());
    }

    @Override protected void onStart() {
        super.onStart();
        bindService(new Intent(this, CoreService.class), connection, BIND_AUTO_CREATE);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        maybeStart();
        handleShortcut();
        if (access != null) access.refresh();
        if (core != null && core.running()) core.scanStorage();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        shortcutId = AppShortcuts.target(this, intent);
        handleShortcut();
    }

    private void handleShortcut() {
        if (!resumed || core == null || shortcutId == null || core.username().isEmpty()) return;
        String id = shortcutId;
        shortcutId = null;
        CoreService owner = core;
        files.execute(() -> {
            var item = new AppCatalog(owner.fedora.root, owner.username()).find(id);
            runOnUiThread(() -> {
                if (owner != core || !resumed) return;
                if (item == null || !item.launchable()) {
                    Toast.makeText(this, "App no longer available", Toast.LENGTH_SHORT).show();
                    owner.shortcuts.refresh();
                } else {
                    owner.shortcuts.used(id);
                    openApplication(item);
                }
            });
        });
    }

    void openApplication(AppCatalog.Item item) {
        pendingApp = null;
        if (item == AppCatalog.FILES) {
            location = shortcut = "";
            if (stack.peek() == Page.FILES) render();
            else navigate(Page.FILES);
            return;
        }
        if (core.mode == null) start(core.username());
        if (item == AppCatalog.TERMINAL) {
            navigate(Page.TERMINAL);
            return;
        }
        pendingApp = item;
        waitingForDisplay = false;
        launchDeadline = SystemClock.elapsedRealtime() + 15000;
        launchPending();
    }

    private void launchPending() {
        if (!resumed || core == null) return;
        if (core.running()) {
            if (core.backend == RuntimePolicy.Backend.ISOLATED || core.graphics.running()) {
                var item = pendingApp;
                pendingApp = null;
                core.launchWorkload(item.desktop().workload());
                return;
            }
            if (!waitingForDisplay) {
                core.graphics.start();
                waitingForDisplay = true;
            }
            if (!core.graphics.active()) {
                pendingApp = null;
                navigate(Page.SESSIONS);
                return;
            }
        }
        if (SystemClock.elapsedRealtime() >= launchDeadline) {
            pendingApp = null;
            Toast.makeText(this, "Could not start the app", Toast.LENGTH_SHORT).show();
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == REQUEST_MIC) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) enableMicrophone();
            else microphoneRequest = null;
        }
        if (access != null) access.refresh();
    }

    void toggleMicrophone() {
        if (core == null || core.audio == null || !core.audio.ready) return;
        if (core.audio.enabled) {
            core.disableMicrophone();
            return;
        }
        AudioBridge target = core.audio;
        new AlertDialog.Builder(this).setTitle("Enable microphone for Fedora?")
                .setMessage("All apps in this Fedora session can request audio, including in the background. "
                        + "Mute it in Sessions or the Linoid notification.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Enable", (dialog, button) -> {
                    if (core == null || core.audio != target) return;
                    microphoneRequest = target;
                    String permission = Manifest.permission.RECORD_AUDIO;
                    if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) enableMicrophone();
                    else if (prefs.getBoolean("askedMic", false) && !shouldShowRequestPermissionRationale(permission)) {
                        microphoneRequest = null;
                        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName())));
                    } else {
                        prefs.edit().putBoolean("askedMic", true).apply();
                        requestPermissions(new String[]{permission}, REQUEST_MIC);
                    }
                }).show();
    }

    private void enableMicrophone() {
        if (core != null && core.audio == microphoneRequest && !core.enableMicrophone())
            Toast.makeText(this, "Microphone unavailable", Toast.LENGTH_SHORT).show();
        microphoneRequest = null;
    }

    @Override protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override protected void onStop() {
        pendingApp = null;
        if (core != null) core.graphics.visible(false);
        main.removeCallbacks(tick);
        dispose();
        unbindService(connection);
        core = null;
        attempted = false;
        super.onStop();
    }

    @Override protected void onDestroy() {
        files.shutdownNow();
        super.onDestroy();
    }

    private void maybeStart() {
        if (attempted || !resumed || core == null) return;
        attempted = true;
        if (shortcutId == null && !setup && !core.username().isEmpty() && core.mode == null && !core.paused()
                && prefs.getBoolean("auto", true)) toggle();
    }

    void toggle() {
        if (core == null) return;
        if (core.mode != null) core.stopRuntime();
        else start(core.username());
    }

    void start(String name) {
        startForegroundService(new Intent(this, CoreService.class).putExtra("profile", name)
                .setAction(prefs.getBoolean("strict", false) ? CoreService.STRICT : CoreService.AUTO));
    }

    void editProfile() {
        draft = core.username();
        setup = true;
        render();
    }

    void completeSetup() {
        setup = false;
        accessStep = false;
        draft = "";
        stack.clear();
        stack.push(Page.OVERVIEW);
        render();
    }

    @Override public void onBackPressed() { back(); }

    private void back() {
        if (drawer.isDrawerVisible(drawerView)) drawer.closeDrawers();
        else if (accessStep && core != null) {
            if (core.mode == null) {
                accessStep = false;
                render();
            }
        }
        else if (setup && core != null && !core.username().isEmpty() && core.mode == null) {
            setup = false;
            render();
        }
        else if (browser != null && browser.up()) return;
        else if (stack.size() > 1) {
            stack.pop();
            render();
        } else moveTaskToBack(true);
    }

    void navigate(Page target) {
        drawer.closeDrawers();
        if (stack.peek() == target) return;
        if (stack.contains(target)) {
            while (stack.peek() != target) stack.pop();
        } else stack.push(target);
        render();
    }

    void openFolder(String path) {
        shortcut = location = path;
        navigate(Page.FOLDER);
    }

    private void dispose() {
        refresh = null;
        if (terminal != null) terminal.release();
        terminal = null;
        browser = null;
        access = null;
        frame.removeAllViews();
    }

    private void navigation(Page active) {
        menu.removeAllViews();
        LinearLayout brand = ui.row();
        ui.pad(brand, 10, 8);
        ui.icon(brand, Icon.TERMINAL, MINT, 38).setBackground(ui.fill(INK, 12));
        ui.space(brand, 12);
        LinearLayout identity = ui.column();
        brand.addView(identity);
        ui.text(identity, getString(R.string.app_name), 19, INK, true);
        ui.single(ui.text(identity, core.username() + "@fedora", 13, SUB, false));
        menu.addView(brand);
        Page section = switch (active) {
            case PROCESS -> Page.PROCESSES;
            case SERVICE, JOURNAL -> Page.SERVICES;
            case FOLDER -> Page.FILES;
            case ACCESS -> Page.SETTINGS;
            case DISTRO, KERNEL, MOUNTS, BRIDGE, LOGS -> Page.DIAGNOSTICS;
            default -> active;
        };
        for (Page page : new Page[]{Page.OVERVIEW, Page.TERMINAL, Page.FILES, Page.STORAGE,
                Page.APPS, Page.PACKAGES, Page.SESSIONS, Page.PROCESSES, Page.SERVICES, Page.DIAGNOSTICS, Page.SETTINGS}) {
            if (page == Page.OVERVIEW) ui.title(menu, "WORKSPACE");
            if (page == Page.PROCESSES) ui.title(menu, "SYSTEM");
            LinearLayout row = ui.row();
            ui.pad(row, 12, 0);
            row.setMinimumHeight(ui.dp(48));
            if (page == section) row.setBackground(ui.fill(PALE, 13));
            int color = page == section ? TEAL : INK;
            ui.icon(row, page.icon, color, 22);
            ui.space(row, 15);
            ui.text(row, page.title, 15, color, page == section);
            ui.click(row, () -> navigate(page));
            menu.addView(row, -1, -2);
        }
    }

    void render() {
        if (core == null) return;
        dispose();
        if (stack.peek() != Page.TERMINAL && getRequestedOrientation() != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        }
        if (core.username().isEmpty() || (setup && !core.running())) {
            appearance(false);
            drawer.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED);
            new SetupPane(this, ui.content(frame));
            return;
        }
        setup = false;
        accessStep = false;
        drawer.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED);
        Page page = stack.peek();
        boolean shell = page == Page.TERMINAL;
        appearance(shell);
        int ink = shell ? 0xffdfeaf3 : INK;
        navigation(page);
        LinearLayout header = ui.row();
        ui.pad(header, 6, shell ? 0 : 4);
        Runnable openMenu = () -> {
            hideKeyboard();
            drawer.openDrawer(drawerView);
        };
        if (page == Page.OVERVIEW) ui.tool(header, Icon.MENU, "Menu", ink, openMenu);
        else ui.tool(header, Icon.BACK, "Back", ink, this::back);
        ui.space(header, 4);
        TextView title = ui.single(ui.text(header, page.title, shell ? 17 : 21, ink, true));
        ui.expand(title);
        if (shell) {
            ui.tool(header, Icon.ROTATE, "Rotate terminal", ink, this::rotateTerminal);
            ui.tool(header, Icon.FONT, "Terminal display", ink, () -> terminal.displayOptions(header));
            ui.tool(header, Icon.KEYBOARD, "Toggle keyboard", ink, () -> terminal.toggleKeyboard());
        }
        if (page == Page.APPS) ui.tool(header, Icon.REFRESH, "Refresh applications", this::render);
        if (page == Page.OVERVIEW) ui.tool(header, Icon.SETTINGS, "Settings", () -> navigate(Page.SETTINGS));
        else ui.tool(header, Icon.MENU, "Menu", ink, openMenu);
        frame.addView(header, -1, -2);
        LinearLayout panel = ui.column();
        frame.addView(panel, new LinearLayout.LayoutParams(-1, 0, 1));
        switch (page) {
            case TERMINAL -> {
                terminal = new TerminalPane(this, panel, header, title);
                refresh = terminal::refresh;
            }
            case FILES, FOLDER -> {
                if (page == Page.FILES && !shortcut.isEmpty()) location = shortcut = "";
                browser = new FilesPane(this, panel);
                refresh = browser::refresh;
            }
            case STORAGE -> new StoragePane(this, ui.content(panel));
            case SESSIONS -> new SessionsPane(this, ui.content(panel));
            case PACKAGES -> new PackagesPane(this, panel);
            case ACCESS -> access = new AndroidAccess(this, ui.content(panel));
            case OVERVIEW -> new Dashboard(this, ui.content(panel));
            default -> new Management(this, ui.content(panel), page);
        }
        ticks = 0;
        if (refresh != null) refresh.run();
    }
}

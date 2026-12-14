package dev.linoid.core;

import static dev.linoid.core.Ui.*;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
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
        FILES("Filesystem", Icon.FILES), STORAGE("Storage & mounts", Icon.STORAGE), PROCESSES("Processes", Icon.ACTIVITY),
        SERVICES("Services", Icon.SERVICES), APPS("Applications", Icon.APPS),
        DISTRO("Distribution", Icon.DISTRO), KERNEL("Kernel & mounts", Icon.CHIP),
        BRIDGE("Android bridge", Icon.BRIDGE), LOGS("Runtime logs", Icon.LOGS),
        SETTINGS("Settings", Icon.SETTINGS), ACCESS("Android access", Icon.BRIDGE);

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
    private boolean attempted;
    private int ticks;
    Ui ui;
    CoreService core;
    SharedPreferences prefs;
    Runnable refresh;
    String location = "";

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            core = ((CoreService.Local) binder).service();
            if (core.running()) core.scanStorage();
            transfers.resume();
            maybeStart();
            render();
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
            if (core.running() && (stack.peek() == Page.PROCESSES || stack.peek() == Page.OVERVIEW)
                    && ticks++ % prefs.getInt("interval", 2) == 0) core.send("P");
            if (refresh != null) refresh.run();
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
            transfers.source = state.getString("export");
            setup = state.getBoolean("setup");
            accessStep = state.getBoolean("accessStep");
            draft = state.getString("draft", "");
        }
        if (stack.isEmpty()) stack.push(Page.OVERVIEW);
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

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putStringArray("stack", stack.stream().map(Enum::name).toArray(String[]::new));
        state.putString("path", location);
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
        if (access != null) access.refresh();
        if (core != null && core.running()) core.scanStorage();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (access != null) access.refresh();
    }

    @Override protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override protected void onStop() {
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
        if (!setup && !core.username().isEmpty() && core.mode == null && !core.paused()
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
        ui.text(brand, "Linoid Core", 21, INK, true);
        menu.addView(brand);
        for (Page page : Page.values()) {
            if (page == Page.ACCESS) continue;
            if (page == Page.OVERVIEW) ui.title(menu, "WORKSPACE");
            if (page == Page.DISTRO) ui.title(menu, "SYSTEM");
            LinearLayout row = ui.row();
            ui.pad(row, 12, 0);
            row.setMinimumHeight(ui.dp(48));
            if (page == active) row.setBackground(ui.fill(PALE, 13));
            int color = page == active ? TEAL : INK;
            ui.icon(row, page.icon, color, 22);
            ui.space(row, 15);
            ui.text(row, page.title, 15, color, page == active);
            ui.click(row, () -> navigate(page));
            menu.addView(row, -1, -2);
        }
    }

    void render() {
        if (core == null) return;
        dispose();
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
        ui.tool(header, Icon.MENU, "Menu", ink, () -> {
            hideKeyboard();
            drawer.openDrawer(drawerView);
        });
        ui.space(header, 4);
        ui.expand(ui.text(header, page.title, shell ? 17 : 21, ink, true));
        if (shell) {
            ui.tool(header, Icon.FONT, "Terminal display", ink, () -> terminal.displayOptions(header));
            ui.tool(header, Icon.KEYBOARD, "Toggle keyboard", ink, () -> terminal.toggleKeyboard());
        }
        if (page == Page.OVERVIEW) ui.tool(header, Icon.SETTINGS, "Settings", () -> navigate(Page.SETTINGS));
        else ui.tool(header, Icon.BACK, "Back", ink, this::back);
        frame.addView(header, -1, -2);
        LinearLayout panel = ui.column();
        frame.addView(panel, new LinearLayout.LayoutParams(-1, 0, 1));
        switch (page) {
            case TERMINAL -> {
                terminal = new TerminalPane(this, panel);
                refresh = terminal::refresh;
            }
            case FILES -> {
                browser = new FilesPane(this, panel);
                refresh = browser::refresh;
            }
            case STORAGE -> new StoragePane(this, ui.content(panel));
            case ACCESS -> access = new AndroidAccess(this, ui.content(panel));
            case OVERVIEW -> new Dashboard(this, ui.content(panel));
            default -> new Management(this, ui.content(panel), page);
        }
        ticks = 0;
        if (refresh != null) refresh.run();
    }
}

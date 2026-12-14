package dev.linoid.compositor;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.window.OnBackInvokedDispatcher;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

public final class WindowActivity extends Activity implements SurfaceHolder.Callback {
    private DisplayService display;
    private long id;
    private boolean closing;
    private SurfaceView view;
    private WindowInput input;
    private ImageButton keyboard, close;
    boolean visible, presented;

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        display = DisplayService.current;
        id = getIntent().getLongExtra("window", 0);
        if (display == null || !display.valid(getIntent(), id)) {
            finishAndRemoveTask();
            return;
        }
        display.windows.put(id, this);
        title(display.titles.get(id));
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        view = new SurfaceView(this) {
            @Override public boolean onCheckIsTextEditor() { return true; }

            @Override public InputConnection onCreateInputConnection(EditorInfo info) {
                return new Keyboard(this, info);
            }

            @Override public boolean onTouchEvent(MotionEvent event) {
                input.handle(event);
                return true;
            }
        };
        view.setFocusableInTouchMode(true);
        view.getHolder().addCallback(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackgroundColor(0xff101b1e);
        layout.addView(view, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        var params = new LinearLayout.LayoutParams(-2, dp(44));
        params.gravity = Gravity.CENTER_HORIZONTAL;
        layout.addView(bar, params);
        keyboard = button(bar, R.drawable.keyboard, "Show keyboard", v -> toggleKeyboard());
        input = new WindowInput(this, display, id, view, bar);
        button(bar, R.drawable.rotate, "Rotate window", v -> rotate());
        button(bar, R.drawable.minimize, "Minimize window", v -> moveTaskToBack(true));
        close = button(bar, R.drawable.close, "Close window", v -> requestClose());
        close.setColorFilter(0xffffa49b);
        ViewCompat.setOnApplyWindowInsetsListener(layout, (root, insets) -> {
            var bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime()
                    | WindowInsetsCompat.Type.displayCutout());
            root.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            boolean open = insets.isVisible(WindowInsetsCompat.Type.ime());
            keyboard.setSelected(open);
            keyboard.setColorFilter(open ? 0xff92f4c6 : 0xffd6e5e4);
            keyboard.setContentDescription(open ? "Hide keyboard" : "Show keyboard");
            return WindowInsetsCompat.CONSUMED;
        });
        setContentView(layout);
        view.requestFocus();
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::requestClose);
        }
    }

    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }

    ImageButton button(LinearLayout bar, int icon, String label, View.OnClickListener action) {
        ImageButton button = new ImageButton(this);
        button.setBackgroundResource(android.R.drawable.list_selector_background);
        button.setImageResource(icon);
        button.setColorFilter(0xffd6e5e4);
        button.setPadding(0, 0, 0, 0);
        button.setContentDescription(label);
        button.setOnClickListener(action);
        bar.addView(button, new LinearLayout.LayoutParams(dp(52), -1, 1));
        return button;
    }

    private void toggleKeyboard() {
        var controller = WindowCompat.getInsetsController(getWindow(), view);
        if (keyboard.isSelected()) controller.hide(WindowInsetsCompat.Type.ime());
        else {
            view.requestFocus();
            controller.show(WindowInsetsCompat.Type.ime());
        }
    }

    private void rotate() {
        WindowCompat.getInsetsController(getWindow(), view).hide(WindowInsetsCompat.Type.ime());
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        setRequestedOrientation(landscape ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused && input != null) input.cancel();
        if (display != null) display.server.post(() -> display.focus(id, focused));
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int code = Keyboard.evdev(event);
        if (display == null || code == 0 || event.getAction() == KeyEvent.ACTION_MULTIPLE)
            return super.dispatchKeyEvent(event);
        int mods = (event.isShiftPressed() ? 1 : 0) | (event.isCtrlPressed() ? 4 : 0)
                | (event.isAltPressed() ? 8 : 0) | (event.isMetaPressed() ? 64 : 0);
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (event.getRepeatCount() == 0) display.server.post(() -> display.key(id, code, mods, down));
        return true;
    }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
        if (display != null) display.server.post(() -> display.suspendWindow(id, false));
    }

    @Override protected void onResume() {
        super.onResume();
        presented = true;
        if (display != null) display.pending(id, null);
    }

    @Override protected void onStop() {
        visible = false;
        if (display != null) display.server.post(() -> display.suspendWindow(id, true));
        super.onStop();
    }

    @SuppressWarnings("deprecation")
    void title(String name) {
        setTitle(name);
        setTaskDescription(new ActivityManager.TaskDescription(name));
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {}
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        var surface = holder.getSurface();
        display.server.post(() -> {
            if (surface.isValid()) display.present(id, surface, width, height);
        });
    }
    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        input.cancel();
        display.server.post(() -> display.present(id, null, 0, 0));
    }

    @Override public void onBackPressed() { requestClose(); }

    private void requestClose() {
        if (!closing) {
            closing = true;
            close.setContentDescription("Force close");
            display.server.post(() -> display.closeWindow(id));
            return;
        }
        // A client can decline close (e.g. an unsaved document). Wayland
        // can only force a disconnect at the client connection level.
        new AlertDialog.Builder(this)
                .setTitle("Force close app?")
                .setMessage("All windows sharing this connection will close. Unsaved changes may be lost.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Force close", (dialog, which) -> display.server.post(() -> display.disconnect(id)))
                .show();
    }

    @Override public void onDestroy() {
        if (display != null && display.windows.remove(id, this) && isFinishing() && !closing)
            display.server.post(() -> display.closeWindow(id));
        super.onDestroy();
    }
}

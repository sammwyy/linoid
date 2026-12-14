package dev.linoid.compositor;

import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.Toast;

/** Gesture state is local to one Android task, never to the entire seat. */
final class WindowInput {
    private enum Click { LEFT, RIGHT_ONCE, RIGHT_LOCKED }
    private enum Gesture { IDLE, TAP, DRAG, PAN, TOUCH, IGNORE }

    private final DisplayService display;
    private final long id;
    private final View view;
    private final int slop;
    private final ImageButton mouse, scroll, touch;
    private Click click = Click.LEFT;
    private Gesture gesture = Gesture.IDLE;
    private boolean panMode, touchMode, right;
    private float startX, startY, lastX, lastY;
    private final Runnable hold = this::press;

    WindowInput(WindowActivity activity, DisplayService display, long id, View view, LinearLayout bar) {
        this.display = display;
        this.id = id;
        this.view = view;
        slop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
        mouse = activity.button(bar, R.drawable.mouse_left, "Left click", v -> {
            cancel();
            click = touchMode ? Click.LEFT : switch (click) {
                case LEFT -> Click.RIGHT_ONCE;
                case RIGHT_ONCE -> Click.RIGHT_LOCKED;
                case RIGHT_LOCKED -> Click.LEFT;
            };
            touchMode = false;
            updateButtons();
        });
        scroll = activity.button(bar, R.drawable.scroll, "Drag to scroll", v -> {
            cancel();
            touchMode = false;
            panMode = !panMode;
            updateButtons();
        });
        touch = activity.button(bar, R.drawable.touch, "Native touch", v -> toggleTouch());
        updateButtons();
    }

    private void updateButtons() {
        mouse.setImageResource(switch (click) {
            case LEFT -> R.drawable.mouse_left;
            case RIGHT_ONCE -> R.drawable.mouse_once;
            case RIGHT_LOCKED -> R.drawable.mouse_locked;
        });
        mouse.setContentDescription(switch (click) {
            case LEFT -> "Left click";
            case RIGHT_ONCE -> "Next click right";
            case RIGHT_LOCKED -> "Right click locked";
        });
        mouse.setAlpha(touchMode ? 0.5f : 1f);
        mouse.setColorFilter(click == Click.LEFT ? 0xffd6e5e4 : 0xffffc77f);
        scroll.setSelected(panMode);
        scroll.setColorFilter(panMode ? 0xff92f4c6 : 0xffd6e5e4);
        scroll.setContentDescription(panMode ? "Drag to scroll on" : "Drag to scroll");
        touch.setSelected(touchMode);
        touch.setColorFilter(touchMode ? 0xff92f4c6 : 0xffd6e5e4);
        touch.setContentDescription(touchMode ? "Native touch on" : "Native touch");
    }

    private void toggleTouch() {
        cancel();
        if (touchMode) {
            touchMode = false;
            updateButtons();
            return;
        }
        display.server.post(() -> {
            boolean supported = display.supportsTouch(id);
            view.post(() -> {
                if (!view.isAttachedToWindow()) return;
                if (!supported) {
                    Toast.makeText(view.getContext(), "This app does not accept touch input", Toast.LENGTH_SHORT).show();
                    return;
                }
                cancel();
                click = Click.LEFT;
                panMode = false;
                touchMode = true;
                updateButtons();
            });
        });
    }

    void handle(MotionEvent e) {
        if (touchMode) {
            contacts(e);
            return;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                cancel();
                startX = lastX = e.getX();
                startY = lastY = e.getY();
                gesture = Gesture.TAP;
                // Let a second finger join before dispatching a mouse press.
                if (!panMode) view.postDelayed(hold, ViewConfiguration.getTapTimeout() * 2L);
            }
            case MotionEvent.ACTION_POINTER_DOWN -> {
                if (gesture == Gesture.IDLE || gesture == Gesture.IGNORE) return;
                view.removeCallbacks(hold);
                if (gesture == Gesture.DRAG) pointer(MotionEvent.ACTION_UP, lastX, lastY);
                if (gesture != Gesture.PAN) {
                    startX = (e.getX(0) + e.getX(1)) / 2;
                    startY = (e.getY(0) + e.getY(1)) / 2;
                }
                gesture = Gesture.PAN;
                lastX = (e.getX(0) + e.getX(1)) / 2;
                lastY = (e.getY(0) + e.getY(1)) / 2;
            }
            case MotionEvent.ACTION_MOVE -> {
                float x = e.getX(), y = e.getY();
                if (e.getPointerCount() > 1) {
                    x = (x + e.getX(1)) / 2;
                    y = (y + e.getY(1)) / 2;
                }
                if (gesture == Gesture.TAP) {
                    if (Math.hypot(x - startX, y - startY) <= slop) return;
                    if (panMode) gesture = Gesture.PAN;
                    else press();
                }
                if (gesture == Gesture.PAN) pan(lastX - x, lastY - y, false);
                else if (gesture == Gesture.DRAG) pointer(MotionEvent.ACTION_MOVE, x, y);
                lastX = x;
                lastY = y;
            }
            case MotionEvent.ACTION_POINTER_UP -> {
                // Do not turn the remaining finger into a new press or drag.
                cancel();
                gesture = Gesture.IGNORE;
            }
            case MotionEvent.ACTION_UP -> {
                if (gesture == Gesture.TAP) press();
                cancel();
            }
            case MotionEvent.ACTION_CANCEL -> cancel();
        }
    }

    void cancel() {
        view.removeCallbacks(hold);
        if (gesture == Gesture.DRAG) pointer(MotionEvent.ACTION_UP, lastX, lastY);
        if (gesture == Gesture.PAN) pan(0, 0, true);
        if (gesture == Gesture.TOUCH)
            display.server.post(() -> display.touch(id, MotionEvent.ACTION_CANCEL, 0, 0, 0, false));
        gesture = Gesture.IDLE;
    }

    // Android recycles MotionEvent on return. Capture coordinates and stable
    // contact IDs now; signal a single Wayland frame for the whole sample.
    private void contacts(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) { cancel(); return; }
        if (action == MotionEvent.ACTION_DOWN) gesture = Gesture.TOUCH;
        if (gesture != Gesture.TOUCH) return;
        int first = action == MotionEvent.ACTION_MOVE ? 0 : e.getActionIndex();
        int end = action == MotionEvent.ACTION_MOVE ? e.getPointerCount() : first + 1;
        for (int i = first; i < end; ++i) {
            int contact = e.getPointerId(i);
            float x = e.getX(i) / Math.max(1, view.getWidth());
            float y = e.getY(i) / Math.max(1, view.getHeight());
            boolean frame = i == end - 1;
            display.server.post(() -> display.touch(id, action, contact, x, y, frame));
        }
        if (action == MotionEvent.ACTION_UP) gesture = Gesture.IDLE;
    }

    private void press() {
        if (gesture != Gesture.TAP) return;
        gesture = Gesture.DRAG;
        right = click != Click.LEFT;
        pointer(MotionEvent.ACTION_DOWN, startX, startY);
        if (click == Click.RIGHT_ONCE) {
            click = Click.LEFT;
            updateButtons();
        }
    }

    private void pointer(int action, float px, float py) {
        float x = px / Math.max(1, view.getWidth()), y = py / Math.max(1, view.getHeight());
        boolean secondary = right;
        display.server.post(() -> display.pointer(id, action, x, y, secondary));
    }

    private void pan(float dx, float dy, boolean stop) {
        float width = Math.max(1, view.getWidth()), height = Math.max(1, view.getHeight());
        float x = startX / width, y = startY / height;
        // Suppress sideways jitter on a mostly vertical swipe and vice versa.
        float horizontal = Math.abs(dx) * 3 < Math.abs(dy) ? 0 : dx / width;
        float vertical = Math.abs(dy) * 3 < Math.abs(dx) ? 0 : dy / height;
        display.server.post(() -> display.scroll(id, x, y, horizontal, vertical, stop));
    }
}

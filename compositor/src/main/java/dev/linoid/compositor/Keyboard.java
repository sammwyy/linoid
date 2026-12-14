package dev.linoid.compositor;

import android.text.InputType;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;

final class Keyboard extends BaseInputConnection {
    private static final int[] LETTERS = {30,48,46,32,18,33,34,35,23,36,37,38,50,49,24,25,16,19,31,20,22,47,17,45,21,44};
    private final KeyCharacterMap keyboard = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);

    Keyboard(View view, EditorInfo info) {
        super(view, false);
        info.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD;
        info.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
    }

    @Override public boolean commitText(CharSequence text, int cursor) {
        if (text.length() > 1024) return false;
        KeyEvent[] events = keyboard.getEvents(text.toString().toCharArray());
        if (events == null) return false;
        for (KeyEvent event : events) sendKeyEvent(event);
        return true;
    }

    @Override public boolean deleteSurroundingText(int before, int after) {
        if (before != 1 || after != 0) return false;
        sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL));
        return sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL));
    }

    // Android virtual keyboards don't supply Linux scan codes.
    static int evdev(KeyEvent event) {
        int key = event.getKeyCode();
        if (key == KeyEvent.KEYCODE_BACK || event.isSystem()) return 0;
        if (event.getScanCode() > 0) return event.getScanCode();
        if (key >= KeyEvent.KEYCODE_A && key <= KeyEvent.KEYCODE_Z) return LETTERS[key - KeyEvent.KEYCODE_A];
        if (key >= KeyEvent.KEYCODE_1 && key <= KeyEvent.KEYCODE_9) return key - KeyEvent.KEYCODE_1 + 2;
        return switch (key) {
            case KeyEvent.KEYCODE_ESCAPE -> 1;
            case KeyEvent.KEYCODE_0 -> 11;
            case KeyEvent.KEYCODE_MINUS -> 12;
            case KeyEvent.KEYCODE_EQUALS -> 13;
            case KeyEvent.KEYCODE_DEL -> 14;
            case KeyEvent.KEYCODE_TAB -> 15;
            case KeyEvent.KEYCODE_LEFT_BRACKET -> 26;
            case KeyEvent.KEYCODE_RIGHT_BRACKET -> 27;
            case KeyEvent.KEYCODE_ENTER -> 28;
            case KeyEvent.KEYCODE_CTRL_LEFT -> 29;
            case KeyEvent.KEYCODE_SEMICOLON -> 39;
            case KeyEvent.KEYCODE_APOSTROPHE -> 40;
            case KeyEvent.KEYCODE_GRAVE -> 41;
            case KeyEvent.KEYCODE_SHIFT_LEFT -> 42;
            case KeyEvent.KEYCODE_BACKSLASH -> 43;
            case KeyEvent.KEYCODE_COMMA -> 51;
            case KeyEvent.KEYCODE_PERIOD -> 52;
            case KeyEvent.KEYCODE_SLASH -> 53;
            case KeyEvent.KEYCODE_ALT_LEFT -> 56;
            case KeyEvent.KEYCODE_SPACE -> 57;
            case KeyEvent.KEYCODE_MOVE_HOME -> 102;
            case KeyEvent.KEYCODE_DPAD_UP -> 103;
            case KeyEvent.KEYCODE_PAGE_UP -> 104;
            case KeyEvent.KEYCODE_DPAD_LEFT -> 105;
            case KeyEvent.KEYCODE_DPAD_RIGHT -> 106;
            case KeyEvent.KEYCODE_MOVE_END -> 107;
            case KeyEvent.KEYCODE_DPAD_DOWN -> 108;
            case KeyEvent.KEYCODE_PAGE_DOWN -> 109;
            case KeyEvent.KEYCODE_FORWARD_DEL -> 111;
            default -> 0;
        };
    }
}

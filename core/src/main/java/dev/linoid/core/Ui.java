package dev.linoid.core;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.graphics.PathParser;

final class Ui {
    static final int INK = 0xff142b32, SUB = 0xff556a70, PAPER = 0xfff2f5f5, WHITE = 0xffffffff;
    static final int TEAL = 0xff006b58, MINT = 0xffa0f3cc, PALE = 0xffdaf5e9, RED = 0xffa73329;
    static final int NIGHT = 0xff0c1118, LINE = 0xffe3ebea, BLUE = 0xff3161a1;
    static final int ROSE = 0xffffeae5, SKY = 0xffe6effd;

    enum Icon {
        MENU("M3 6H21 M3 12H21 M3 18H21"),
        HOME("M3 3H10V12H3Z M14 3H21V8H14Z M14 12H21V21H14Z M3 16H10V21H3Z"),
        TERMINAL("M4 5L11 12L4 19 M13 19H21"),
        SESSIONS("M3 4H21V17H3Z M12 17V21 M8 21H16 M7 8L10 11L7 14 M13 14H17"),
        KEYBOARD("M2 5H22V19H2Z M5.5 9H6 M9.5 9H10 M13.5 9H14 M17.5 9H18 M5.5 12H6 M9.5 12H10 M13.5 12H14 M17.5 12H18 M8 15.5H16"),
        FONT("M2 19L8 5L14 19 M4 14H12 M15 12Q21 9 21 14V19 M21 15Q14 14 15 18Q17 21 21 17"),
        ROTATE("M2 9V4H7 M2 4A11 11 0 0 1 20 7 M22 15V20H17 M22 20A11 11 0 0 1 4 17 M5 10L10 5L19 14L14 19Z"),
        FILES("M2 6Q2 4 4 4H10L13 7H20Q22 7 22 9V18Q22 20 20 20H4Q2 20 2 18Z M3 10H21"),
        FILE("M5 2H14L20 8V22H5Z M14 2V8H20 M9 13H16 M9 17H14"),
        LINK("M10 13L14 9 M8 9L5 12A4 4 0 0 0 11 18L14 15 M10 7L13 4A4 4 0 0 1 19 10L16 13"),
        ACTIVITY("M2 12H6L10 3L14 21L18 12H22"),
        SOUND("M3 9H7L12 5V19L7 15H3Z M16 9Q19 12 16 15 M19 6Q25 12 19 18"),
        MIC("M9 5A3 3 0 0 1 15 5V11A3 3 0 0 1 9 11Z M5 10V11A7 7 0 0 0 19 11V10 M12 18V22 M9 22H15"),
        SERVICES("M3 4H21V10H3Z M3 14H21V20H3Z M7 7H8 M7 17H8"),
        IMPORT("M12 3V15 M7 10L12 15L17 10 M3 15V20H21V15"),
        BOOKMARK("M6 3H18V21L12 16L6 21Z"),
        USER("M16 7A4 4 0 1 1 8 7A4 4 0 1 1 16 7 M4 21V19A8 5 0 0 1 20 19V21"),
        APPS("M3 3H10V10H3Z M14 3H21V10H14Z M3 14H10V21H3Z M14 14H21V21H14Z"),
        CALCULATOR("M5 2H19V22H5Z M8 6H16 M8 11H9 M12 11H13 M16 11H16.1 M8 15H9 M12 15H13 M16 15V19 M8 19H9 M12 19H13"),
        PACKAGE("M3 6L12 2L21 6V18L12 22L3 18Z M3 6L12 10L21 6 M12 10V22 M7.5 4L16.5 8V12"),
        CHIP("M5 5H19V19H5Z M9 9H15V15H9Z M9 2V5 M15 2V5 M9 19V22 M15 19V22 M2 9H5 M2 15H5 M19 9H22 M19 15H22"),
        STORAGE("M3 14L6 4H18L21 14V19H3Z M3 14H21 M16 16.5H17"),
        MEMORY("M2 6H22V17H2Z M6 10V13 M10 10V13 M14 10V13 M18 10V13 M6 17V20 M12 17V20 M18 17V20"),
        BRIDGE("M6 4H18V20H6Z M10 16H14 M2 9V15 M22 9V15"),
        LOGS("M4 3H20V21H4Z M8 8H16 M8 12H16 M8 16H13"),
        SETTINGS("M3 6H7 M11 6H21 M3 12H13 M17 12H21 M3 18H7 M11 18H21 M7 4H11V8H7Z M13 10H17V14H13Z M7 16H11V20H7Z"),
        BACK("M20 12H4 M11 5L4 12L11 19"),
        NEXT("M9 6L15 12L9 18"),
        REFRESH("M20 10A8 8 0 1 0 20 15 M20 4V10H14"),
        ADD("M4 12H20 M12 4V20"),
        PIN("M3 10L12 3L21 10 M5 9V20H11 M19 9V12 M17 14V22 M13 18H21"),
        SEARCH("M17 10A7 7 0 1 1 3 10A7 7 0 1 1 17 10 M15 15L21 21"),
        CLOSE("M5 5L19 19 M5 19L19 5"),
        CLOCK("M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12 M12 7V12L16 14"),
        DISTRO("M3 7L12 2L21 7V17L12 22L3 17Z M3 7L12 12L21 7 M12 12V22 M7.5 4.5L16.5 9.5");

        final Path path;
        Icon(String data) { path = PathParser.createPathFromPathData(data); }
    }

    final Context context;
    Ui(Context context) { this.context = context; }

    int dp(int size) { return Math.round(size * context.getResources().getDisplayMetrics().density); }

    GradientDrawable fill(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    void pad(View view, int horizontal, int vertical) {
        view.setPadding(dp(horizontal), dp(vertical), dp(horizontal), dp(vertical));
    }

    void click(View view, Runnable action) {
        view.setForeground(new RippleDrawable(ColorStateList.valueOf(0x24087868), null, fill(WHITE, 14)));
        view.setFocusable(true);
        view.setOnClickListener(v -> action.run());
    }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    LinearLayout row() {
        LinearLayout layout = new LinearLayout(context);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    LinearLayout content(LinearLayout parent) {
        ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = column();
        body.setPadding(dp(16), dp(6), dp(16), dp(28));
        scroll.addView(body);
        parent.addView(scroll, -1, -1);
        return body;
    }

    LinearLayout card(LinearLayout parent) {
        LinearLayout card = column();
        pad(card, 15, 14);
        card.setBackground(fill(WHITE, 18));
        parent.addView(card, -1, -2);
        space(parent, 12);
        return card;
    }

    LinearLayout group(LinearLayout parent) {
        LinearLayout group = column();
        group.setBackground(fill(WHITE, 16));
        group.setClipToOutline(true);
        parent.addView(group, -1, -2);
        space(parent, 8);
        return group;
    }

    LinearLayout line(LinearLayout group) {
        if (group.getChildCount() > 0) {
            View divider = new View(context);
            divider.setBackgroundColor(LINE);
            var params = new LinearLayout.LayoutParams(-1, dp(1));
            params.setMarginStart(dp(14));
            group.addView(divider, params);
        }
        LinearLayout line = row();
        line.setMinimumHeight(dp(52));
        pad(line, 14, 8);
        group.addView(line, -1, -2);
        return line;
    }

    void entry(LinearLayout group, Icon icon, String name, String detail, Runnable action) {
        LinearLayout row = line(group);
        icon(row, icon, action == null ? SUB : TEAL, 22);
        space(row, 13);
        LinearLayout labels = column();
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        text(labels, name, 15, INK, true);
        if (!detail.isEmpty()) {
            space(labels, 2);
            text(labels, detail, 13, SUB, false);
        }
        if (action != null) {
            icon(row, Icon.NEXT, SUB, 16);
            click(row, action);
        }
    }

    TextView single(TextView label) {
        label.setSingleLine();
        label.setEllipsize(TextUtils.TruncateAt.END);
        return label;
    }

    void badge(LinearLayout parent, String value, int color) {
        TextView label = text(parent, value, 12, color, true);
        pad(label, 9, 4);
        label.setBackground(fill(color == TEAL ? PALE : color == RED ? ROSE : color == BLUE ? SKY : PAPER, 9));
    }

    void space(LinearLayout parent, int size) {
        parent.addView(new View(context), dp(size), dp(size));
    }

    void expand(View view) {
        view.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
    }

    TextView text(LinearLayout parent, String value, int size, int color, boolean bold) {
        TextView text = new TextView(context);
        text.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        text.setTextSize(size);
        text.setTextColor(color);
        text.setText(value);
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setIncludeFontPadding(false);
        parent.addView(text, -2, -2);
        return text;
    }

    TextView title(LinearLayout parent, String value) {
        TextView title = text(parent, value, 12, SUB, true);
        title.setLetterSpacing(0.075f);
        pad(title, 3, 10);
        return title;
    }

    TextView code(LinearLayout parent, String value) {
        TextView code = text(parent, value, 13, INK, false);
        code.setTypeface(Typeface.MONOSPACE);
        code.setTextIsSelectable(true);
        return code;
    }

    View icon(LinearLayout parent, Icon icon, int color, int box) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.9f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        View view = new View(context) {
            @Override protected void onDraw(Canvas canvas) {
                float size = dp(Math.min(box, 21));
                canvas.translate((getWidth() - size) / 2, (getHeight() - size) / 2);
                canvas.scale(size / 24, size / 24);
                canvas.drawPath(icon.path, paint);
            }
        };
        parent.addView(view, dp(box), dp(box));
        return view;
    }

    void tool(LinearLayout parent, Icon icon, String name, Runnable action) {
        tool(parent, icon, name, INK, action);
    }

    void tool(LinearLayout parent, Icon icon, String name, int color, Runnable action) {
        View button = icon(parent, icon, color, 48);
        button.setContentDescription(name);
        click(button, action);
    }

    TextView button(LinearLayout parent, String name, int background, int color, Runnable action) {
        TextView button = text(parent, name, 15, color, true);
        button.setBackground(fill(background, 13));
        button.setMinHeight(dp(46));
        button.setGravity(Gravity.CENTER);
        pad(button, 14, 8);
        click(button, action);
        return button;
    }

    LinearLayout item(LinearLayout parent, Icon icon, String title, String detail, Runnable action) {
        LinearLayout row = row();
        row.setMinimumHeight(dp(60));
        pad(row, 12, 9);
        row.setBackground(fill(WHITE, 15));
        icon(row, icon, TEAL, 36).setBackground(fill(PALE, 12));
        space(row, 12);
        LinearLayout labels = column();
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        text(labels, title, 16, INK, true);
        if (!detail.isEmpty()) {
            space(labels, 3);
            text(labels, detail, 13, SUB, false);
        }
        if (action != null) {
            icon(row, Icon.NEXT, SUB, 18);
            click(row, action);
        }
        parent.addView(row, -1, -2);
        space(parent, 7);
        return row;
    }

    static void update(TextView view, String next) {
        if (!next.contentEquals(view.getText())) view.setText(next);
    }
}

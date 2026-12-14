package dev.linoid.core;

import static dev.linoid.core.Ui.*;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.Formatter;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

final class FilesPane {
    private final MainActivity app;
    private final Ui ui;
    private final AndroidStorage storage;
    private final LinearLayout container, crumbs, controls, search;
    private final TextView count;
    private final EditText query;
    private final ListView list;
    private final Adapter adapter = new Adapter();
    private List<GuestFiles.Entry> items = List.of();
    private boolean waiting;
    private int request;

    FilesPane(MainActivity app, LinearLayout parent) {
        this.app = app;
        container = parent;
        ui = app.ui;
        storage = app.core.storage;
        ui.pad(parent, 14, 0);
        controls = ui.row();
        HorizontalScrollView path = new HorizontalScrollView(app);
        path.setHorizontalScrollBarEnabled(false);
        crumbs = ui.row();
        path.addView(crumbs);
        controls.addView(path, new LinearLayout.LayoutParams(0, -2, 1));
        ui.tool(controls, Icon.REFRESH, "Refresh", this::load);
        ui.tool(controls, Icon.ADD, "Create", this::create);
        ui.tool(controls, Icon.SEARCH, "Search", () -> searching(true));
        parent.addView(controls);
        search = ui.row();
        search.setVisibility(View.GONE);
        query = new EditText(app);
        query.setHint("Search here");
        query.setTextSize(15);
        query.setSingleLine();
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        query.setOnEditorActionListener((v, id, event) -> {
            app.getWindow().getInsetsController().hide(WindowInsets.Type.ime());
            return true;
        });
        ui.pad(query, 13, 10);
        query.setBackground(ui.fill(WHITE, 14));
        search.addView(query, new LinearLayout.LayoutParams(0, -2, 1));
        ui.tool(search, Icon.CLOSE, "Close search", () -> searching(false));
        parent.addView(search);
        count = ui.text(parent, "", 13, SUB, false);
        ui.pad(count, 5, 7);
        list = new ListView(app);
        list.setDividerHeight(1);
        list.setBackground(ui.fill(WHITE, 16));
        list.setClipToOutline(true);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parentList, row, index, id) -> open(adapter.getItem(index)));
        parent.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        query.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void afterTextChanged(Editable value) { filter(); }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
        });
        load();
    }

    private void searching(boolean enabled) {
        search.setVisibility(enabled ? View.VISIBLE : View.GONE);
        controls.setVisibility(enabled ? View.GONE : View.VISIBLE);
        if (enabled) {
            query.requestFocus();
            query.post(() -> {
                if (query.isShown()) app.getSystemService(InputMethodManager.class)
                        .showSoftInput(query, InputMethodManager.SHOW_IMPLICIT);
            });
        } else {
            query.clearFocus();
            query.setText("");
            app.getWindow().getInsetsController().hide(WindowInsets.Type.ime());
        }
    }

    void refresh() {
        if (waiting && app.core.fedora.installed()) load();
    }

    boolean up() {
        if (search.isShown()) {
            searching(false);
            return true;
        }
        if (app.location.isEmpty()) return false;
        go(app.location.substring(0, Math.max(0, app.location.lastIndexOf('/'))));
        return true;
    }

    private void go(String next) {
        app.location = next;
        if (search.isShown()) searching(false);
        load();
    }

    private void crumb(String label, String path) {
        if (crumbs.getChildCount() > 1) ui.text(crumbs, "/", 17, SUB, false);
        TextView part = ui.text(crumbs, label, 17, TEAL, true);
        part.setSingleLine();
        ui.pad(part, 5, 12);
        ui.click(part, () -> go(path));
    }

    private void load() {
        String path = app.location;
        int ticket = ++request;
        crumbs.removeAllViews();
        crumb("/", "");
        StringBuilder current = new StringBuilder();
        if (!path.isEmpty()) for (String name : path.split("/")) {
            if (current.length() > 0) current.append('/');
            current.append(name);
            crumb(name, current.toString());
        }
        var scroll = (HorizontalScrollView) crumbs.getParent();
        scroll.post(() -> scroll.fullScroll(View.FOCUS_RIGHT));
        items = List.of();
        filter();
        waiting = !app.core.fedora.installed();
        if (waiting) {
            update(count, "Fedora will be available after initial startup.");
            return;
        }
        update(count, "Reading directory...");
        app.files.execute(() -> {
            try {
                var source = storage.locate(path);
                var entries = GuestFiles.list(source.root(), source.relative());
                app.runOnUiThread(() -> {
                    if (ticket != request || !container.isAttachedToWindow()) return;
                    items = entries;
                    filter();
                    list.setSelection(0);
                });
            } catch (Exception e) {
                app.runOnUiThread(() -> { if (ticket == request) update(count, e.getMessage()); });
            }
        });
    }

    private void filter() {
        String match = query.getText().toString().toLowerCase(Locale.ROOT);
        adapter.visible = match.isEmpty() ? items : items.stream()
                .filter(item -> item.name().toLowerCase(Locale.ROOT).contains(match)).collect(Collectors.toList());
        adapter.notifyDataSetChanged();
        count.setVisibility(adapter.getCount() == 0 ? View.VISIBLE : View.GONE);
        if (adapter.getCount() == 0) update(count, match.isEmpty() ? "Empty directory" : "No matches");
    }

    private void open(GuestFiles.Entry entry) {
        String path = (app.location.isEmpty() ? "" : app.location + "/") + entry.name();
        if (entry.directory() || (entry.link() != null && storage.locate(path).relative().isEmpty())) {
            go(path);
            return;
        }
        if (entry.link() != null) {
            preview(entry, "Symbolic link to " + entry.link() + "\nLinks are not followed outside the guest.");
            return;
        }
        app.files.execute(() -> {
            try {
                var source = storage.locate(path);
                String value = GuestFiles.inspect(source.root(), source.relative()).preview();
                app.runOnUiThread(() -> preview(entry, value.isEmpty() ? "Empty file" : value));
            } catch (Exception e) {
                app.runOnUiThread(() -> preview(entry, e.getMessage()));
            }
        });
    }

    private void preview(GuestFiles.Entry entry, String data) {
        if (!container.isAttachedToWindow()) return;
        LinearLayout frame = ui.column();
        LinearLayout body = ui.content(frame);
        ui.title(body, size(entry) + "   /   " + Integer.toOctalString(entry.mode()) + "   /   Preview up to 8 KiB");
        ui.code(body, data);
        var dialog = new AlertDialog.Builder(app).setTitle(entry.name()).setView(frame)
                .setPositiveButton("Close", null);
        if (entry.link() == null) {
            String path = (app.location.isEmpty() ? "" : app.location + "/") + entry.name();
            dialog.setNeutralButton("Export", (d, which) -> app.transfers.export(path, entry.name()));
        }
        dialog.show();
    }

    private void create() {
        if (waiting) return;
        EditText name = new EditText(app);
        name.setHint("Name");
        name.setSingleLine();
        boolean[] folder = {true};
        String directory = app.location;
        new AlertDialog.Builder(app).setTitle("Create in /" + directory)
                .setSingleChoiceItems(new String[]{"Directory", "Empty file"}, 0,
                        (dialog, which) -> folder[0] = which == 0)
                .setView(name).setNegativeButton("Cancel", null)
                .setPositiveButton("Create", (dialog, which) -> {
                    String value = name.getText().toString();
                    app.files.execute(() -> {
                        try {
                            var source = storage.locate(directory);
                            GuestFiles.create(source.root(), source.relative(), value, folder[0]);
                            app.runOnUiThread(() -> { if (container.isAttachedToWindow()) load(); });
                        } catch (Exception e) {
                            app.runOnUiThread(() -> Toast.makeText(app, e.getMessage(), Toast.LENGTH_LONG).show());
                        }
                    });
                }).show();
    }

    private String size(GuestFiles.Entry entry) {
        return Formatter.formatShortFileSize(app, entry.size());
    }

    private final class Adapter extends BaseAdapter {
        List<GuestFiles.Entry> visible = List.of();
        @Override public int getCount() { return visible.size(); }
        @Override public GuestFiles.Entry getItem(int position) { return visible.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            GuestFiles.Entry entry = getItem(position);
            LinearLayout row = ui.row();
            ui.pad(row, 14, 13);
            Icon icon = entry.directory() ? Icon.FILES : entry.link() == null ? Icon.FILE : Icon.LINK;
            ui.icon(row, icon, entry.directory() ? TEAL : BLUE, 24);
            ui.space(row, 13);
            TextView name = ui.text(row, entry.name(), 15, INK, true);
            name.setMaxLines(2);
            ui.expand(name);
            ui.text(row, entry.directory() ? "Folder" : entry.link() == null ? size(entry) : "Link", 13, SUB, false);
            return row;
        }
    }
}

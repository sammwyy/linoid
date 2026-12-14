package dev.linoid.core;

import static dev.linoid.core.PackageJobs.Action;
import static dev.linoid.core.Ui.*;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

final class PackagesPane {
    private static final int INSTALLED = 0, SEARCH = 1, REPOS = 2;
    private final MainActivity app;
    private final Ui ui;
    private final CoreService core;
    private final PackageJobs jobs;
    private final LinearLayout panel;
    private final Adapter adapter = new Adapter();
    private TextView notice, count;
    private EditText query;
    private ProgressBar progress;
    private LinearLayout sources;
    private int revision = -1;

    PackagesPane(MainActivity app, LinearLayout panel) {
        this.app = app;
        this.panel = panel;
        ui = app.ui;
        core = app.core;
        jobs = core.packages;
        if (!core.running() || jobs == null) {
            LinearLayout body = ui.content(panel);
            ui.text(ui.card(body), core.running() ? "Package management requires compatibility mode."
                    : "Start Fedora to manage packages.", 15, SUB, false);
            ui.entry(ui.group(body), Icon.HOME, "Go to overview", "", () -> app.navigate(MainActivity.Page.OVERVIEW));
            boolean running = core.running();
            app.refresh = () -> { if (running != core.running()) app.render(); };
            return;
        }
        ui.pad(panel, 14, 4);
        show(app.packageTab);
        app.refresh = this::refresh;
    }

    private void show(int page) {
        app.packageTab = page;
        panel.removeAllViews();
        LinearLayout tabs = ui.row();
        panel.addView(tabs);
        String[] labels = {"Installed", "Find", "Repos"};
        for (int i = 0; i < labels.length; i++) {
            int tab = i;
            if (i > 0) ui.space(tabs, 6);
            TextView button = ui.button(tabs, labels[i], tab == page ? INK : WHITE, tab == page ? WHITE : SUB, () -> {
                if (app.packageTab != tab) {
                    app.hideKeyboard();
                    show(tab);
                }
            });
            button.setSelected(tab == page);
            button.setTextSize(14);
            ui.pad(button, 4, 6);
            ui.expand(button);
        }
        ui.space(panel, 8);
        progress = new ProgressBar(app, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        panel.addView(progress, -1, ui.dp(5));
        notice = ui.text(panel, "", 14, SUB, false);
        notice.setMaxLines(4);
        ui.pad(notice, 4, 8);
        ui.click(notice, () -> new AlertDialog.Builder(app).setTitle("DNF").setMessage(jobs.message)
                .setPositiveButton("Close", null).show());
        if (page == REPOS) {
            sources = ui.content(panel);
            ui.pad(sources, 0, 0);
            if (jobs.active == null) jobs.run(Action.REPOS, "");
        } else {
            searchBox(page == SEARCH);
            if (!jobs.loaded() && jobs.active == null) jobs.run(Action.INSTALLED, "");
        }
        revision = -1;
        refresh();
    }

    private void searchBox(boolean search) {
        LinearLayout bar = ui.row();
        panel.addView(bar);
        query = new EditText(app);
        query.setSingleLine();
        query.setTextSize(15);
        query.setTextColor(INK);
        query.setHintTextColor(SUB);
        query.setHint(search ? "Fedora package name" : "Filter installed packages");
        query.setBackground(ui.fill(WHITE, 12));
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        ui.pad(query, 12, 10);
        bar.addView(query, new LinearLayout.LayoutParams(0, -2, 1));
        if (search) {
            query.setText(jobs.query);
            ui.tool(bar, Icon.SEARCH, "Search repositories", this::search);
        } else {
            ui.tool(bar, Icon.REFRESH, "Refresh packages", () -> run(Action.INSTALLED, ""));
            query.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int n, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int n) {}
                @Override public void afterTextChanged(Editable s) { filter(); }
            });
        }
        query.setOnEditorActionListener((v, action, event) -> {
            if (search) search();
            else app.hideKeyboard();
            return true;
        });
        LinearLayout header = ui.row();
        panel.addView(header);
        count = ui.text(header, "", 13, SUB, true);
        ui.expand(count);
        ui.pad(count, 4, 12);
        if (!search) ui.button(header, "Check", PAPER, TEAL, () -> run(Action.CHECK, ""));
        ListView list = new ListView(app);
        list.setBackground(ui.fill(WHITE, 16));
        list.setClipToOutline(true);
        list.setDividerHeight(1);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, index, id) -> details(adapter.getItem(index)));
        panel.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private void search() {
        String value = query.getText().toString().trim();
        if (!PackageJobs.valid(value) || value.length() < 2) {
            query.setError("Enter at least two characters from a package name");
            return;
        }
        app.hideKeyboard();
        run(Action.SEARCH, value);
    }

    private void run(Action action, String arg) {
        jobs.run(action, arg);
        refresh();
    }

    private void refresh() {
        if (jobs != core.packages || !core.running()) { app.render(); return; }
        if (revision == jobs.revision) return;
        revision = jobs.revision;
        progress.setVisibility(jobs.active == null ? View.GONE : View.VISIBLE);
        notice.setVisibility(jobs.message.isEmpty() ? View.GONE : View.VISIBLE);
        notice.setTextColor(jobs.error ? RED : TEAL);
        update(notice, jobs.message);
        if (app.packageTab == REPOS) repositories();
        else filter();
    }

    private void filter() {
        boolean search = app.packageTab == SEARCH;
        String value = search ? "" : query.getText().toString().trim().toLowerCase(Locale.ROOT);
        adapter.rows.clear();
        for (var item : jobs.items(search)) {
            if (item.name().toLowerCase(Locale.ROOT).contains(value)) adapter.rows.add(item);
        }
        if (search) {
            String term = jobs.query.toLowerCase(Locale.ROOT);
            adapter.rows.sort(Comparator.comparingInt(item -> item.name().equalsIgnoreCase(term) ? 0
                    : item.name().toLowerCase(Locale.ROOT).startsWith(term) ? 1 : 2));
        }
        adapter.notifyDataSetChanged();
        String text = adapter.rows.size() + (search ? adapter.rows.size() == 1 ? " match" : " matches" : " installed");
        if (search && jobs.query.isEmpty()) text = "First search may download repository metadata.";
        else if (search) text += " for " + jobs.query;
        update(count, text);
    }

    private void details(PackageJobs.Item item) {
        boolean installed = jobs.installed(item.name());
        String text = item.version() + "  /  " + item.arch() + "\n\n" + item.summary();
        var dialog = new AlertDialog.Builder(app).setTitle(item.name()).setNegativeButton("Close", null);
        if (installed) text += "\n\nInstalled";
        else if (jobs.active == null && app.packageTab == SEARCH) {
            text += "\n\nInstall this package and its required dependencies from the enabled Fedora repositories?";
            dialog.setPositiveButton("Install", (d, which) -> run(Action.INSTALL, item.name()));
        }
        dialog.setMessage(text).show();
    }

    private void repositories() {
        sources.removeAllViews();
        LinearLayout top = ui.row();
        sources.addView(top);
        ui.expand(ui.title(top, "FEDORA 44 REPOSITORIES"));
        ui.tool(top, Icon.REFRESH, "Reload repositories", () -> run(Action.REPOS, ""));
        var repos = jobs.repos;
        if (repos == null) {
            if (jobs.active == null && !jobs.error) jobs.run(Action.REPOS, "");
            return;
        }
        LinearLayout list = ui.group(sources);
        repo(list, "Fedora", "fedora  /  Base release", repos.fedora(), new PackageJobs.Repos(!repos.fedora(), repos.updates()));
        repo(list, "Updates", "updates  /  Package updates", repos.updates(), new PackageJobs.Repos(repos.fedora(), !repos.updates()));
        ui.text(sources, "Changes also apply to DNF in the terminal. Installed packages are not affected.", 13, SUB, false);
        ui.space(sources, 16);
        if (repos.fedora() || repos.updates()) {
            ui.entry(ui.group(sources), Icon.REFRESH, "Refresh metadata", "Download the latest package index", () -> run(Action.REFRESH, ""));
        } else ui.text(sources, "Enable a repository to find packages.", 14, SUB, true);
    }

    private void repo(LinearLayout list, String title, String detail, boolean enabled, PackageJobs.Repos next) {
        LinearLayout row = ui.line(list);
        LinearLayout labels = ui.column();
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        ui.text(labels, title, 16, INK, true);
        ui.text(labels, detail, 13, SUB, false);
        Switch toggle = new Switch(app);
        toggle.setContentDescription(title);
        toggle.setChecked(enabled);
        toggle.setEnabled(jobs.active == null);
        toggle.setOnCheckedChangeListener((v, checked) -> {
            jobs.configure(next);
            refresh();
        });
        row.addView(toggle, -2, ui.dp(48));
    }

    private final class Adapter extends BaseAdapter {
        private final List<PackageJobs.Item> rows = new ArrayList<>();
        @Override public int getCount() { return rows.size(); }
        @Override public PackageJobs.Item getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            LinearLayout row = (LinearLayout) recycled;
            if (row == null) {
                row = ui.row();
                ui.pad(row, 14, 10);
                LinearLayout labels = ui.column();
                row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
                ui.single(ui.text(labels, "", 15, INK, true));
                ui.space(labels, 3);
                ui.single(ui.text(labels, "", 13, SUB, false));
                ui.icon(row, Icon.NEXT, SUB, 16);
            }
            PackageJobs.Item item = getItem(position);
            LinearLayout labels = (LinearLayout) row.getChildAt(0);
            update((TextView) labels.getChildAt(0), item.name());
            update((TextView) labels.getChildAt(2), item.version() + "  /  " + item.arch());
            return row;
        }
    }
}

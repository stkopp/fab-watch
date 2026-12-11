package com.fabwatch.android;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.BaseAdapter;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.text.DateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class MainActivity extends Activity {
    static volatile boolean foreground;
    private static final int BG = 0xff19171f, PANEL = 0xff282431, INK = 0xfff7f1ff;
    private static final int MUTED = 0xffc2b6cf, ACCENT = 0xffd7b5ff, EDGE = 0xff463b55;
    private static final int PAGE = 25;
    private static final String[] TYPES = {"All types", "Reviews", "Discussion comments", "Rating changes",
            "Engine releases", "Engine previews", "Engine hotfixes"};
    private static final String[] TYPE_KEYS = {"", "review", "comment", "rating", "release", "preview", "hotfix"};
    private static final String[] SORTS = {"Newest first", "Oldest first", "By type"};
    private static final String[] SORT_KEYS = {"newest", "oldest", "type"};
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Settings prefs;
    private WatchStore db;
    private LinearLayout root, items;
    private ScrollView scroll;
    private ListView activityList;
    private FeedAdapter feed;
    private LinearLayout filters, pageControls;
    private TextView pageNumber, emptyActivity;
    private Button previousPage, nextPage, typeButton, sortButton;
    private TextView status;
    private Button unreadButton, activityButton, productsButton, enableAlerts, checkButton;
    private ProgressBar checkProgress;
    private AlertDialog compatibilityDialog;
    private boolean unreadOnly, products, wasOnline, openedBackgroundSettings;
    private int page, type, sort;
    private WatchStore.FeedState activitySnapshot;
    private String catalogSnapshot;
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            boolean online = WatchWork.online(MainActivity.this);
            if (online && !wasOnline) WatchWork.checkInApp(MainActivity.this, false);
            wasOnline = online;
            render();
            maybeShowCompatibility(false);
            handler.postDelayed(this, 2000);
        }
    };

    @Override public void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        prefs = new Settings(this);
        db = new WatchStore(this);
        Notices.channels(this);
        build();
        db.trimHistory(prefs);
        WatchWork.schedule(this, prefs);
        Notices.sync(this);
        openFromIntent(getIntent());
    }

    @Override protected void onStart() {
        super.onStart();
        if (openedBackgroundSettings) {
            openedBackgroundSettings = false;
            WatchWork.repairSchedule(this, prefs);
        }
        wasOnline = WatchWork.online(this);
        WatchWork.checkInApp(this, false);
        handler.post(refresh);
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        foreground = true;
        if (prefs.automatic() && !prefs.values.getBoolean("backgroundSetupShown", false)
                && (backgroundLimited() || !Notices.permitted(this))) {
            prefs.values.edit().putBoolean("backgroundSetupShown", true).apply();
            backgroundSetup();
        }
    }

    @Override protected void onPause() {
        foreground = false;
        super.onPause();
    }

    @Override protected void onStop() {
        handler.removeCallbacks(refresh);
        super.onStop();
    }

    @Override protected void onDestroy() {
        db.close();
        super.onDestroy();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        openFromIntent(intent);
    }

    private void openFromIntent(Intent intent) {
        String version = Notices.compatibilityIntent(intent);
        if (version != null && version.equals(Compatibility.release(db))) maybeShowCompatibility(true);
        long id = intent.getLongExtra("event", 0);
        if (id <= 0) return;
        WatchStore.Row row = db.row(id);
        if (row != null && prefs.included(row.event())) showDetails(row);
        intent.removeExtra("event");
    }

    private void build() {
        root = column();
        root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                root.setPadding(bars.left + dp(16), bars.top + dp(12),
                        bars.right + dp(16), bars.bottom);
            } else {
                root.setPadding(dp(16), dp(12), dp(16), 0);
            }
            return insets;
        });
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        setContentView(root);
        root.requestApplyInsets();

        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = label("Fab Watch", 27, INK);
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        header.addView(name, weighted());
        Button options = button("Settings", false, this::settingsDialog);
        header.addView(options);
        root.addView(header);

        status = label("", 14, MUTED);
        status.setPadding(0, dp(6), 0, dp(10));
        root.addView(status);
        enableAlerts = button("Enable notifications", false, this::askNotifications);
        root.addView(enableAlerts);
        LinearLayout controls = row();
        checkButton = button("Check now", true, () -> {
            WatchWork.checkInApp(this, true);
            renderStatus();
        });
        controls.addView(checkButton, weighted());
        unreadButton = button("Unread", false, () -> {
            unreadOnly = !unreadOnly || products;
            selectTab(false);
        });
        controls.addView(unreadButton, weighted());
        root.addView(controls);
        checkProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        checkProgress.setIndeterminate(true);
        checkProgress.setIndeterminateTintList(ColorStateList.valueOf(ACCENT));
        checkProgress.setVisibility(View.GONE);
        root.addView(checkProgress, new LinearLayout.LayoutParams(-1, dp(5)));

        LinearLayout tabs = row();
        activityButton = button("Activity", false, () -> {
            unreadOnly = false;
            selectTab(false);
        });
        productsButton = button("Products", false, () -> selectTab(true));
        tabs.addView(activityButton, weighted());
        tabs.addView(productsButton, weighted());
        root.addView(tabs);

        filters = row();
        typeButton = button(TYPES[type], false, () -> filterMenu(TYPES, type, choice -> {
            type = choice;
            typeButton.setText(TYPES[type]);
            selectTab(false);
        }));
        sortButton = button(SORTS[sort], false, () -> filterMenu(SORTS, sort, choice -> {
            sort = choice;
            sortButton.setText(SORTS[sort]);
            selectTab(false);
        }));
        filters.addView(typeButton, weighted());
        filters.addView(sortButton, weighted());
        root.addView(filters);
        activityList = new ListView(this);
        activityList.setDivider(null);
        activityList.setDividerHeight(dp(8));
        activityList.setPadding(0, dp(8), 0, dp(14));
        activityList.setClipToPadding(false);
        feed = new FeedAdapter();
        activityList.setAdapter(feed);
        activityList.setOnItemClickListener((parent, view, index, id) -> showDetails(feed.getItem(index)));
        root.addView(activityList, new LinearLayout.LayoutParams(-1, 0, 1));
        emptyActivity = label("", 16, MUTED);
        root.addView(emptyActivity, new LinearLayout.LayoutParams(-1, 0, 1));
        pageControls = row();
        pageControls.setGravity(Gravity.CENTER_VERTICAL);
        previousPage = button("Previous", false, () -> movePage(-1));
        nextPage = button("Next", false, () -> movePage(1));
        pageNumber = label("", 13, MUTED);
        pageNumber.setGravity(Gravity.CENTER);
        pageControls.addView(previousPage, weighted());
        pageControls.addView(pageNumber);
        pageControls.addView(nextPage, weighted());
        root.addView(pageControls);

        scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        items = column();
        items.setPadding(0, dp(8), 0, dp(16));
        scroll.addView(items);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private void filterMenu(String[] choices, int selected, java.util.function.IntConsumer onChoice) {
        new AlertDialog.Builder(this).setSingleChoiceItems(choices, selected, (dialog, index) -> {
            dialog.dismiss();
            onChoice.accept(index);
        }).setNegativeButton("Cancel", null).show();
    }

    private void selectTab(boolean catalog) {
        products = catalog;
        page = 0;
        activitySnapshot = null;
        catalogSnapshot = null;
        scroll.scrollTo(0, 0);
        render();
        activityList.setSelection(0);
    }

    private void renderStatus() {
        if (status == null || isFinishing()) return;
        String seller = prefs.seller(), scope = prefs.sellerScope();
        boolean online = WatchWork.online(this);
        boolean checking = WatchWork.checking();
        if (checkButton.isEnabled() == checking) {
            checkButton.setEnabled(!checking);
            checkButton.setText(checking ? "Checking…" : "Check now");
            checkButton.setTextColor(checking ? ACCENT : 0xff24162f);
            checkButton.setBackground(checking ? background(0xff433352, 12)
                    : new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x40ffffff),
                        background(ACCENT, 12), null));
            checkProgress.setVisibility(checking ? View.VISIBLE : View.GONE);
        }
        String line = seller.isEmpty() ? "Add a Fab seller link in Settings" : db.meta(scope, "sellerName", seller);
        if (!online) line += "  ·  Offline";
        else if (checking) line += "  ·  Checking…";
        StringBuilder detail = new StringBuilder(line);
        if (!seller.isEmpty()) {
            appendStatus(detail, "Fab", scope, prefs.interval(), online, checking);
        }
        if (prefs.engine()) appendStatus(detail, "Unreal Engine", Settings.ENGINE, prefs.engineInterval(), online, checking);
        if (!prefs.automatic()) detail.append("\nAutomatic checks are off");
        enableAlerts.setVisibility(Notices.permitted(this) ? View.GONE : View.VISIBLE);
        status.setText(detail.toString());
    }

    private void appendStatus(StringBuilder text, String source, String scope, int minutes, boolean online, boolean checking) {
        long last = db.time(scope, "success");
        long attempt = db.time(scope, "attempt");
        String error = db.meta(scope, "error", "");
        text.append("\n").append(source).append(" · ");
        if (online && !error.isEmpty()) text.append(error).append(" · ");
        if (last == 0) text.append("Waiting for first successful check");
        else {
            text.append("Last successful check ").append(date(last));
        }
        if (attempt > last) {
            text.append(" · Last attempt ").append(date(attempt));
        }
        if (prefs.automatic() && !checking && WatchWork.due(last, minutes, System.currentTimeMillis())) {
            text.append(" · Check due");
        }
    }

    private void render() {
        if (isFinishing() || items == null) return;
        renderStatus();
        long now = System.currentTimeMillis();
        int pending = db.feedState(prefs, true, "", now).count();
        unreadButton.setText((unreadOnly && !products ? "Showing unread" : "Unread") + "  " + pending);
        activityButton.setTextColor(products ? MUTED : ACCENT);
        productsButton.setTextColor(products ? ACCENT : MUTED);
        scroll.setVisibility(products ? View.VISIBLE : View.GONE);
        filters.setVisibility(products ? View.GONE : View.VISIBLE);
        if (products) {
            activityList.setVisibility(View.GONE);
            emptyActivity.setVisibility(View.GONE);
            pageControls.setVisibility(View.GONE);
            renderProducts();
            return;
        }
        WatchStore.FeedState snapshot = db.feedState(prefs, unreadOnly, TYPE_KEYS[type], now);
        int pages = Math.max(1, (snapshot.count() + PAGE - 1) / PAGE);
        page = Math.min(page, pages - 1);
        boolean continuous = prefs.continuous();
        int offset = continuous ? 0 : page * PAGE;
        int visible = continuous ? snapshot.count() : Math.min(PAGE, snapshot.count() - offset);
        activityList.setVisibility(visible == 0 ? View.GONE : View.VISIBLE);
        emptyActivity.setVisibility(visible == 0 ? View.VISIBLE : View.GONE);
        emptyActivity.setText(unreadOnly ? "You're caught up." : "No activity in this view.");
        pageControls.setVisibility(!continuous && pages > 1 ? View.VISIBLE : View.GONE);
        previousPage.setEnabled(page > 0);
        nextPage.setEnabled(page + 1 < pages);
        pageNumber.setText((page + 1) + " / " + pages);
        if (!snapshot.equals(activitySnapshot)) {
            activitySnapshot = snapshot;
            feed.refresh(offset, visible, now);
        }
    }

    private void renderProducts() {
        String raw = prefs.seller().isEmpty() ? "[]" : db.meta(prefs.sellerScope(), "catalog", "[]");
        Map<String, String> compatibility = db.compatibility(prefs.sellerScope());
        String snapshot = raw + compatibility;
        if (snapshot.equals(catalogSnapshot)) return;
        catalogSnapshot = snapshot;
        items.removeAllViews();
        try {
            JSONArray catalog = new JSONArray(raw);
            if (catalog.length() == 0) empty("No products to show.");
            for (int i = page * PAGE; i < Math.min(catalog.length(), (page + 1) * PAGE); i++) {
                JSONObject item = catalog.getJSONObject(i);
                String id = item.getString("id"), title = item.getString("title");
                LinearLayout card = card();
                card.addView(label(title, 18, INK));
                card.addView(label("bundles".equals(item.optString("path")) ? "Bundle" : "Listing", 13, MUTED));
                String versions = Compatibility.displayVersions(compatibility.getOrDefault(Compatibility.VERSIONS + id, ""));
                if (!versions.isEmpty()) card.addView(label(versions, 13, MUTED));
                card.addView(button("UE update reminders…", false, () -> productCompatibility(
                        prefs.sellerScope(), id, title, Compatibility.release(db), this::renderProducts)));
                card.addView(button("Open on Fab", false, () -> open(item.optString("url"))));
            }
            navigation(catalog.length() > (page + 1) * PAGE);
        } catch (JSONException error) {
            empty("The saved catalog could not be read.");
        }
    }

    private void productCompatibility(String scope, String id, String title, String version, Runnable update) {
        String key = Compatibility.MUTE + id;
        String current = db.meta(scope, key, "");
        String[] values = version.isEmpty() ? new String[]{"", "all"} : new String[]{"", version, "all"};
        String[] labels = version.isEmpty()
                ? new String[]{"Remind me about updates", "Mute all future releases"}
                : new String[]{"Remind me about updates", "Mute Unreal Engine " + version + " only",
                    "Mute all future releases"};
        int[] choice = {Math.max(0, List.of(values).indexOf(current))};
        new AlertDialog.Builder(this).setTitle(title)
                .setSingleChoiceItems(labels, choice[0], (dialog, selected) -> choice[0] = selected)
                .setNegativeButton("Cancel", null).setPositiveButton("Save", (dialog, ignored) -> {
                    db.save(scope, key, values[choice[0]]);
                    Notices.sync(this);
                    update.run();
                }).show();
    }

    private void maybeShowCompatibility(boolean explicit) {
        if (compatibilityDialog != null || isFinishing() || (!explicit && !hasWindowFocus())) return;
        if (!prefs.compatibility() || prefs.seller().isEmpty()) return;
        String scope = prefs.sellerScope(), version = Compatibility.release(db);
        if (version.isEmpty()) return;
        long notice = db.time(scope, Compatibility.NOTICE + version);
        if (!explicit && notice <= db.time(scope, Compatibility.PRESENTED + version)) return;
        List<Compatibility.Product> missing = Compatibility.missing(db, prefs, version);
        if (missing.isEmpty()) return;
        db.save(scope, Compatibility.PRESENTED + version, Long.toString(notice));
        Notices.dismissCompatibility(this);
        showCompatibility(scope, version, missing);
    }

    private void showCompatibility(String scope, String version, List<Compatibility.Product> products) {
        ScrollView view = new ScrollView(this);
        LinearLayout list = column();
        list.setPadding(dp(18), dp(4), dp(18), dp(12));
        view.addView(list);
        list.addView(label("These Fab products do not list support for this release.", 14, INK));
        for (Compatibility.Product product : products) {
            LinearLayout row = row();
            TextView cross = label("✕", 25, 0xffff526c);
            cross.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            cross.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.addView(cross);
            LinearLayout info = column();
            info.setPadding(dp(8), 0, 0, dp(8));
            info.addView(label(product.title(), 17, INK));
            info.addView(label(Compatibility.displayVersions(product.versions()), 13, MUTED));
            info.addView(button("Reminder settings…", false, () -> productCompatibility(scope,
                    product.id(), product.title(), version, () -> {
                        List<Compatibility.Product> remaining = Compatibility.missing(db, prefs, version);
                        if (compatibilityDialog != null) compatibilityDialog.dismiss();
                        if (!remaining.isEmpty()) showCompatibility(scope, version, remaining);
                    })));
            row.addView(info, weighted());
            list.addView(row);
        }
        list.addView(button("Hide this release for all products", false, () -> {
            db.save(scope, Compatibility.HIDDEN, version);
            if (compatibilityDialog != null) compatibilityDialog.dismiss();
            Notices.sync(this);
        }));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Unreal Engine " + version + " compatibility")
                .setView(view).setPositiveButton("Hide this time", null).create();
        compatibilityDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (compatibilityDialog == dialog) compatibilityDialog = null;
        });
        dialog.show();
    }

    private void navigation(boolean next) {
        if (page == 0 && !next) return;
        LinearLayout nav = row();
        Button previous = button("Previous", false, () -> movePage(-1));
        previous.setEnabled(page > 0);
        Button forward = button("Next", false, () -> movePage(1));
        forward.setEnabled(next);
        nav.addView(previous, weighted());
        nav.addView(forward, weighted());
        items.addView(nav);
    }

    private void movePage(int offset) {
        page += offset;
        catalogSnapshot = null;
        activitySnapshot = null;
        scroll.scrollTo(0, 0);
        render();
        activityList.setSelection(0);
    }

    private final class FeedAdapter extends BaseAdapter {
        private final LinkedHashMap<Integer, List<WatchStore.Row>> pages = new LinkedHashMap<>(4, 0.75f, true);
        private int offset, count;
        private long clock;

        void refresh(int offset, int count, long clock) {
            this.offset = offset;
            this.count = count;
            this.clock = clock;
            pages.clear();
            notifyDataSetChanged();
        }

        @Override public int getCount() { return count; }

        @Override public WatchStore.Row getItem(int position) {
            int index = position / PAGE;
            List<WatchStore.Row> rows = pages.get(index);
            if (rows == null) {
                rows = db.rows(prefs, unreadOnly, TYPE_KEYS[type], SORT_KEYS[sort], PAGE, offset + index * PAGE, clock);
                pages.put(index, rows);
                if (pages.size() > 3) pages.remove(pages.keySet().iterator().next());
            }
            int inPage = position % PAGE;
            return inPage < rows.size() ? rows.get(inPage) : null;
        }

        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            LinearLayout view = recycled instanceof LinearLayout ? (LinearLayout) recycled : cardSurface();
            view.removeAllViews();
            WatchStore.Row entry = getItem(position);
            if (entry != null) bindCard(view, entry);
            return view;
        }
    }

    private void bindCard(LinearLayout card, WatchStore.Row row) {
        Event event = row.event();
        long now = System.currentTimeMillis();
        String state = event.scheduled(now) ? "Scheduled" : event.own() ? "Seller" : row.read() ? "" : "Unread";
        card.addView(label(event.caption() + (state.isEmpty() ? "" : "  ·  " + state), 13, ACCENT));
        TextView title = label(event.title(), 19, INK);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        card.addView(title);
        if (!event.ratingText().isEmpty()) card.addView(label(event.ratingText(), 17, 0xffffd478));
        TextView body = label(event.details(), 14, INK);
        body.setMaxLines(4);
        body.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(body);
        String timing = row.snooze() > now ? "  ·  Snoozed until " + date(row.snooze()) : "";
        long scheduled = event.available() > 0 ? event.available() : event.created();
        card.addView(label(date(scheduled) + timing, 12, MUTED));
    }

    private void showDetails(WatchStore.Row row) {
        if (row == null || (row = db.row(row.id())) == null || !prefs.included(row.event())) return;
        Event event = row.event();
        long id = row.id();
        String expiry = event.expires() > 0 ? "Expires " + date(event.expires()) : "";
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle(event.title())
                .setMessage(Sources.join(event.caption(), event.ratingText(), event.details(), expiry))
                .setNegativeButton("Close", null);
        if (HttpJson.safeSource(event.url())) dialog.setNeutralButton("Open source", (d, w) -> open(event.url()));
        if (!row.read() && !event.scheduled(System.currentTimeMillis())) {
            dialog.setPositiveButton("Actions", (d, w) -> new AlertDialog.Builder(this)
                .setTitle("Reminder")
                .setItems(new String[]{"Mark as read", "Snooze " + prefs.snoozeMinutes() + " min", "Choose snooze time…"},
                        (picker, option) -> {
                            if (option == 2) snoozeDialog(id);
                            else Notices.action(this, id, option == 0, prefs.snoozeMinutes());
                            render();
                        }).show());
        }
        dialog.show();
    }

    private void snoozeDialog(long id) {
        LinearLayout form = column();
        form.setPadding(dp(20), 0, dp(20), 0);
        EditText minutes = minutes(form, "Remind me in (min)", prefs.snoozeMinutes());
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Remind me later").setView(form)
                .setPositiveButton("Snooze", null).setNegativeButton("Cancel", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                Notices.action(this, id, false, value(minutes, 1));
                dialog.dismiss();
                render();
            } catch (IllegalArgumentException error) {
                minutes.setError(error.getMessage());
            }
        }));
        dialog.show();
    }

    private void settingsDialog() {
        LinearLayout form = column();
        form.setPadding(dp(20), 0, dp(20), dp(8));
        ScrollView view = new ScrollView(this);
        view.addView(form);
        form.addView(label("Fab seller link", 14, INK));
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        field.setHint("fab.com/sellers/YourName");
        if (!prefs.seller().isEmpty()) field.setText(Sources.FAB + "/sellers/" + Uri.encode(prefs.seller()));
        form.addView(field);
        EditText interval = minutes(form, "Fab check interval (min)", prefs.interval());
        CheckBox auto = checkBox(form, "Automatic checks", prefs.automatic());
        form.addView(button("Background setup…", false, this::backgroundSetup));
        CheckBox engine = checkBox(form, "Unreal Engine releases and previews", prefs.engine());
        CheckBox hotfix = checkBox(form, "Include hotfixes", prefs.hotfix());
        EditText engineInterval = minutes(form, "Engine check interval (min)", prefs.engineInterval());
        form.addView(label("UE compatibility", 16, ACCENT));
        CheckBox compatibility = checkBox(form, "Remind me about products missing the latest UE release", prefs.compatibility());
        EditText compatibilityMinutes = minutes(form, "Repeat compatibility reminder (min)", prefs.compatibilityMinutes());
        String hiddenVersion = db.meta(prefs.sellerScope(), Compatibility.HIDDEN, "");
        CheckBox restoreCompatibility = hiddenVersion.isEmpty() ? null
                : checkBox(form, "Restore reminders for Unreal Engine " + hiddenVersion, false);
        form.addView(label("Activity and history", 16, ACCENT));
        CheckBox continuous = checkBox(form, "Load more activity as you scroll", prefs.continuous());
        CheckBox author = checkBox(form, "Show seller-authored comments", prefs.showAuthor());
        CheckBox keepAll = checkBox(form, "Keep all history", prefs.historyLimit() == 0);
        EditText history = minutes(form, "Read items to keep (unread items are kept)",
                prefs.historyLimit() == 0 ? 50 : prefs.historyLimit());
        history.setEnabled(!keepAll.isChecked());
        keepAll.setOnCheckedChangeListener((box, checked) -> history.setEnabled(!checked));
        form.addView(label("Notifications and repeats", 16, ACCENT));
        EditText snooze = minutes(form, "Default snooze (min)", prefs.snoozeMinutes());
        EditText testDelay = minutes(form, "Test notification delay (min)", prefs.testDelay());
        EditText testLifetime = minutes(form, "Remove test after (min)", prefs.testLifetime());
        CheckBox[] enabled = new CheckBox[Settings.KINDS.length];
        EditText[] repeats = new EditText[Settings.KINDS.length];
        for (int i = 0; i < enabled.length; i++) {
            String kind = Settings.KINDS[i];
            Event sample = new Event("", "", kind, "", "", "", 0, 0, true);
            enabled[i] = checkBox(form, sample.caption(), prefs.alert(kind));
            repeats[i] = minutes(form, "Repeat (min, 0 for once)", prefs.repeat(kind));
        }
        form.addView(button("Allow Android notifications", false, this::askNotifications));
        form.addView(button("Schedule test notification…", false, () -> testNotification(testDelay, testLifetime)));

        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Settings").setView(view)
                .setPositiveButton("Save", null).setNegativeButton("Cancel", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                String raw = field.getText().toString().trim();
                String seller = raw.isEmpty() ? "" : Sources.sellerFromUrl(raw);
                int every = value(interval, 15), engineEvery = value(engineInterval, 15);
                int[] reminder = new int[repeats.length];
                for (int i = 0; i < repeats.length; i++) reminder[i] = value(repeats[i], 0);
                boolean changed = !seller.equals(prefs.seller()) || engine.isChecked() != prefs.engine()
                        || compatibility.isChecked() != prefs.compatibility()
                        || hotfix.isChecked() != prefs.hotfix();
                if (!seller.isEmpty() && db.time(Settings.sellerScope(seller), "since") == 0) {
                    db.save(Settings.sellerScope(seller), "since", Long.toString(System.currentTimeMillis()));
                }
                SharedPreferences.Editor edit = prefs.values.edit().putString("seller", seller)
                        .putInt("interval", every).putBoolean("automatic", auto.isChecked())
                        .putBoolean("engine", engine.isChecked()).putBoolean("hotfix", hotfix.isChecked())
                        .putInt("engineInterval", engineEvery)
                        .putBoolean("compatibility", compatibility.isChecked())
                        .putInt("compatibilityMinutes", value(compatibilityMinutes, 5))
                        .putBoolean("continuous", continuous.isChecked()).putBoolean("showAuthor", author.isChecked())
                        .putInt("historyLimit", keepAll.isChecked() ? 0 : value(history, 1))
                        .putInt("snoozeMinutes", value(snooze, 1)).putInt("testDelay", value(testDelay, 1))
                        .putInt("testLifetime", value(testLifetime, 1));
                for (int i = 0; i < enabled.length; i++) {
                    edit.putBoolean("alert_" + Settings.KINDS[i], enabled[i].isChecked());
                    edit.putInt("repeat_" + Settings.KINDS[i], reminder[i]);
                }
                if (restoreCompatibility != null && restoreCompatibility.isChecked()) {
                    db.save(prefs.sellerScope(), Compatibility.HIDDEN, "");
                }
                edit.apply();
                db.trimHistory(prefs);
                dialog.dismiss();
                WatchWork.schedule(this, prefs);
                WatchWork.checkInApp(this, changed);
                Notices.sync(this);
                selectTab(false);
                if (!Notices.permitted(this)) askNotifications();
            } catch (IllegalArgumentException error) {
                new AlertDialog.Builder(this).setMessage(error.getMessage()).setPositiveButton("OK", null).show();
            }
        }));
        dialog.show();
    }

    private void askNotifications() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 41);
        } else if (!Notices.permitted(this)) {
            startActivity(new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName()));
        }
    }

    private boolean batteryOptimized() {
        return !getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
    }

    private boolean backgroundRestricted() {
        return Build.VERSION.SDK_INT >= 28 && getSystemService(ActivityManager.class).isBackgroundRestricted();
    }

    private boolean backgroundLimited() { return batteryOptimized() || backgroundRestricted(); }

    private Intent appInfo() {
        return new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null));
    }

    private void systemBackgroundSettings(Intent target) {
        openedBackgroundSettings = true;
        try {
            startActivity(target);
        } catch (ActivityNotFoundException unavailable) {
            startActivity(appInfo());
        }
    }

    private void backgroundSetup() {
        LinearLayout form = column();
        form.setPadding(dp(20), dp(8), dp(20), dp(12));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        String battery = backgroundRestricted() ? "Background activity is restricted."
                : batteryOptimized() ? "Battery optimization is active." : "Battery optimization is off.";
        form.addView(label(battery, 16, ACCENT));
        form.addView(label("Allow Fab Watch to run in the background so it can check while the app is closed.", 14, INK));
        if ("xiaomi".equalsIgnoreCase(Build.MANUFACTURER)) {
            form.addView(label("On Xiaomi, set Battery saver to No restrictions in App info. Turn on Background autostart in system settings if available.", 14, MUTED));
        }
        form.addView(button("Open app settings", true, () -> systemBackgroundSettings(appInfo())));
        if (batteryOptimized()) {
            form.addView(button("Battery optimization", false, () -> systemBackgroundSettings(
                    new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))));
        }
        if (!Notices.permitted(this)) {
            form.addView(label("Allow notifications to see new reviews, comments and releases.", 14, MUTED));
            form.addView(button("Allow notifications", false, this::askNotifications));
        }
        new AlertDialog.Builder(this).setTitle("Background checks").setView(scroll)
                .setPositiveButton("Done", null).show();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == 41) Notices.sync(this);
        renderStatus();
    }

    private void testNotification(EditText delayField, EditText lifetimeField) {
        int delay, lifetime;
        try {
            delay = value(delayField, 1);
            lifetime = value(lifetimeField, 1);
        } catch (IllegalArgumentException error) {
            delayField.setError(error.getMessage());
            return;
        }
        String[] labels = {"Review", "Discussion comment", "Engine release"};
        String[] kinds = {"review", "comment", "release"};
        new AlertDialog.Builder(this).setTitle("Schedule a test")
                .setItems(labels, (dialog, picked) -> {
                    String kind = kinds[picked];
                    long now = System.currentTimeMillis();
                    long when = now + TimeUnit.MINUTES.toMillis(delay);
                    long expires = when + TimeUnit.MINUTES.toMillis(lifetime);
                    String title = picked == 2 ? "A new version of Unreal Engine is available (test)"
                            : labels[picked] + " for Demo product (test)";
                    db.batch(Settings.TEST, java.util.Map.of(), List.of(new Event(Settings.TEST,
                            "test:" + UUID.randomUUID(), kind, title,
                            "This local test uses your usual notification settings.",
                            "", now, picked == 0 ? 5 : 0, false, false, when, expires)));
                    Notices.sync(this);
                    if (!Notices.permitted(this)) askNotifications();
                    android.widget.Toast.makeText(this, "Test scheduled for " + date(when),
                            android.widget.Toast.LENGTH_LONG).show();
                    type = 0;
                    typeButton.setText(TYPES[type]);
                    unreadOnly = false;
                    selectTab(false);
                }).setNegativeButton("Cancel", null).show();
    }

    private void open(String url) {
        if (!HttpJson.safeSource(url)) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (android.content.ActivityNotFoundException error) {
            new AlertDialog.Builder(this).setMessage("No browser is available.").setPositiveButton("OK", null).show();
        }
    }

    private EditText minutes(LinearLayout form, String title, int initial) {
        form.addView(label(title, 14, MUTED));
        EditText field = new EditText(this);
        field.setInputType(InputType.TYPE_CLASS_NUMBER);
        field.setText(Integer.toString(initial));
        field.setSingleLine(true);
        form.addView(field);
        return field;
    }

    private int value(EditText field, int min) {
        try {
            int result = Integer.parseInt(field.getText().toString().trim());
            if (result >= min && result <= 10080) return result;
        } catch (NumberFormatException ignored) { }
        throw new IllegalArgumentException("Enter a number from " + min + " to 10080 minutes.");
    }

    private CheckBox checkBox(LinearLayout form, String title, boolean value) {
        CheckBox box = new CheckBox(this);
        box.setText(title);
        box.setTextColor(INK);
        box.setChecked(value);
        box.setButtonTintList(ColorStateList.valueOf(ACCENT));
        form.addView(box);
        return box;
    }

    private void empty(String message) {
        TextView text = label(message, 16, MUTED);
        text.setPadding(dp(12), dp(16), dp(12), dp(16));
        items.addView(text);
    }

    private LinearLayout card() {
        LinearLayout layout = cardSurface();
        LinearLayout.LayoutParams outer = new LinearLayout.LayoutParams(-1, -2);
        outer.bottomMargin = dp(8);
        items.addView(layout, outer);
        return layout;
    }

    private LinearLayout cardSurface() {
        LinearLayout layout = column();
        layout.setBackground(background(PANEL, 16));
        layout.setPadding(dp(14), dp(12), dp(14), dp(8));
        return layout;
    }

    private String date(long at) {
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(at));
    }

    private Button button(String text, boolean primary, Runnable action) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(14);
        button.setTextColor(primary ? 0xff24162f : INK);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(0x40ffffff), background(primary ? ACCENT : PANEL, 12), null));
        button.setMinHeight(dp(44));
        button.setPadding(dp(10), dp(6), dp(10), dp(6));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private GradientDrawable background(int color, int radius) {
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(color);
        surface.setCornerRadius(dp(radius));
        surface.setStroke(dp(1), EDGE);
        return surface;
    }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setPadding(0, dp(2), 0, dp(4));
        return view;
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.HORIZONTAL);
        return view;
    }

    private LinearLayout.LayoutParams weighted() {
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -2, 1);
        size.setMargins(0, dp(3), dp(5), dp(3));
        return size;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}

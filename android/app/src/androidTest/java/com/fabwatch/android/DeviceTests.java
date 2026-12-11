package com.fabwatch.android;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Bundle;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class DeviceTests extends Instrumentation {
    private Bundle arguments;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        arguments = args;
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            Context ctx = getTargetContext().getApplicationContext();
            if ("queue".equals(arguments.getString("scenario"))) {
                String seller = android.net.Uri.decode(arguments.getString("sellerEncoded", ""));
                Settings settings = new Settings(ctx);
                settings.values.edit().putString("seller", seller).putBoolean("automatic", true).commit();
                if ("true".equals(arguments.getString("age"))) {
                    // Put only this debug device's existing checkpoint in the past.
                    try (WatchStore db = new WatchStore(ctx)) {
                        String scope = seller.isEmpty() ? Settings.ENGINE : settings.sellerScope();
                        db.save(scope, "success", Long.toString(
                                System.currentTimeMillis() - TimeUnit.HOURS.toMillis(24)));
                    }
                }
                WatchWork.schedule(ctx, settings);
                WatchWork.queueCatchUp(ctx).getResult().get(8, TimeUnit.SECONDS);
                result.putString("stream", "Queued a real source check with Android's connected-network constraint.\n");
            } else if ("notify".equals(arguments.getString("scenario"))) {
                testNotification(ctx);
                testSystemExpiry(ctx);
                result.putString("stream", "PASS: Android delivered a delayed alert, handled snooze and read, and cleared an expired alert.\n");
            } else if ("compatibility-popup".equals(arguments.getString("scenario"))) {
                seedCompatibilityPopup(ctx);
                result.putString("stream", "PASS: scheduled the emulator compatibility popup.\n");
            } else {
                testStore(ctx);
                testHistory(ctx);
                testPagination();
                testForum();
                testEngine();
                testCompatibility(ctx);
                testScheduling();
                testNetworkDeadline();
                result.putString("stream", "PASS: SQLite, reviews, discussions, engine and reminder/scheduling contracts.\n");
            }
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            result.putString("stream", android.util.Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private static String fixtureCatalog() throws JSONException {
        return new JSONArray().put(new JSONObject().put("id", "older").put("title", "Demo environment"))
                .put(new JSONObject().put("id", "current").put("title", "Demo effects"))
                .put(new JSONObject().put("id", "unknown").put("title", "Demo textures")).toString();
    }

    private static void seedCompatibilityPopup(Context ctx) throws JSONException {
        Settings prefs = new Settings(ctx);
        prefs.values.edit().putString("seller", "Compatibility Fixture").putBoolean("automatic", false).commit();
        String scope = prefs.sellerScope();
        try (WatchStore db = new WatchStore(ctx)) {
            db.save(Settings.ENGINE, "version:release", "5.9.0");
            db.batch(scope, Map.of("catalog", fixtureCatalog(), Compatibility.VERSIONS + "older", "5.8",
                    Compatibility.VERSIONS + "current", "5.9", Compatibility.HIDDEN, "",
                    Compatibility.NOTICE + "5.9", "0", Compatibility.PRESENTED + "5.9", "0"), List.of());
        }
        Notices.sync(ctx);
    }

    private static void testCompatibility(Context ctx) throws Exception {
        String name = "compatibility-" + UUID.randomUUID();
        Settings prefs = new Settings(ctx, name);
        prefs.values.edit().putString("seller", "Fixture").commit();
        String scope = prefs.sellerScope();
        try (WatchStore db = new WatchStore(ctx, name + ".db")) {
            db.save(Settings.ENGINE, "version:release", "5.9.0");
            db.save(Settings.ENGINE, "version:preview", "6.0.0");
            db.batch(scope, Map.of("catalog", fixtureCatalog(), Compatibility.VERSIONS + "older", "5.8",
                    Compatibility.VERSIONS + "current", "5.9"), List.of());
            if (prefs.compatibilityMinutes() != 1440 || !"5.9".equals(Compatibility.release(db))
                    || !List.of("older").equals(Compatibility.missing(db, prefs, "5.9").stream()
                        .map(Compatibility.Product::id).toList())) throw new AssertionError("Wrong compatibility baseline");
            db.save(scope, Compatibility.MUTE + "older", "5.9");
            if (!Compatibility.missing(db, prefs, "5.9").isEmpty()
                    || Compatibility.missing(db, prefs, "6.0").size() != 2)
                throw new AssertionError("Version mute leaked");
            db.save(scope, Compatibility.MUTE + "older", "all");
            if (Compatibility.missing(db, prefs, "6.0").size() != 1) throw new AssertionError("Missing permanent mute");
            db.save(scope, Compatibility.MUTE + "older", "");
            db.save(scope, Compatibility.HIDDEN, "5.9");
            if (!Compatibility.missing(db, prefs, "5.9").isEmpty()
                    || Compatibility.missing(db, prefs, "6.0").size() != 2)
                throw new AssertionError("Whole-release mute leaked");
        } finally {
            ctx.deleteDatabase(name + ".db");
            ctx.deleteSharedPreferences(name);
        }
        JSONObject format = new JSONObject().put("assetFormatType", new JSONObject().put("code", "unreal-engine"))
                .put("versions", new JSONArray().put(new JSONObject().put("engineVersions",
                        new JSONArray(List.of("UE_5.10", "UE_5.8.1", "UE_5.8")))));
        if (!"5.8, 5.10".equals(Compatibility.declaredVersions(format))) throw new AssertionError("Fab format parser");
        String rangeLabel = Compatibility.displayVersions(
                "5.1, 5.2, 5.3, 5.4, 5.5, 5.6, 5.7, 5.8, 5.9, 4.2, 4.3, 4.4, 4.5, 4.6, 4.7");
        if (!"Listed UE versions  4.2 ... 4.7, 5.1 ... 5.9".equals(rangeLabel)
                || !"Listed UE versions  4.27, 5.0, 5.3, 5.9 ... 5.10".equals(
                    Compatibility.displayVersions("5.10, 5.3, 4.27, 5.0, 5.9, 5.3")))
            throw new AssertionError("UE version range labels");
        JSONArray members = new JSONArray(List.of("older", "current", "other"));
        Set<String> catalog = Set.of("older", "current", "other");
        Map<String, String> snapshots = Map.of(Compatibility.VERSIONS + "older", "5.8, 5.10",
                Compatibility.VERSIONS + "current", "5.8, 5.9, 5.10",
                Compatibility.VERSIONS + "other", Compatibility.NOT_UNREAL);
        if (!"5.8, 5.10".equals(Compatibility.bundleVersions(members, catalog, snapshots))
                || !Compatibility.bundleVersions(members, catalog, Map.of()).isEmpty())
            throw new AssertionError("Bundle compatibility");
    }

    private static void testHistory(Context ctx) {
        String file = "history-" + UUID.randomUUID();
        Settings prefs = new Settings(ctx, file);
        prefs.values.edit().putString("seller", "Fixture").commit();
        String scope = prefs.sellerScope();
        long clock = 1000;
        Event oldest = new Event(scope, "first", "review", "Review", "", "", 1, 5, true);
        Event unread = new Event(scope, "unread", "review", "Review", "", "", 2, 5, false);
        Event own = new Event(scope, "own", "comment", "Seller reply", "", "", 200, 0, true, true, 0, 0);
        Event test = new Event(Settings.TEST, "test", "comment", "Scheduled test", "", "", 210, 0,
                false, false, 1100, 1300);
        try (WatchStore db = new WatchStore(ctx, file + ".db")) {
            db.batch(scope, Map.of(), List.of(oldest, unread, own));
            for (int i = 0; i < 51; i++) {
                db.batch(scope, Map.of(), List.of(new Event(scope, "record:" + i, "review",
                        "Historical review", "", "", 10 + i, 4, true)));
            }
            prefs.values.edit().putInt("historyLimit", 0).commit();
            db.trimHistory(prefs);
            require(db.feedState(prefs, false, "", clock).count() == 53, "Keep all removed history");
            prefs.values.edit().putInt("historyLimit", 50).commit();
            db.trimHistory(prefs);
            require(db.feedState(prefs, false, "", clock).count() == 50, "Author was not hidden or retention failed");
            prefs.values.edit().putBoolean("showAuthor", true).commit();
            require(db.feedState(prefs, false, "comment", clock).count() == 1, "Author reply is missing");
            require(db.seen(scope, oldest.key()), "Retention forgot a source ID");
            db.batch(scope, Map.of(), List.of(oldest));
            require(db.feedState(prefs, false, "", clock).count() == 51, "Retired item was reinserted");
            require(db.rows(prefs, false, "review", "oldest", 5, 0, clock).get(0).event().equals(unread),
                    "Old unread item was removed or type sorting failed");
            db.batch(Settings.TEST, Map.of(), List.of(test));
            require(db.feedState(prefs, true, "", 1099).count() == 1, "Scheduled test was unread too early");
            require(db.feedState(prefs, true, "", 1100).count() == 2, "Due test never entered the unread list");
            require(db.expireTests(1299) == 1300, "Test expired early");
            db.expireTests(1300);
            require(!db.seen(Settings.TEST, test.key()), "Test did not expire");
            require(db.feedState(prefs, true, "", 1300).count() == 1, "Expiry changed real unread history");
        } finally {
            ctx.deleteDatabase(file + ".db");
            ctx.deleteSharedPreferences(file);
        }
    }

    private static void require(boolean value, String why) {
        if (!value) throw new AssertionError(why);
    }

    private static void testStore(Context ctx) {
        String file = "fixture-" + UUID.randomUUID() + ".db";
        try {
            Settings prefs = new Settings(ctx);
            Event first = new Event(Settings.TEST, "first", "review", "A review", "Content",
                    "", 1000, 4, false);
            long id;
            try (WatchStore db = new WatchStore(ctx, file)) {
                db.batch(Settings.TEST, Map.of("checkpoint", "a"), List.of(first, first));
                require(db.rows(prefs, true, 0, 0).size() == 1, "A duplicate entered the unread list");
                id = db.rows(prefs, true, 0, 0).get(0).id();
                db.snooze(id, 5000);
                db.notified(id, 4000);
                require(db.row(id).snooze() == 5000, "A late notification overwrote snooze");
                require(Notices.due(db.row(id), 0) == 5000, "A once-only alert could not be snoozed");

                Event rollback = new Event(Settings.TEST, "rollback", "comment", "Post", "",
                        "", 1100, 0, false);
                Event wrong = new Event("wrong-scope", "bad", "comment", "Post", "",
                        "", 1100, 0, false);
                try {
                    db.batch(Settings.TEST, Map.of("checkpoint", "b"), List.of(rollback, wrong));
                    throw new AssertionError("Mixed-scope transaction accepted");
                } catch (IllegalArgumentException expected) {
                    require(!db.seen(Settings.TEST, "rollback"), "Partial transaction persisted an event");
                    require("a".equals(db.meta(Settings.TEST, "checkpoint", "")), "Checkpoint advanced after failure");
                }
            }
            try (WatchStore db = new WatchStore(ctx, file)) {
                require(db.row(id).snooze() == 5000, "Snooze lost after reopen");
                db.read(id);
                require(db.rows(prefs, true, 0, 0).isEmpty(), "Mark as read did not remove unread state");
            }
        } finally {
            ctx.deleteDatabase(file);
        }
    }

    private static final String PRODUCT_ID = "11111111-2222-4333-8444-555555555555";
    private static final Sources.Product PRODUCT = new Sources.Product(PRODUCT_ID, "Demo product", "listings");
    private static final long START = Sources.date("2026-11-01T00:00:00Z");

    private static JSONObject review(String id, String author, String time) throws Exception {
        return new JSONObject().put("uid", id).put("targetId", PRODUCT_ID).put("authorEpicId", author)
                .put("targetOwner", "owner").put("createdAt", time).put("content", "A review").put("rating", 5);
    }

    private static JSONObject page(int offset, int total, JSONObject review) throws Exception {
        return new JSONObject().put("paging", new JSONObject().put("start", offset).put("count", 1).put("total", total))
                .put("elements", new JSONArray().put(review));
    }

    private static void testPagination() throws Exception {
        require("Demo Studio".equals(Sources.sellerFromUrl("https://fab.com/sellers/Demo%20Studio/listings")),
                "Seller URL with a space was not resolved");
        require(!HttpJson.safeSource("https://www.fab.com@invalid.example/data"), "Cross-host URL accepted");
        require(!HttpJson.safeSource("http://www.fab.com/data"), "Cleartext URI accepted");
        require(Sources.text(new JSONObject().put("next", JSONObject.NULL), "next").isEmpty(),
                "A null pagination link was treated as a URL");
        try {
            Sources.sellerFromUrl("https://fab.com/sellers/Bad%2FName");
            throw new AssertionError("Invalid seller name accepted");
        } catch (IllegalArgumentException expected) { }

        Sources good = new Sources(url -> {
            if (url.endsWith("=0")) return page(0, 3, review("old", "buyer", "2026-10-31T12:00:00Z"));
            if (url.endsWith("=1")) return page(1, 3, review("own", "owner", "2026-11-03T12:00:00Z"));
            return page(2, 3, review("new", "buyer", "2026-11-04T12:00:00Z"));
        });
        List<Event> events = good.reviews("fixture", PRODUCT, START);
        require(events.size() == 3 && events.get(0).quiet() && events.get(1).quiet()
                && !events.get(2).quiet(), "Quiet baseline or operator suppression failed");
        require(events.get(2).ratingText().startsWith("5/5"), "Review score is missing");
        Sources bad = new Sources(url -> url.endsWith("=0")
                ? page(0, 2, review("first", "buyer", "2026-11-03T12:00:00Z"))
                : page(1, 3, review("second", "buyer", "2026-11-03T12:00:00Z")));
        try {
            bad.reviews("fixture", PRODUCT, START);
            throw new AssertionError("A changing review total was accepted");
        } catch (JSONException expected) { }
    }

    private static JSONObject posts(JSONArray stream, JSONArray items) throws Exception {
        return new JSONObject().put("id", 10).put("posts_count", stream.length())
                .put("post_stream", new JSONObject().put("stream", stream).put("posts", items));
    }

    private static JSONObject post(int id, int number, int user, String username) throws Exception {
        return new JSONObject().put("id", id).put("post_number", number).put("user_id", user)
                .put("username", username).put("created_at", "2026-11-10T10:00:00Z").put("cooked", "<p>Hello</p>");
    }

    private static void testForum() throws Exception {
        JSONArray stream = new JSONArray().put(1).put(2).put(3);
        Sources good = new Sources(url -> url.contains("/posts.json")
                ? posts(stream, new JSONArray().put(post(3, 3, 9, "Visitor")))
                : posts(stream, new JSONArray().put(post(1, 1, 8, "Owner")).put(post(2, 2, 8, "Owner"))));
        Sources.ForumBatch result = good.discussion("fixture", PRODUCT, 10, new JSONObject(), START);
        require(result.events().size() == 2 && result.events().stream().filter(Event::quiet).count() == 1,
                "The initial post or author's reply was misclassified");
        require(good.discussion("fixture", PRODUCT, 10, result.checkpoint(), START).events().isEmpty(),
                "Discussion checkpoint did not deduplicate the second poll");
        Sources bad = new Sources(url -> posts(stream, new JSONArray().put(post(1, 1, 8, "Owner"))));
        try {
            bad.discussion("fixture", PRODUCT, 10, new JSONObject(), START);
            throw new AssertionError("Missing discourse posts were accepted");
        } catch (JSONException expected) { }
    }

    private static void testEngine() {
        require("release".equals(EngineSource.classify("Unreal Engine 5.9 Released").kind()),
                "Release was not parsed");
        require("hotfix".equals(EngineSource.classify("5.9.1 Hotfix Released").kind()),
                "Hotfix was not parsed");
        require(EngineSource.classify("Unreal Engine 5.10 Preview 2").version()
                .compareTo(EngineSource.classify("Unreal Engine 5.9 Preview 5").version()) > 0,
                "Engine versions are compared as strings");
    }

    private static void testScheduling() {
        require(WatchWork.due(0, 60, 1000), "First scan is not due");
        require(!WatchWork.due(1000, 60, 1001), "Fresh scan ran again");
        require(WatchWork.due(1000, 60, 3_601_000), "Missed scan is not due");
        long now = TimeUnit.MINUTES.toMillis(120);
        long tenMinutesAgo = now - TimeUnit.MINUTES.toMillis(10);
        require(!WatchWork.sellerDue(WatchWork.PERIODIC, tenMinutesAgo, 0, 60, now),
                "Periodic scan ignored the saved interval");
        require(WatchWork.sellerDue(WatchWork.OPEN, tenMinutesAgo, 0, 60, now),
                "Opening the app waited for the periodic interval");
        require(!WatchWork.sellerDue(WatchWork.OPEN, tenMinutesAgo, now - 20_000, 60, now),
                "Opening the app retried a scan from less than a minute ago");
        require(WatchWork.sellerDue(WatchWork.PERIODIC, 1000, now - 20_000, 60, now),
                "A failed attempt advanced the periodic success checkpoint");
        require(WatchWork.sellerDue(WatchWork.MANUAL, now, now, 60, now),
                "Check now did not force a new check");
    }

    private static void testNetworkDeadline() throws Exception {
        require(HttpJson.remainingTimeout(10_000, 30_000) == 9000,
                "An ordinary request exceeded the socket timeout");
        require(HttpJson.remainingTimeout(29_950, 30_000) == 50,
                "A late request received more time than the entire check had left");
        try {
            HttpJson.remainingTimeout(30_000, 30_000);
            throw new AssertionError("The check kept requesting sources after its deadline");
        } catch (HttpJson.CheckTimeout expected) {
            require(expected.getMessage().contains("timed out"), "The UI did not get a timeout explanation");
        }
    }

    private static void testNotification(Context ctx) throws Exception {
        require(Notices.permitted(ctx), "Android notifications are not enabled on the test device");
        long id;
        String key = "fixture:" + UUID.randomUUID();
        long available = System.currentTimeMillis() + 2500;
        long expires = available + TimeUnit.MINUTES.toMillis(1);
        try (WatchStore db = new WatchStore(ctx)) {
            long time = System.currentTimeMillis();
            db.batch(Settings.TEST, Map.of(), List.of(new Event(Settings.TEST, key, "review",
                    "Fab Watch test notification", "This is a local test.", "", time, 5, false, false, available, expires)));
            id = db.rows(new Settings(ctx), false, 0, 0).stream()
                    .filter(row -> key.equals(row.event().key())).findFirst().orElseThrow().id();
        }
        try {
            Notices.sync(ctx);
            var manager = ctx.getSystemService(NotificationManager.class);
            for (var item : manager.getActiveNotifications()) {
                require(item.getId() != id, "Scheduled notification appeared too early");
            }
            android.app.Notification card = null;
            for (int tick = 0; tick < 100 && card == null; tick++) {
                for (var item : manager.getActiveNotifications()) {
                    if ("activity".equals(item.getTag()) && item.getId() == id) card = item.getNotification();
                }
                if (card == null) Thread.sleep(100);
            }
            require(card != null, "System notification was not posted");
            card.actions[1].actionIntent.send();
            waitForAction(ctx, id, false);
            card.actions[0].actionIntent.send();
            waitForAction(ctx, id, true);
        } finally {
            Notices.action(ctx, id, true, 0);
            try (WatchStore db = new WatchStore(ctx)) {
                db.getWritableDatabase().delete("events", "scope=? AND event_key=?", new String[]{Settings.TEST, key});
            }
        }
    }

    private static void waitForAction(Context ctx, long id, boolean read) throws Exception {
        try (WatchStore db = new WatchStore(ctx)) {
            for (int tick = 0; tick < 30; tick++) {
                WatchStore.Row row = db.row(id);
                if (read ? row.read() : row.snooze() > System.currentTimeMillis() && !row.read()) return;
                Thread.sleep(100);
            }
        }
        throw new AssertionError(read ? "Read action did not persist" : "Snooze did not persist");
    }

    private static void testSystemExpiry(Context ctx) throws Exception {
        var manager = ctx.getSystemService(NotificationManager.class);
        String key = "expiry-fixture:" + UUID.randomUUID();
        long now = System.currentTimeMillis();
        long expires = now + 5000;
        try (WatchStore db = new WatchStore(ctx)) {
            db.batch(Settings.TEST, Map.of(), List.of(new Event(Settings.TEST, key, "comment", "Expiring test",
                    "This test will disappear automatically.", "", now, 0, false, false, now, expires)));
            long id = db.rows(new Settings(ctx), true, "comment", "newest", 1, 0, now).get(0).id();
            try {
                Notices.sync(ctx);
                require(hasNotification(manager, id), "Expiring notification did not appear");
                for (int tick = 0; tick < 100 && (hasNotification(manager, id) || db.row(id) != null); tick++) {
                    Thread.sleep(100);
                }
                require(!hasNotification(manager, id), "Expired alert stayed in Android notifications");
                require(db.row(id) == null, "Expired unread test stayed in SQLite");
            } finally {
                manager.cancel("activity", (int) id);
                db.getWritableDatabase().delete("events", "scope=? AND event_key=?", new String[]{Settings.TEST, key});
            }
        }
    }

    private static boolean hasNotification(NotificationManager manager, long id) {
        for (var item : manager.getActiveNotifications()) {
            if ("activity".equals(item.getTag()) && item.getId() == id) return true;
        }
        return false;
    }
}

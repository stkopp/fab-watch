package com.fabwatch.android;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import org.json.JSONException;

final class WatchStore extends SQLiteOpenHelper {
    record Row(long id, Event event, boolean read, long snooze, long notified) {}

    WatchStore(Context context) { this(context, "watch.db"); }

    WatchStore(Context context, String name) {
        super(context, name, null, 2);
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE meta(scope TEXT NOT NULL, name TEXT NOT NULL, value TEXT NOT NULL,"
                + " PRIMARY KEY(scope,name))");
        db.execSQL("CREATE TABLE events(_id INTEGER PRIMARY KEY AUTOINCREMENT, scope TEXT NOT NULL,"
                + " event_key TEXT NOT NULL, kind TEXT NOT NULL, title TEXT NOT NULL, details TEXT NOT NULL,"
                + " url TEXT NOT NULL, created INTEGER NOT NULL, rating INTEGER NOT NULL, quiet INTEGER NOT NULL,"
                + " read INTEGER NOT NULL, snooze INTEGER NOT NULL DEFAULT 0, notified INTEGER NOT NULL DEFAULT 0,"
                + " own INTEGER NOT NULL DEFAULT 0, available INTEGER NOT NULL DEFAULT 0,"
                + " expires INTEGER NOT NULL DEFAULT 0, UNIQUE(scope,event_key))");
        db.execSQL("CREATE INDEX activity_date ON events(created DESC)");
        db.execSQL("CREATE INDEX event_pending ON events(read, quiet, created DESC)");
        historySchema(db);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion != 1 || newVersion != 2) throw new IllegalStateException("No migration for database " + oldVersion);
        for (String field : new String[]{"own", "available", "expires"}) {
            db.execSQL("ALTER TABLE events ADD COLUMN " + field + " INTEGER NOT NULL DEFAULT 0");
        }
        historySchema(db);
        db.delete("events", "scope=?", new String[]{Settings.TEST});
        try (Cursor rows = db.query("meta", new String[]{"scope", "name", "value"},
                "name GLOB 'forum:*'", null, null, null, null)) {
            while (rows.moveToNext()) {
                try {
                    String author = new JSONObject(rows.getString(2)).optString("ownerName");
                    if (!author.isEmpty()) {
                        String key = "post:" + rows.getString(1).substring("forum:".length()) + ":*";
                        db.execSQL("UPDATE events SET own=1 WHERE scope=? AND event_key GLOB ? AND quiet=1 "
                                        + "AND (details=? COLLATE NOCASE OR substr(details,1,length(?)+1)=? COLLATE NOCASE)",
                                new Object[]{rows.getString(0), key, author, author, author + "\n"});
                    }
                } catch (JSONException ignored) {
                    // A malformed checkpoint cannot identify the seller safely.
                }
            }
        }
    }

    private void historySchema(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE retired(scope TEXT NOT NULL,event_key TEXT NOT NULL, PRIMARY KEY(scope,event_key))");
        db.execSQL("CREATE INDEX activity_scope ON events(scope,created DESC,_id DESC)");
        db.execSQL("CREATE INDEX test_expiry ON events(expires) WHERE expires>0");
        db.execSQL("CREATE TABLE activity_revision(value INTEGER NOT NULL)");
        db.execSQL("INSERT INTO activity_revision VALUES(0)");
        for (String action : new String[]{"insert", "update", "delete"}) {
            db.execSQL("CREATE TRIGGER activity_" + action + " AFTER " + action + " ON events "
                    + "BEGIN UPDATE activity_revision SET value=value+1; END");
        }
    }

    String meta(String scope, String name, String fallback) {
        try (Cursor rows = getReadableDatabase().query("meta", new String[]{"value"},
                "scope=? AND name=?", new String[]{scope, name}, null, null, null)) {
            return rows.moveToFirst() ? rows.getString(0) : fallback;
        }
    }

    long time(String scope, String name) { return Long.parseLong(meta(scope, name, "0")); }

    Map<String, String> compatibility(String scope) {
        Map<String, String> result = new LinkedHashMap<>();
        try (Cursor rows = getReadableDatabase().query("meta", new String[]{"name", "value"},
                "scope=? AND (name LIKE ? OR name LIKE ? OR name=?)",
                new String[]{scope, Compatibility.VERSIONS + "%", Compatibility.MUTE + "%", Compatibility.HIDDEN},
                null, null, "name")) {
            while (rows.moveToNext()) result.put(rows.getString(0), rows.getString(1));
        }
        return result;
    }

    void batch(String scope, Map<String, String> checkpoint, Collection<Event> events) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (Event event : events) {
                if (!scope.equals(event.scope())) throw new IllegalArgumentException("Wrong event scope");
                if (seen(scope, event.key())) continue;
                ContentValues row = new ContentValues();
                row.put("scope", scope);
                row.put("event_key", event.key());
                row.put("kind", event.kind());
                row.put("title", event.title());
                row.put("details", event.details());
                row.put("url", event.url());
                row.put("created", event.created());
                row.put("rating", event.rating());
                row.put("quiet", event.quiet());
                row.put("read", event.quiet());
                row.put("own", event.own());
                row.put("available", event.available());
                row.put("expires", event.expires());
                db.insertWithOnConflict("events", null, row, SQLiteDatabase.CONFLICT_IGNORE);
            }
            for (Map.Entry<String, String> entry : checkpoint.entrySet()) {
                ContentValues row = new ContentValues();
                row.put("scope", scope);
                row.put("name", entry.getKey());
                row.put("value", entry.getValue());
                db.insertWithOnConflict("meta", null, row, SQLiteDatabase.CONFLICT_REPLACE);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    void save(String scope, String name, String value) { batch(scope, Map.of(name, value), List.of()); }

    boolean seen(String scope, String key) {
        try (Cursor rows = getReadableDatabase().rawQuery(
                "SELECT 1 FROM events WHERE scope=? AND event_key=? UNION ALL "
                        + "SELECT 1 FROM retired WHERE scope=? AND event_key=? LIMIT 1", new String[]{scope, key, scope, key})) {
            return rows.moveToFirst();
        }
    }

    List<Row> rows(Settings settings, boolean unreadOnly, int limit, int offset) {
        return rows(settings, unreadOnly, "", "newest", limit, offset, System.currentTimeMillis());
    }

    List<Row> rows(Settings settings, boolean unreadOnly, String kind, String sort, int limit, int offset, long now) {
        List<Row> result = new ArrayList<>();
        String order = switch (sort) {
            case "oldest" -> "created ASC, _id ASC";
            case "type" -> "kind ASC, created DESC, _id DESC";
            default -> "created DESC, _id DESC";
        };
        String window = limit > 0 ? limit + " OFFSET " + offset : null;
        try (Cursor cursor = getReadableDatabase().query("events", null, filter(settings, unreadOnly),
                args(settings, kind, now), null, null, order, window)) {
            while (cursor.moveToNext()) result.add(row(cursor));
        }
        return result;
    }

    record FeedState(int count, long revision, long transition) {}

    FeedState feedState(Settings prefs, boolean unread, String kind, long now) {
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor rows = db.rawQuery("SELECT count(*), COALESCE(MIN(CASE WHEN available>"
                + now + " THEN available END),0),(SELECT value FROM activity_revision) "
                + "FROM events WHERE " + filter(prefs, unread), args(prefs, kind, now))) {
            rows.moveToFirst();
            return new FeedState(rows.getInt(0), rows.getLong(2), rows.getLong(1));
        }
    }

    private String filter(Settings prefs, boolean unread) {
        return "scope IN (?,?,?) AND (?='' OR kind=?) AND (expires=0 OR expires>?)"
                + (prefs.hotfix() ? "" : " AND kind<>'hotfix'")
                + (prefs.showAuthor() ? "" : " AND own=0")
                + (unread ? " AND read=0 AND quiet=0 AND available<=?" : " AND ? >= 0");
    }

    private String[] args(Settings prefs, String kind, long now) {
        return new String[]{prefs.seller().isEmpty() ? "" : prefs.sellerScope(),
                prefs.engine() ? Settings.ENGINE : "", Settings.TEST, kind, kind,
                Long.toString(now), Long.toString(now)};
    }

    Cursor pending(Settings prefs, long now) {
        return getReadableDatabase().query("events", new String[]{"_id", "kind", "available", "snooze", "notified"},
                filter(prefs, false) + " AND read=0 AND quiet=0", args(prefs, "", now),
                null, null, "created ASC,_id ASC");
    }

    long expireTests(long now) {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("events", "expires>0 AND expires<=?", new String[]{Long.toString(now)});
        try (Cursor rows = db.rawQuery("SELECT min(expires) FROM events WHERE expires>0", null)) {
            rows.moveToFirst();
            return rows.isNull(0) ? Long.MAX_VALUE : rows.getLong(0);
        }
    }

    void trimHistory(Settings prefs) {
        int limit = prefs.historyLimit();
        if (limit <= 0) return;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (String scope : new String[]{prefs.seller().isEmpty() ? "" : prefs.sellerScope(), Settings.ENGINE}) {
                if (scope.isEmpty()) continue;
                String[] args = {scope, Integer.toString(limit)};
                String older = " FROM events WHERE scope=? AND read=1 ORDER BY created DESC,_id DESC LIMIT -1 OFFSET ?";
                db.execSQL("INSERT OR IGNORE INTO retired SELECT scope,event_key" + older, args);
                db.execSQL("DELETE FROM events WHERE _id IN (SELECT _id" + older + ")", args);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    Row row(long id) {
        try (Cursor cursor = getReadableDatabase().query("events", null, "_id=?",
                new String[]{Long.toString(id)}, null, null, null)) {
            return cursor.moveToFirst() ? row(cursor) : null;
        }
    }

    Row row(Cursor c) {
        return new Row(c.getLong(c.getColumnIndexOrThrow("_id")),
                new Event(text(c,"scope"), text(c,"event_key"), text(c,"kind"), text(c,"title"),
                        text(c,"details"), text(c,"url"), c.getLong(c.getColumnIndexOrThrow("created")),
                        c.getInt(c.getColumnIndexOrThrow("rating")), c.getInt(c.getColumnIndexOrThrow("quiet")) != 0,
                        c.getInt(c.getColumnIndexOrThrow("own")) != 0, c.getLong(c.getColumnIndexOrThrow("available")),
                        c.getLong(c.getColumnIndexOrThrow("expires"))),
                c.getInt(c.getColumnIndexOrThrow("read")) != 0, c.getLong(c.getColumnIndexOrThrow("snooze")),
                c.getLong(c.getColumnIndexOrThrow("notified")));
    }

    private String text(Cursor c, String name) { return c.getString(c.getColumnIndexOrThrow(name)); }

    void read(long id) { update(id, "read", 1); }
    void snooze(long id, long until) { update(id, "snooze", until); }
    void notified(long id, long at) {
        ContentValues values = new ContentValues();
        values.put("notified", at);
        values.put("snooze", 0);
        getWritableDatabase().update("events", values, "_id=? AND read=0 AND snooze<=?",
                new String[]{Long.toString(id), Long.toString(at)});
    }

    private void update(long id, String field, long value) {
        ContentValues values = new ContentValues();
        values.put(field, value);
        getWritableDatabase().update("events", values, "_id=? AND read=0", new String[]{Long.toString(id)});
    }
}

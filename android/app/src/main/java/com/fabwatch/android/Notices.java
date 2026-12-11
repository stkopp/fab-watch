package com.fabwatch.android;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.service.notification.StatusBarNotification;

import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;

final class Notices {
    private static final String REMINDERS = "reminder-deadline";
    private static final String TAG = "activity";
    private static final String GROUP = "fabwatch.activity";
    private static final int SUMMARY = 0;
    private static final int MAX_CARDS = 20;
    private static final String COMPATIBILITY = "ue-compatibility";

    static boolean permitted(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        return (Build.VERSION.SDK_INT < 33
                || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
                && manager.areNotificationsEnabled();
    }

    static String channel(String kind) { return "updates-" + kind; }

    static void channels(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        for (String kind : Settings.KINDS) {
            Event sample = new Event("", "", kind, "", "", "", 0, 0, true);
            manager.createNotificationChannel(new NotificationChannel(channel(kind),
                    sample.caption(), NotificationManager.IMPORTANCE_HIGH));
        }
        manager.createNotificationChannel(new NotificationChannel("summary",
                "Activity summary", NotificationManager.IMPORTANCE_LOW));
        manager.createNotificationChannel(new NotificationChannel(COMPATIBILITY,
                "Unreal Engine compatibility", NotificationManager.IMPORTANCE_HIGH));
    }

    static long due(WatchStore.Row row, int repeat) {
        return due(row.event().available(), row.snooze(), row.notified(), repeat);
    }

    private static long due(long available, long snooze, long notified, int repeat) {
        if (snooze != 0) return Math.max(available, snooze);
        if (notified == 0) return available;
        return repeat == 0 ? Long.MAX_VALUE : notified + TimeUnit.MINUTES.toMillis(repeat);
    }

    static synchronized void sync(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        channels(context);
        WorkManager work = WorkManager.getInstance(context);
        boolean permitted = permitted(context);
        Settings prefs = new Settings(context);
        long now = System.currentTimeMillis();
        long next;
        Set<Integer> existing = new HashSet<>();
        Set<Integer> eligible = new HashSet<>();
        for (StatusBarNotification notification : manager.getActiveNotifications()) {
            if (TAG.equals(notification.getTag()) && notification.getId() != SUMMARY) {
                existing.add(notification.getId());
            }
        }
        try (WatchStore db = new WatchStore(context); Cursor rows = db.pending(prefs, now)) {
            next = Math.min(db.expireTests(now), syncCompatibility(context, manager, prefs, db, now, permitted));
            int shown = 0;
            while (permitted && rows.moveToNext()) {
                long eventId = rows.getLong(0);
                String kind = rows.getString(1);
                if (!prefs.alert(kind)) continue;
                NotificationChannel channel = manager.getNotificationChannel(channel(kind));
                if (channel.getImportance() == NotificationManager.IMPORTANCE_NONE) continue;
                int id = (int) eventId;
                long available = rows.getLong(2), snooze = rows.getLong(3), notified = rows.getLong(4);
                if (available <= now && snooze <= now && existing.contains(id)) eligible.add(id);
                int repeat = prefs.repeat(kind);
                long due = due(available, snooze, notified, repeat);
                if (due <= now && shown < MAX_CARDS) {
                    WatchStore.Row row = db.row(eventId);
                    if (row == null || row.read() || row.snooze() > now) continue;
                    manager.notify(TAG, id, card(context, row, prefs, now));
                    db.notified(eventId, now);
                    eligible.add(id);
                    existing.add(id);
                    shown++;
                    due = repeat == 0 ? Long.MAX_VALUE : now + TimeUnit.MINUTES.toMillis(repeat);
                } else if (due <= now) {
                    due = now + TimeUnit.MINUTES.toMillis(1);
                }
                next = Math.min(next, due);
            }
        }
        for (int id : existing) if (!eligible.contains(id)) manager.cancel(TAG, id);
        existing.retainAll(eligible);
        if (existing.size() > 1) {
            manager.notify(TAG, SUMMARY, new Notification.Builder(context, "summary")
                    .setSmallIcon(R.drawable.ic_notification).setContentTitle("Fab Watch activity")
                    .setContentText(existing.size() + " updates").setGroup(GROUP).setGroupSummary(true)
                    .setContentIntent(activity(context, 0)).setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                    .build());
        } else {
            manager.cancel(TAG, SUMMARY);
        }
        if (next == Long.MAX_VALUE) {
            work.cancelUniqueWork(REMINDERS);
        } else {
            OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(ReminderWorker.class)
                    .setInitialDelay(Math.max(1000, next - now), TimeUnit.MILLISECONDS).build();
            work.enqueueUniqueWork(REMINDERS, ExistingWorkPolicy.REPLACE, request);
        }
    }

    private static long syncCompatibility(Context context, NotificationManager manager, Settings prefs,
                                          WatchStore db, long now, boolean permitted) {
        String version = Compatibility.release(db);
        int count = Compatibility.missing(db, prefs, version).size();
        if (count == 0) {
            manager.cancel(COMPATIBILITY, 0);
            return Long.MAX_VALUE;
        }
        String scope = prefs.sellerScope();
        String key = Compatibility.NOTICE + version;
        long last = db.time(scope, key);
        long interval = TimeUnit.MINUTES.toMillis(prefs.compatibilityMinutes());
        if (last != 0 && now < last + interval) return last + interval;
        if (permitted && !MainActivity.foreground
                && manager.getNotificationChannel(COMPATIBILITY).getImportance() != NotificationManager.IMPORTANCE_NONE) {
            Intent intent = new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(COMPATIBILITY, version);
            PendingIntent open = PendingIntent.getActivity(context, 20, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            String detail = count == 1 ? "1 product has no listed support" : count + " products have no listed support";
            manager.notify(COMPATIBILITY, 0, new Notification.Builder(context, COMPATIBILITY)
                    .setSmallIcon(R.drawable.ic_notification).setContentTitle("Unreal Engine " + version + " compatibility")
                    .setContentText(detail).setContentIntent(open).setAutoCancel(true).build());
        }
        db.save(scope, key, Long.toString(now));
        return now + interval;
    }

    static String compatibilityIntent(Intent intent) {
        String version = intent.getStringExtra(COMPATIBILITY);
        intent.removeExtra(COMPATIBILITY);
        return version;
    }

    static void dismissCompatibility(Context context) {
        context.getSystemService(NotificationManager.class).cancel(COMPATIBILITY, 0);
    }

    static synchronized void action(Context context, long id, boolean read, int minutes) {
        try (WatchStore db = new WatchStore(context)) {
            long now = System.currentTimeMillis();
            WatchStore.Row row = db.row(id);
            if (row != null && !row.event().scheduled(now) && new Settings(context).included(row.event())) {
                if (read) {
                    db.read(id);
                    db.trimHistory(new Settings(context));
                } else {
                    db.snooze(id, now + TimeUnit.MINUTES.toMillis(minutes));
                }
            }
        }
        context.getSystemService(NotificationManager.class).cancel(TAG, (int) id);
        sync(context);
    }

    private static Notification card(Context context, WatchStore.Row row, Settings settings, long now) {
        Event event = row.event();
        String text = Sources.join(event.ratingText(), event.details());
        Notification.Builder card = new Notification.Builder(context, channel(event.kind()))
                .setSmallIcon(R.drawable.ic_notification).setColor(0xffcda8ff)
                .setContentTitle(event.caption() + " · " + event.title())
                .setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(activity(context, row.id()))
                .setGroup(GROUP).setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                .addAction(new Notification.Action.Builder(null, "Mark as read",
                        receiver(context, row.id(), "read")).build())
                .addAction(new Notification.Action.Builder(null, "Snooze " + settings.snoozeMinutes() + " min",
                        receiver(context, row.id(), "snooze")).build());
        if (event.expires() > now) card.setTimeoutAfter(event.expires() - now);
        if (HttpJson.safeSource(event.url())) {
            card.addAction(new Notification.Action.Builder(null, "Open source",
                    PendingIntent.getActivity(context, 0, new Intent(Intent.ACTION_VIEW, Uri.parse(event.url())),
                            PendingIntent.FLAG_IMMUTABLE)).build());
        }
        return card.build();
    }

    private static PendingIntent receiver(Context context, long id, String action) {
        Intent intent = new Intent(context, NotificationActions.class)
                .setData(Uri.parse("fabwatch://notification/" + id + "/" + action))
                .setAction("com.fabwatch.android." + action).putExtra("event", id);
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent activity(Context context, long id) {
        Intent intent = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .setData(Uri.parse("fabwatch://activity/" + id)).putExtra("event", id);
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE);
    }
}

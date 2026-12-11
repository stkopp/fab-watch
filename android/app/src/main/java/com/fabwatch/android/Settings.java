package com.fabwatch.android;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Locale;

final class Settings {
    static final String ENGINE = "engine";
    static final String TEST = "local-test";
    static final String[] KINDS = {"review", "comment", "rating", "release", "preview", "hotfix"};
    final SharedPreferences values;

    Settings(Context context) {
        this(context, "watch");
    }

    Settings(Context context, String name) {
        values = context.getSharedPreferences(name, Context.MODE_PRIVATE);
    }

    String seller() { return values.getString("seller", ""); }
    String sellerScope() { return sellerScope(seller()); }
    static String sellerScope(String seller) { return "seller:" + seller.toLowerCase(Locale.ROOT); }
    int interval() { return values.getInt("interval", 60); }
    int engineInterval() { return values.getInt("engineInterval", 720); }
    boolean automatic() { return values.getBoolean("automatic", true); }
    boolean engine() { return values.getBoolean("engine", true); }
    boolean hotfix() { return values.getBoolean("hotfix", false); }
    boolean compatibility() { return values.getBoolean("compatibility", true); }
    int compatibilityMinutes() { return values.getInt("compatibilityMinutes", 1440); }
    boolean showAuthor() { return values.getBoolean("showAuthor", false); }
    boolean continuous() { return values.getBoolean("continuous", true); }
    int historyLimit() { return values.getInt("historyLimit", 50); }
    int snoozeMinutes() { return values.getInt("snoozeMinutes", 30); }
    int testDelay() { return values.getInt("testDelay", 5); }
    int testLifetime() { return values.getInt("testLifetime", 60); }

    boolean alert(String kind) { return values.getBoolean("alert_" + kind, true); }
    int repeat(String kind) {
        int defaults = switch (kind) {
            case "review" -> 10;
            case "comment" -> 30;
            case "rating" -> 0;
            default -> 720;
        };
        return values.getInt("repeat_" + kind, defaults);
    }

    boolean included(Event event) {
        long now = System.currentTimeMillis();
        if (event.expires() != 0 && event.expires() <= now) return false;
        if (event.own() && !showAuthor()) return false;
        if (TEST.equals(event.scope())) return true;
        if (ENGINE.equals(event.scope())) return engine() && (!"hotfix".equals(event.kind()) || hotfix());
        return !seller().isEmpty() && sellerScope().equals(event.scope());
    }
}

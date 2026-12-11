package com.fabwatch.android;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class NotificationActions extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        long id = intent.getLongExtra("event", -1);
        String action = intent.getAction();
        if (id <= 0) return;
        if ("com.fabwatch.android.read".equals(action)) Notices.action(context, id, true, 0);
        if ("com.fabwatch.android.snooze".equals(action)) {
            Notices.action(context, id, false, new Settings(context).snoozeMinutes());
        }
    }
}

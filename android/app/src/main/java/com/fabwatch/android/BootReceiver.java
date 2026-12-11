package com.fabwatch.android;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) return;
        Context app = context.getApplicationContext();
        PendingResult result = goAsync();
        java.util.concurrent.ExecutorService executor = Executors.newSingleThreadExecutor();
        executor.execute(() -> {
            try {
                Settings prefs = new Settings(app);
                WatchWork.schedule(app, prefs);
                if (prefs.automatic()) WatchWork.queueCatchUp(app).getResult().get(6, TimeUnit.SECONDS);
                Notices.sync(app);
            } catch (Exception error) {
                android.util.Log.w("FabWatch", "Boot catch-up could not be queued", error);
            } finally {
                result.finish();
            }
        });
        executor.shutdown();
    }
}

package com.fabwatch.android;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

public final class ReminderWorker extends Worker {
    public ReminderWorker(@NonNull Context ctx, @NonNull WorkerParameters params) { super(ctx, params); }

    @NonNull @Override public Result doWork() {
        Notices.sync(getApplicationContext());
        return Result.success();
    }
}

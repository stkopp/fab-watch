package com.fabwatch.android;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.Operation;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import androidx.work.Data;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

public final class WatchWork extends Worker {
    static final String PERIODIC = "periodic-source-check";
    static final String CATCH_UP = "boot-source-check";
    static final String MANUAL = "manual-source-check";
    static final String OPEN = "open-source-check";
    private static final long CHECK_LIMIT_MS = TimeUnit.MINUTES.toMillis(2);
    private static final Constraints ONLINE = new Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED).build();
    private static final ReentrantLock CHECK_LOCK = new ReentrantLock();
    private static final AtomicBoolean SCHEDULE_REPAIRED = new AtomicBoolean();
    private static final AtomicBoolean FOREGROUND_PENDING = new AtomicBoolean();
    private static final ExecutorService FOREGROUND = Executors.newSingleThreadExecutor();
    private static volatile long activeSince;

    public WatchWork(@NonNull Context context, @NonNull WorkerParameters params) { super(context, params); }

    static void schedule(Context context, Settings prefs) {
        schedule(context, prefs, SCHEDULE_REPAIRED.compareAndSet(false, true));
    }

    static void repairSchedule(Context context, Settings prefs) {
        SCHEDULE_REPAIRED.set(true);
        schedule(context, prefs, true);
    }

    private static void schedule(Context context, Settings prefs, boolean rearm) {
        WorkManager work = WorkManager.getInstance(context);
        if (rearm) {
            for (String name : new String[]{"source-checks", "source-catch-up", "manual-check", MANUAL, OPEN, CATCH_UP}) {
                work.cancelUniqueWork(name);
            }
        }
        if (prefs.automatic()) {
            PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(WatchWork.class, 15, TimeUnit.MINUTES)
                    .setConstraints(ONLINE).addTag(PERIODIC).build();
            // Some device cleaners remove the OS job while leaving its WorkManager row enqueued.
            work.enqueueUniquePeriodicWork(PERIODIC,
                    rearm ? ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE : ExistingPeriodicWorkPolicy.KEEP, request);
        } else {
            work.cancelUniqueWork(PERIODIC);
            work.cancelUniqueWork(CATCH_UP);
            work.cancelUniqueWork(OPEN);
        }
    }

    static Operation queueCatchUp(Context context) {
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(WatchWork.class)
                .setConstraints(ONLINE).addTag(CATCH_UP)
                .setInputData(new Data.Builder().putString("trigger", CATCH_UP).build()).build();
        return WorkManager.getInstance(context).enqueueUniqueWork(CATCH_UP, ExistingWorkPolicy.KEEP, request);
    }

    static void checkInApp(Context context, boolean manual) {
        Context app = context.getApplicationContext();
        Settings prefs = new Settings(app);
        if ((!manual && !prefs.automatic()) || (prefs.seller().isEmpty() && !prefs.engine())) return;
        if (!online(app)) {
            if (prefs.automatic()) queueCatchUp(app);
            return;
        }
        if (!FOREGROUND_PENDING.compareAndSet(false, true)) return;
        FOREGROUND.execute(() -> {
            try {
                if (!CHECK_LOCK.tryLock(CHECK_LIMIT_MS, TimeUnit.MILLISECONDS)) return;
                try {
                    collect(app, manual ? MANUAL : OPEN, () -> false);
                } finally {
                    CHECK_LOCK.unlock();
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException failure) {
                Log.e("FabWatch", "Foreground check failed", failure);
            } finally {
                FOREGROUND_PENDING.set(false);
            }
        });
    }

    static boolean checking() {
        long started = activeSince;
        return started != 0 && SystemClock.elapsedRealtime() - started < CHECK_LIMIT_MS;
    }

    static boolean online(Context context) {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        NetworkCapabilities cap = manager.getNetworkCapabilities(manager.getActiveNetwork());
        return cap != null && cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    static boolean due(long last, int minutes, long now) {
        return last <= 0 || last > now || now - last >= TimeUnit.MINUTES.toMillis(minutes);
    }

    static boolean sellerDue(String trigger, long success, long attempt, int interval, long now) {
        if (MANUAL.equals(trigger)) return true;
        if (OPEN.equals(trigger)) return due(Math.max(success, attempt), 1, now);
        return due(success, interval, now);
    }

    @NonNull @Override public Result doWork() {
        if (!CHECK_LOCK.tryLock()) return Result.success();
        try {
            collect(getApplicationContext(), getInputData().getString("trigger"), this::isStopped);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            CHECK_LOCK.unlock();
        }
        // A connection failure leaves the source due for the next periodic check.
        // Finishing this attempt prevents WorkManager from stretching the polling cadence.
        return Result.success();
    }

    private static void collect(Context context, String trigger, java.util.function.BooleanSupplier stopped)
            throws InterruptedException {
        Settings prefs = new Settings(context);
        boolean manual = MANUAL.equals(trigger);
        if (stopped.getAsBoolean() || (!manual && !prefs.automatic()) || !online(context)) return;
        activeSince = SystemClock.elapsedRealtime();
        try (WatchStore db = new WatchStore(context)) {
            long now = System.currentTimeMillis();
            String seller = prefs.seller(), scope = prefs.sellerScope();
            HttpJson fetch = new HttpJson(db, stopped, activeSince + CHECK_LIMIT_MS);
            if (!seller.isEmpty() && sellerDue(trigger, db.time(scope, "success"), db.time(scope, "attempt"),
                    prefs.interval(), now)) {
                db.save(scope, "attempt", Long.toString(now));
                try {
                    SellerCheck.check(db, new Sources(fetch), seller, now, prefs.compatibility());
                } catch (HttpJson.CheckTimeout timeout) {
                    db.save(scope, "error", timeout.getMessage());
                } catch (InterruptedException interrupted) {
                    throw interrupted;
                } catch (Exception error) {
                    db.save(scope, "error", SellerCheck.describe(error));
                }
            }
            if (fetch.hasTime() && prefs.engine()
                    && (manual || due(db.time(Settings.ENGINE, "success"), prefs.engineInterval(), now))) {
                long started = System.currentTimeMillis();
                db.save(Settings.ENGINE, "attempt", Long.toString(started));
                try {
                    EngineSource.check(db, fetch, prefs.hotfix(), started);
                } catch (HttpJson.CheckTimeout timeout) {
                    db.save(Settings.ENGINE, "error", timeout.getMessage());
                } catch (InterruptedException interrupted) {
                    throw interrupted;
                } catch (Exception error) {
                    db.save(Settings.ENGINE, "error", SellerCheck.describe(error));
                }
            }
            if (stopped.getAsBoolean()) return;
            db.trimHistory(prefs);
            Notices.sync(context);
        } finally {
            activeSince = 0;
        }
    }
}

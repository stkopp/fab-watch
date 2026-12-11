package com.fabwatch.android;

import android.net.Uri;
import android.os.SystemClock;
import androidx.annotation.Nullable;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

final class HttpJson implements Sources.Fetch {
    private static final Set<String> HOSTS = Set.of("www.fab.com", "forums.unrealengine.com");
    private final BooleanSupplier stopped;
    private final WatchStore store;
    private final long deadline;
    private final Map<String, IOException> unavailable = new HashMap<>();

    HttpJson(WatchStore store, BooleanSupplier stopped, long deadline) {
        this.store = store;
        this.stopped = stopped;
        this.deadline = deadline;
    }

    static boolean safeSource(String url) {
        try {
            URI uri = URI.create(url);
            return "https".equals(uri.getScheme()) && uri.getHost() != null
                    && HOSTS.contains(uri.getHost()) && uri.getRawUserInfo() == null
                    && (uri.getPort() == -1 || uri.getPort() == 443);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    static String segment(String raw) { return Uri.encode(raw); }

    static final class Failure extends IOException {
        final int status;
        Failure(int status) { super("Source returned HTTP " + status); this.status = status; }
    }

    static final class CheckTimeout extends InterruptedException {
        CheckTimeout() { super("Check timed out. The next check will retry."); }
    }

    boolean hasTime() { return SystemClock.elapsedRealtime() < deadline; }

    static int remainingTimeout(long now, long deadline) throws CheckTimeout {
        long remaining = deadline - now;
        if (remaining <= 0) throw new CheckTimeout();
        return (int)Math.min(9000, remaining);
    }

    private int checkTime() throws InterruptedException {
        if (stopped.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Check cancelled");
        }
        return remainingTimeout(SystemClock.elapsedRealtime(), deadline);
    }

    @Override public JSONObject get(String value) throws Exception {
        for (int redirect = 0; redirect < 5; redirect++) {
            int timeout = checkTime();
            if (!safeSource(value)) throw new IOException("Unexpected source address");
            URL url = URI.create(value).toURL();
            String host = url.getHost();
            if (store.time("network", host) > System.currentTimeMillis()) throw new Failure(429);
            if (unavailable.containsKey(host)) throw unavailable.get(host);
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            try {
                connection.setConnectTimeout(timeout);
                connection.setReadTimeout(timeout);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("Accept", "application/json");
                connection.setRequestProperty("User-Agent", "Mozilla/5.0");
                connection.setRequestProperty("Referer", Sources.FAB + "/");
                int status = connection.getResponseCode();
                checkTime();
                if (status >= 300 && status < 400) {
                    String next = connection.getHeaderField("Location");
                    if (next == null) throw new Failure(status);
                    value = URI.create(value).resolve(next).toString();
                    continue;
                }
                if (status == 429) {
                    long until = System.currentTimeMillis() + delay(connection.getHeaderField("Retry-After"));
                    store.save("network", host, Long.toString(until));
                }
                if (status < 200 || status >= 300) throw new Failure(status);
                try (InputStream input = connection.getInputStream()) {
                    ByteArrayOutputStream body = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    int size;
                    while ((size = input.read(buffer)) != -1) {
                        checkTime();
                        if (body.size() + size > 8 * 1024 * 1024) throw new IOException("Response too large");
                        body.write(buffer, 0, size);
                    }
                    return new JSONObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
                }
            } catch (IOException error) {
                checkTime();
                if (!(error instanceof Failure)) unavailable.put(host, error);
                throw error;
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("Too many redirects");
    }

    private static long delay(@Nullable String header) {
        if (header == null) return 3_600_000L;
        try {
            return Math.max(60, Math.min(86400, Long.parseLong(header))) * 1000;
        } catch (NumberFormatException ignored) {
            try {
                long until = ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant().toEpochMilli();
                return Math.max(60000, Math.min(86400000, until - System.currentTimeMillis()));
            } catch (RuntimeException invalid) {
                return 3_600_000L;
            }
        }
    }
}

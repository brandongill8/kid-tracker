package com.brandon.kidtracker.sender;

import android.content.Context;
import android.os.PowerManager;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Keeps one connection open to this phone's private ntfy topic. Home Assistant posts a
 * "check in" ping there when a parent sends a command; the phone then checks in right away
 * and picks up the command from Home Assistant. The ping itself carries no command.
 *
 * Phones silently drop idle connections when they sleep, so ntfy's ~45 s keepalives are
 * watched: if none has arrived for 90 s the connection is treated as dead and reopened.
 */
final class PushListener implements Runnable {
    /** For diagnostics reported to Home Assistant. */
    static volatile boolean connected;
    static volatile long lastHeardAt;   // elapsedRealtime of last line from ntfy

    private final Context ctx;
    private final Object wake = new Object();
    private volatile boolean stop;
    private volatile HttpURLConnection conn;

    PushListener(Context c) { ctx = c.getApplicationContext(); }

    void shutdown() {
        stop = true;
        dropConnection();
        synchronized (wake) { wake.notifyAll(); }
    }

    /** Reconnect now if the connection looks dead (screen on, network changed...). */
    void kick(boolean force) {
        boolean stale = !connected || SystemClock.elapsedRealtime() - lastHeardAt > 90_000;
        if (force || stale) dropConnection();
        synchronized (wake) { wake.notifyAll(); }   // skip any backoff wait
    }

    static boolean healthy() {
        return connected && SystemClock.elapsedRealtime() - lastHeardAt < 90_000;
    }

    private void dropConnection() {
        HttpURLConnection c = conn;
        if (c != null) c.disconnect();
    }

    @Override public void run() {
        long backoff = 2_000;
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        while (!stop) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(new Prefs(ctx).pushUrl() + "/json").openConnection();
                conn = c;
                c.setConnectTimeout(15_000);
                c.setReadTimeout(90_000);   // no keepalive for 90 s = dead connection
                c.setRequestProperty("User-Agent", "KidTracker/1.4");
                BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
                connected = true;
                lastHeardAt = SystemClock.elapsedRealtime();
                backoff = 2_000;
                // Catch up on anything queued while we were disconnected.
                Sender.send(ctx, null, true);
                String line;
                while (!stop && (line = r.readLine()) != null) {
                    lastHeardAt = SystemClock.elapsedRealtime();
                    if (line.isEmpty()) continue;
                    JSONObject ev = new JSONObject(line);
                    if (!"message".equals(ev.optString("event"))) continue;
                    PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kidtracker:push");
                    wl.acquire(30_000);
                    try { Sender.send(ctx, null, true); } finally { if (wl.isHeld()) wl.release(); }
                }
                r.close();
            } catch (Exception e) {
                // Network change, timeout, airplane mode... wait and reconnect.
            }
            connected = false;
            if (stop) break;
            synchronized (wake) {
                try { wake.wait(backoff); } catch (InterruptedException ie) { break; }
            }
            backoff = Math.min(backoff * 2, 30_000);
        }
        connected = false;
    }
}

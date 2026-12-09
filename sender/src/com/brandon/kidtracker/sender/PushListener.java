package com.brandon.kidtracker.sender;

import android.content.Context;
import android.os.PowerManager;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Keeps one connection open to this phone's private ntfy topic. Home Assistant posts a
 * "check in" ping there when a parent sends a command; the phone then checks in right away
 * and picks up the command from Home Assistant. The ping itself carries no command.
 */
final class PushListener implements Runnable {
    private final Context ctx;
    private volatile boolean stop;
    private volatile HttpURLConnection conn;

    PushListener(Context c) { ctx = c.getApplicationContext(); }

    void shutdown() {
        stop = true;
        HttpURLConnection c = conn;
        if (c != null) c.disconnect();
    }

    @Override public void run() {
        long backoff = 5_000;
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        while (!stop) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(new Prefs(ctx).pushUrl() + "/json").openConnection();
                conn = c;
                c.setConnectTimeout(20_000);
                c.setReadTimeout(120_000);   // ntfy sends a keepalive every ~45 s
                c.setRequestProperty("User-Agent", "KidTracker/1.2");
                BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
                backoff = 5_000;
                String line;
                while (!stop && (line = r.readLine()) != null) {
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
            if (stop) break;
            try { Thread.sleep(backoff); } catch (InterruptedException ie) { break; }
            backoff = Math.min(backoff * 2, 60_000);
        }
    }
}

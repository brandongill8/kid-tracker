package com.brandon.kidtracker.sender;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.location.Location;
import android.os.BatteryManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.DateFormat;
import java.util.Date;

/** Builds the JSON payload and POSTs it to the Home Assistant webhook. Call off the main thread. */
final class Sender {
    private Sender() {}

    static int batteryLevel(Context c) {
        Intent b = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b == null) return -1;
        int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        return level < 0 ? -1 : Math.round(level * 100f / scale);
    }

    static boolean charging(Context c) {
        Intent b = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b == null) return false;
        int st = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        return st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
    }

    static boolean send(Context c, Location loc) { return send(c, loc, false); }

    /**
     * Returns true if Home Assistant accepted the update. poll=true is a light check-in
     * (no location) used to pick up remote commands quickly.
     */
    static boolean send(Context c, Location loc, boolean poll) {
        return send(c, loc, poll, true, null, null, 15000);
    }

    /**
     * Report something the parent should hear about right away (wrong PIN, phone shutting down...).
     * Runs on its own thread; blocking=true waits (used when the phone is about to power off).
     */
    static void event(Context c, final String type, final String detail, boolean blocking) {
        final Context ctx = c.getApplicationContext();
        if (blocking) {
            send(ctx, TrackerService.bestLastKnown(ctx), true, false, type, detail, 4000);
            return;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                send(ctx, TrackerService.bestLastKnown(ctx), true, false, type, detail, 15000);
            }
        }).start();
    }

    private static boolean send(Context c, Location loc, boolean poll, boolean allowFollowUp,
                                String event, String detail, int timeoutMs) {
        Prefs p = new Prefs(c);
        String url = p.url();
        if (url.isEmpty()) {
            p.setStatus("No webhook URL set");
            return false;
        }
        HttpURLConnection conn = null;
        try {
            JSONObject j = new JSONObject();
            j.put("id", p.deviceId());
            j.put("name", p.name().isEmpty() ? "Kid" : p.name());
            int batt = batteryLevel(c);
            if (batt >= 0) j.put("batt", batt);
            j.put("charging", charging(c));
            if (poll) j.put("action", "poll");
            if (event != null) {
                j.put("event", event);
                if (detail != null) j.put("detail", detail);
            }
            j.put("ringer", Commands.ringerName(c));
            j.put("vol", Commands.ringVolumePercent(c));
            j.put("lock_ok", Commands.canLock(c));
            j.put("sound_ok", Commands.canSetSound(c));
            j.put("locked", p.locked());
            j.put("overlay_ok", LockOverlay.canShow(c));
            j.put("install_ok", Updater.canInstall(c));
            j.put("app_version", Updater.installedVersion(c));
            j.put("app_version_name", Updater.installedVersionName(c));
            j.put("push", p.pushUrl());
            JSONObject diag = new JSONObject();
            diag.put("service", TrackerService.alive);
            diag.put("push", PushListener.healthy());
            diag.put("battery_exempt", ((android.os.PowerManager) c.getSystemService(Context.POWER_SERVICE))
                    .isIgnoringBatteryOptimizations(c.getPackageName()));
            diag.put("status", p.lastStatus());
            diag.put("error", p.serviceError());
            j.put("diag", diag);
            if (loc != null) {
                j.put("lat", loc.getLatitude());
                j.put("lon", loc.getLongitude());
                if (loc.hasAccuracy()) j.put("acc", loc.getAccuracy());
                if (loc.hasSpeed()) j.put("speed", loc.getSpeed());
                if (loc.hasAltitude()) j.put("alt", loc.getAltitude());
                j.put("ts", loc.getTime());
            }
            byte[] body = j.toString().getBytes("UTF-8");

            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setFixedLengthStreamingMode(body.length);
            OutputStream os = conn.getOutputStream();
            os.write(body);
            os.close();
            int code = conn.getResponseCode();
            String time = DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date());
            if (code >= 200 && code < 300) {
                JSONArray cmds = null;
                try {
                    BufferedReader r = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line);
                    r.close();
                    cmds = new JSONObject(sb.toString()).optJSONArray("commands");
                } catch (Exception ignored) { }
                conn.disconnect();
                conn = null;
                if (Commands.apply(c, cmds) && allowFollowUp) {
                    // Tell Home Assistant the new ringer/volume right away.
                    try { Thread.sleep(800); } catch (InterruptedException ignored) { }
                    send(c, null, true, false, null, null, 15000);
                }
                if (poll) return true;
                p.setStatus("Last sent " + time + (loc == null ? " (battery only)" : "") + ", battery " + batt + "%");
                return true;
            }
            p.setStatus("Home Assistant said " + code + " at " + time + ". Check the URL.");
            return false;
        } catch (Exception e) {
            p.setStatus("Couldn't reach Home Assistant: " + e.getClass().getSimpleName());
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}

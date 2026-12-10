package com.brandon.kidtracker.sender;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.location.LocationRequest;
import android.os.Build;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Foreground service: listens for location + battery changes and forwards them to Home Assistant. */
public class TrackerService extends Service implements LocationListener {
    static final String CHANNEL = "tracking";
    static final int NOTIF_ID = 1;

    // Tuning: how "live" the tracking is.
    static final long LOC_INTERVAL_MS = 60_000;      // ask for a fix about once a minute
    static final long LOC_FASTEST_MS = 30_000;       // never faster than every 30 s
    static final float LOC_MIN_DISTANCE_M = 15f;     // ignore jitter under 15 m
    static final long MIN_SEND_GAP_MS = 25_000;      // rate limit uploads
    static final long HEARTBEAT_MS = 5 * 60_000;     // check in every 5 min even when still
    static final long POLL_MS = 60_000;              // quick check for remote commands

    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private LocationManager lm;
    private Location lastLoc;
    private long lastSendAt;
    private int lastSentBatt = -100;
    private boolean lastSentCharging;
    private boolean running;
    /** True while the service is set up and running (reported to Home Assistant). */
    static volatile boolean alive;
    private static TrackerService instance;
    /** Live mode: fast location updates until this elapsedRealtime (0 = off). */
    private long liveUntil;
    private final Runnable liveEnd = new Runnable() {
        @Override public void run() { liveUntil = 0; startLocation(); }
    };
    private long lastScreenPoll;
    private android.net.ConnectivityManager.NetworkCallback netCb;

    // Screen turned on / phone unlocked: check in right away so a parent's unlock lands at once.
    private final BroadcastReceiver screenRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (push != null) push.kick(false);
            long now = SystemClock.elapsedRealtime();
            if (now - lastScreenPoll > 5_000) { lastScreenPoll = now; poll(); }
        }
    };
    private PushListener push;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable poller = new Runnable() {
        @Override public void run() {
            LockOverlay.sync(TrackerService.this);
            // While locked, check in every 15 s so an unlock never waits long.
            long every = new Prefs(TrackerService.this).locked() ? 15_000 : POLL_MS;
            if (SystemClock.elapsedRealtime() - lastSendAt >= every - 2_000) poll();
            if (push != null) push.kick(false);
            handler.postDelayed(this, every);
        }
    };

    // Tell the parent when the phone is about to power off or restart.
    private final BroadcastReceiver shutdownRx = new BroadcastReceiver() {
        @Override public void onReceive(final Context c, Intent i) {
            final PendingResult pr = goAsync();
            new Thread(new Runnable() {
                @Override public void run() {
                    try { Sender.event(c, "phone_shutdown", null, true); } finally { pr.finish(); }
                }
            }).start();
        }
    };

    // Airplane mode cuts tracking; report it going on, and how long it was on once it's off.
    private long airplaneOnAt;
    private final BroadcastReceiver airplaneRx = new BroadcastReceiver() {
        @Override public void onReceive(final Context c, Intent i) {
            boolean on = i.getBooleanExtra("state", false);
            if (on) {
                airplaneOnAt = SystemClock.elapsedRealtime();
                Sender.event(c, "airplane_on", null, false);
            } else {
                final long mins = airplaneOnAt == 0 ? -1 : (SystemClock.elapsedRealtime() - airplaneOnAt) / 60_000;
                airplaneOnAt = 0;
                handler.postDelayed(new Runnable() {   // give Wi-Fi/data time to reconnect
                    @Override public void run() {
                        Sender.event(c, "airplane_off", mins >= 0 ? "was on " + mins + " min" : null, false);
                    }
                }, 20_000);
            }
        }
    };

    // When the ringer changes (by hand or by a command), let Home Assistant know.
    private final BroadcastReceiver ringerRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { poll(); }
    };

    private final BroadcastReceiver batteryRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            int b = Sender.batteryLevel(c);
            boolean ch = Sender.charging(c);
            if (Math.abs(b - lastSentBatt) >= 5 || ch != lastSentCharging) push(true);
        }
    };

    static void start(Context c) {
        Intent i = new Intent(c, TrackerService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    /** Check in with Home Assistant right now (e.g. after an on-phone PIN unlock). */
    static void pokeNow(Context c) {
        final Context ctx = c.getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() { Sender.send(ctx, null, true); }
        }).start();
    }

    static void stop(Context c) {
        c.stopService(new Intent(c, TrackerService.class));
        cancelHeartbeat(c);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    /**
     * Register a listener for broadcasts sent by the system. Android 13+ requires saying the
     * receiver is exported when any action isn't a core system broadcast (e.g. Samsung's
     * QUICKBOOT_POWEROFF); a failure here must never take the service down.
     */
    private void reg(BroadcastReceiver rx, IntentFilter f) {
        try {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(rx, f, Context.RECEIVER_EXPORTED);
            else registerReceiver(rx, f);
        } catch (Exception e) {
            new Prefs(this).setStatus("Listener failed: " + e.getClass().getSimpleName());
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Location sharing", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        Prefs p = new Prefs(this);
        if (!p.enabled()) { stopSelf(); return START_NOT_STICKY; }
        try {
            startForegroundTyped();
        } catch (Exception e) {
            // Missing location permission, or Android refused a background start.
            p.setStatus("Couldn't start: " + e.getClass().getSimpleName() + ". Open the app.");
            p.setServiceError(String.valueOf(e.getMessage()));
            stopSelf();
            return START_NOT_STICKY;
        }
        LockOverlay.sync(this);
        if (!running) {   // heartbeat re-sends start(); only set up once
            running = true;
            try { setUp(); } catch (Throwable t) {
                // Never crash-loop: a crash would also clear the parent lock screen.
                new Prefs(this).setStatus("Setup problem: " + t.getClass().getSimpleName());
            }
        }
        return START_STICKY;
    }

    private void setUp() {
        {
            startLocation();
            reg(batteryRx, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            reg(ringerRx, new IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION));
            IntentFilter off = new IntentFilter(Intent.ACTION_SHUTDOWN);
            off.addAction("android.intent.action.QUICKBOOT_POWEROFF");
            off.addAction(Intent.ACTION_REBOOT);
            reg(shutdownRx, off);
            reg(airplaneRx, new IntentFilter(Intent.ACTION_AIRPLANE_MODE_CHANGED));
            handler.postDelayed(poller, POLL_MS);
            push = new PushListener(this);
            Thread t = new Thread(push, "push");
            t.setDaemon(true);
            t.start();
            IntentFilter scr = new IntentFilter(Intent.ACTION_SCREEN_ON);
            scr.addAction(Intent.ACTION_USER_PRESENT);
            reg(screenRx, scr);
            try {
                android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
                netCb = new android.net.ConnectivityManager.NetworkCallback() {
                    @Override public void onAvailable(android.net.Network n) {
                        if (push != null) push.kick(true);   // new network: old socket is dead
                    }
                };
                cm.registerDefaultNetworkCallback(netCb);
            } catch (Exception ignored) { }
            alive = true;
            scheduleHeartbeat(this);
            push(true);
        }
    }

    /**
     * Android 14+ only lets a location-type service start while the app is on screen. When the
     * service is restarted in the background (after an update, reboot or heartbeat), fall back
     * to a "special use" foreground service; background location still works with
     * "Allow all the time".
     */
    private void startForegroundTyped() {
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT < 34) { startForeground(NOTIF_ID, n); return; }
        try {
            startForeground(NOTIF_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                    | android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } catch (SecurityException e) {
            new Prefs(this).setServiceError("location type refused, using special use: " + e.getMessage());
            startForeground(NOTIF_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        }
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("Sharing location with family")
                .setContentText("Location and battery go to Home Assistant")
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    @SuppressWarnings("MissingPermission")
    private void startLocation() {
        try {
            lm.removeUpdates(this);
            boolean live = isLive();
            long interval = live ? 3_000 : LOC_INTERVAL_MS;
            float minDist = live ? 0f : LOC_MIN_DISTANCE_M;
            if (Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER)) {
                LocationRequest req = new LocationRequest.Builder(interval)
                        .setMinUpdateIntervalMillis(live ? 2_000 : LOC_FASTEST_MS)
                        .setMinUpdateDistanceMeters(minDist)
                        .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                        .build();
                lm.requestLocationUpdates(LocationManager.FUSED_PROVIDER, req, getMainExecutor(), this);
            } else {
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER))
                    lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, interval, minDist, this, Looper.getMainLooper());
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
                    lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, interval, minDist, this, Looper.getMainLooper());
            }
            lastLoc = bestLastKnown(this);
        } catch (SecurityException e) {
            new Prefs(this).setStatus("Location permission missing. Open the app.");
        }
    }

    private boolean isLive() { return liveUntil > SystemClock.elapsedRealtime(); }

    /** Parent pressed LIVE: fast updates for `seconds` (0 stops). Safe from any thread. */
    static void setLive(final int seconds) {
        final TrackerService s = instance;
        if (s == null) return;
        s.handler.post(new Runnable() {
            @Override public void run() {
                s.handler.removeCallbacks(s.liveEnd);
                int secs = Math.max(0, Math.min(seconds, 15 * 60));
                s.liveUntil = secs == 0 ? 0 : SystemClock.elapsedRealtime() + secs * 1000L;
                s.startLocation();
                if (secs > 0) { s.handler.postDelayed(s.liveEnd, secs * 1000L); s.locate(); }
            }
        });
    }

    /** Parent pressed refresh: get a fresh fix now and send it. */
    static void locateNow(Context c) {
        TrackerService s = instance;
        if (s == null) { Sender.send(c, bestLastKnown(c), false); return; }
        s.handler.post(new Runnable() { @Override public void run() { s.locate(); } });
    }

    @SuppressWarnings("MissingPermission")
    private void locate() {
        if (Build.VERSION.SDK_INT < 30) { push(true); return; }
        String prov = Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER)
                ? LocationManager.FUSED_PROVIDER : LocationManager.GPS_PROVIDER;
        final android.os.CancellationSignal cancel = new android.os.CancellationSignal();
        handler.postDelayed(new Runnable() { @Override public void run() { cancel.cancel(); } }, 20_000);
        try {
            lm.getCurrentLocation(prov, cancel, getMainExecutor(), new java.util.function.Consumer<Location>() {
                @Override public void accept(Location loc) {
                    if (loc != null) lastLoc = loc;
                    push(true);
                }
            });
        } catch (Exception e) {
            push(true);
        }
    }

    @SuppressWarnings("MissingPermission")
    static Location bestLastKnown(Context c) {
        LocationManager lm = (LocationManager) c.getSystemService(LOCATION_SERVICE);
        Location best = null;
        try {
            for (String prov : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(prov);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
        } catch (SecurityException ignored) { }
        return best;
    }

    @Override public void onLocationChanged(Location loc) {
        // Prefer a fresh, reasonably accurate fix; drop a worse one that arrives right after a good one.
        if (lastLoc != null && loc.getTime() - lastLoc.getTime() < 10_000
                && loc.getAccuracy() > lastLoc.getAccuracy() * 2) return;
        lastLoc = loc;
        push(false);
    }

    @Override public void onStatusChanged(String p, int s, Bundle b) { }
    @Override public void onProviderEnabled(String p) { }
    @Override public void onProviderDisabled(String p) { }

    /** Upload current state. force=true skips the rate limit (battery changes, startup). */
    private void push(boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastSendAt < (isLive() ? 2_500 : MIN_SEND_GAP_MS)) return;
        lastSendAt = now;
        final Location loc = lastLoc;
        final Context ctx = getApplicationContext();
        net.execute(new Runnable() {
            @Override public void run() {
                if (Sender.send(ctx, loc)) {
                    lastSentBatt = Sender.batteryLevel(ctx);
                    lastSentCharging = Sender.charging(ctx);
                }
            }
        });
    }

    private void poll() {
        lastSendAt = SystemClock.elapsedRealtime();
        final Context ctx = getApplicationContext();
        net.execute(new Runnable() {
            @Override public void run() { Sender.send(ctx, null, true); }
        });
    }

    // ---- 5-minute heartbeat via AlarmManager (keeps working in Doze) ----

    static PendingIntent heartbeatIntent(Context c) {
        return PendingIntent.getBroadcast(c, 1, new Intent(c, HeartbeatReceiver.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void scheduleHeartbeat(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(ALARM_SERVICE);
        am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + HEARTBEAT_MS, heartbeatIntent(c));
    }

    static void cancelHeartbeat(Context c) {
        ((AlarmManager) c.getSystemService(ALARM_SERVICE)).cancel(heartbeatIntent(c));
    }

    @Override public void onDestroy() {
        try { lm.removeUpdates(this); } catch (Exception ignored) { }
        try { unregisterReceiver(batteryRx); } catch (Exception ignored) { }
        try { unregisterReceiver(ringerRx); } catch (Exception ignored) { }
        try { unregisterReceiver(shutdownRx); } catch (Exception ignored) { }
        try { unregisterReceiver(airplaneRx); } catch (Exception ignored) { }
        handler.removeCallbacks(poller);
        if (push != null) push.shutdown();
        alive = false;
        instance = null;
        handler.removeCallbacks(liveEnd);
        try { unregisterReceiver(screenRx); } catch (Exception ignored) { }
        try {
            if (netCb != null)
                ((android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).unregisterNetworkCallback(netCb);
        } catch (Exception ignored) { }
        net.shutdown();
        super.onDestroy();
    }
}

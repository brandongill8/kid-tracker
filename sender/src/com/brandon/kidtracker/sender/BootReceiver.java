package com.brandon.kidtracker.sender;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restarts tracking after the phone reboots or the app is updated. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent intent) {
        if (!new Prefs(c).enabled()) return;
        String a = intent.getAction();
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
            ((android.app.NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(2);
            Updater.apkFile(c).delete();
        }
        if (Intent.ACTION_BOOT_COMPLETED.equals(a)) {
            // Wait for the network to come up, then tell the parent the phone restarted.
            final Context ctx = c.getApplicationContext();
            final PendingResult pr = goAsync();
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        for (int i = 0; i < 8; i++) {
                            try { Thread.sleep(5_000); } catch (InterruptedException ignored) { }
                            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
                            if (cm.getActiveNetwork() != null) break;
                        }
                        Sender.event(ctx, "phone_restarted", null, true);
                    } finally { pr.finish(); }
                }
            }).start();
        }
        try {
            TrackerService.start(c);
        } catch (Exception e) {
            new Prefs(c).setStatus("Couldn't restart after reboot. Open the app.");
            new Prefs(c).setServiceError("boot start: " + e);
        }
        TrackerService.scheduleHeartbeat(c);
    }
}

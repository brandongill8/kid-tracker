package com.brandon.kidtracker.sender;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Fires every ~5 minutes: sends the latest location/battery even if the phone hasn't moved. */
public class HeartbeatReceiver extends BroadcastReceiver {
    @Override public void onReceive(final Context c, Intent intent) {
        final Prefs p = new Prefs(c);
        if (!p.enabled()) return;
        TrackerService.scheduleHeartbeat(c);
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    Sender.send(c, TrackerService.bestLastKnown(c));
                    // If Android killed the service, try to bring it back.
                    if (!TrackerService.alive) {
                        try { TrackerService.start(c); }
                        catch (Exception e) { p.setServiceError("heartbeat start: " + e); }
                    }
                } finally {
                    pr.finish();
                }
            }
        }).start();
    }
}

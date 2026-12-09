package com.brandon.kidtracker.sender;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restarts tracking after the phone reboots or the app is updated. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent intent) {
        if (!new Prefs(c).enabled()) return;
        try {
            TrackerService.start(c);
        } catch (Exception e) {
            new Prefs(c).setStatus("Couldn't restart after reboot. Open the app.");
        }
        TrackerService.scheduleHeartbeat(c);
    }
}

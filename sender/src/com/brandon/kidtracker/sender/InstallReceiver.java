package com.brandon.kidtracker.sender;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

/** Result of a self-update. If Android insists on a tap, show a notification for it. */
public class InstallReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        Prefs p = new Prefs(c);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm == null) return;
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { c.startActivity(confirm); } catch (Exception ignored) { }
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel("update", "App updates", NotificationManager.IMPORTANCE_HIGH));
            PendingIntent pi = PendingIntent.getActivity(c, 8, confirm,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            nm.notify(2, new Notification.Builder(c, "update")
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("Kid Tracker update ready")
                    .setContentText("Tap to install")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build());
            p.setStatus("Update needs a tap to install.");
        } else if (status != PackageInstaller.STATUS_SUCCESS) {
            String msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            // This phone won't let the app update itself silently: use the installer screen
            // now and from now on.
            p.setSelfUpdateBlocked(true);
            p.setStatus("Silent update not allowed (" + msg + ")");
            Updater.promptInstall(c);
        }
    }
}

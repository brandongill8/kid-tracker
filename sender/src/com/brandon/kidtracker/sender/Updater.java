package com.brandon.kidtracker.sender;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.os.Build;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/**
 * Remote self-update: downloads a new APK from Home Assistant, checks its SHA-256, and installs
 * it. Android only accepts it if it's signed with the same key as the installed app.
 */
final class Updater {
    private Updater() {}

    static long installedVersion(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception e) { return 0; }
    }

    static String installedVersionName(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; }
        catch (Exception e) { return "?"; }
    }

    static boolean canInstall(Context c) {
        return c.getPackageManager().canRequestPackageInstalls();
    }

    static java.io.File apkFile(Context c) { return new java.io.File(c.getCacheDir(), "update.apk"); }

    /** Runs on a background thread. */
    static void run(Context c, JSONObject cmd) {
        Prefs p = new Prefs(c);
        String url = cmd.optString("url");
        String sha = cmd.optString("sha256").toLowerCase();
        long version = cmd.optLong("version", 0);
        if (url.isEmpty() || version <= installedVersion(c)) return;
        if (!canInstall(c)) { p.setStatus("Update waiting: allow \"Install unknown apps\" for Kid Tracker."); return; }
        java.io.File f = apkFile(c);
        HttpURLConnection conn = null;
        try {
            // 1. Download and check the checksum.
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(60000);
            if (conn.getResponseCode() != 200) { p.setStatus("Update download failed (" + conn.getResponseCode() + ")"); return; }
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            InputStream in = conn.getInputStream();
            OutputStream out = new java.io.FileOutputStream(f);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); md.update(buf, 0, n); }
            out.close();
            in.close();
            StringBuilder hex = new StringBuilder();
            for (byte b : md.digest()) hex.append(String.format("%02x", b));
            if (!sha.isEmpty() && !hex.toString().equals(sha)) {
                f.delete();
                p.setStatus("Update rejected: file didn't match its checksum.");
                return;
            }
        } catch (Exception e) {
            p.setStatus("Update download failed: " + e.getClass().getSimpleName());
            return;
        } finally {
            if (conn != null) conn.disconnect();
        }

        // 2. Install. Some phones block an app from updating itself silently; then use
        //    Android's own installer screen, which needs one tap on "Install".
        if (p.selfUpdateBlocked()) { promptInstall(c); return; }
        PackageInstaller.Session session = null;
        try {
            PackageInstaller pi = c.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(c.getPackageName());
            if (Build.VERSION.SDK_INT >= 31)
                params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
            session = pi.openSession(pi.createSession(params));
            InputStream in = new java.io.FileInputStream(f);
            OutputStream out = session.openWrite("app.apk", 0, f.length());
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            session.fsync(out);
            out.close();
            in.close();
            Intent done = new Intent(c, InstallReceiver.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            session.commit(PendingIntent.getBroadcast(c, 7, done, flags).getIntentSender());
            session = null;
            p.setStatus("Installing update " + cmd.optString("version_name", "") + "…");
        } catch (Exception e) {
            if (session != null) session.abandon();
            promptInstall(c);
        }
    }

    /** Open Android's installer on the downloaded APK (and leave a notification for it). */
    static void promptInstall(Context c) {
        java.io.File f = apkFile(c);
        if (!f.exists()) return;
        android.net.Uri uri = android.net.Uri.parse("content://" + ApkProvider.AUTHORITY + "/update.apk");
        Intent view = new Intent(Intent.ACTION_VIEW);
        view.setDataAndType(uri, "application/vnd.android.package-archive");
        view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try { c.startActivity(view); } catch (Exception ignored) { }
        android.app.NotificationManager nm = (android.app.NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new android.app.NotificationChannel("update", "App updates",
                android.app.NotificationManager.IMPORTANCE_HIGH));
        PendingIntent pi = PendingIntent.getActivity(c, 9, view,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        nm.notify(2, new android.app.Notification.Builder(c, "update")
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Kid Tracker update ready")
                .setContentText("Tap to install")
                .setContentIntent(pi)
                .setOngoing(true)
                .build());
        new Prefs(c).setStatus("Update downloaded: tap Install to finish.");
    }
}

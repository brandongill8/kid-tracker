package com.brandon.kidtracker.sender;

import android.app.NotificationManager;
import android.app.admin.DevicePolicyManager;
import android.content.Context;
import android.media.AudioManager;

import org.json.JSONArray;
import org.json.JSONObject;

/** Applies remote commands sent back by Home Assistant: lock, ringer mode, ring volume. */
final class Commands {
    private Commands() {}

    static boolean canLock(Context c) {
        DevicePolicyManager dpm = (DevicePolicyManager) c.getSystemService(Context.DEVICE_POLICY_SERVICE);
        return dpm.isAdminActive(AdminReceiver.component(c));
    }

    static boolean canSetSound(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm.isNotificationPolicyAccessGranted();
    }

    static String ringerName(Context c) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        switch (am.getRingerMode()) {
            case AudioManager.RINGER_MODE_SILENT: return "silent";
            case AudioManager.RINGER_MODE_VIBRATE: return "vibrate";
            default: return "normal";
        }
    }

    static int ringVolumePercent(Context c) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        int max = am.getStreamMaxVolume(AudioManager.STREAM_RING);
        return max <= 0 ? 0 : Math.round(am.getStreamVolume(AudioManager.STREAM_RING) * 100f / max);
    }

    /** Returns true if anything was applied (so the caller can report the new state). */
    static boolean apply(Context c, JSONArray cmds) {
        if (cmds == null || cmds.length() == 0) return false;
        boolean did = false;
        for (int i = 0; i < cmds.length(); i++) {
            JSONObject cmd = cmds.optJSONObject(i);
            if (cmd == null) continue;
            try {
                String type = cmd.optString("cmd");
                if ("lock".equals(type)) {
                    // Full lock: cover the screen until a parent unlocks, then turn the screen off.
                    new Prefs(c).setLocked(true);
                    LockOverlay.sync(c);
                    if (canLock(c))
                        ((DevicePolicyManager) c.getSystemService(Context.DEVICE_POLICY_SERVICE)).lockNow();
                    did = true;
                } else if ("unlock".equals(type)) {
                    new Prefs(c).setLocked(false);
                    LockOverlay.sync(c);
                    did = true;
                } else if ("screen_off".equals(type)) {
                    if (canLock(c))
                        ((DevicePolicyManager) c.getSystemService(Context.DEVICE_POLICY_SERVICE)).lockNow();
                } else if ("locate".equals(type)) {
                    TrackerService.locateNow(c);
                } else if ("live".equals(type)) {
                    TrackerService.setLive(cmd.optInt("seconds", 300));
                } else if ("update".equals(type)) {
                    Updater.run(c, cmd);
                } else if ("ringer".equals(type)) {
                    setRinger(c, cmd.optString("mode", "normal"));
                    if (cmd.has("level")) setVolume(c, cmd.optInt("level"));
                    did = true;
                } else if ("volume".equals(type)) {
                    setVolume(c, cmd.optInt("level"));
                    did = true;
                }
            } catch (Exception e) {
                new Prefs(c).setStatus("A remote command failed: " + e.getClass().getSimpleName());
            }
        }
        return did;
    }

    private static void setRinger(Context c, String mode) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        boolean policy = nm.isNotificationPolicyAccessGranted();
        if ("normal".equals(mode)) {
            // A school "Do not disturb" schedule would still block the ringer, so turn DND off too.
            if (policy && nm.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_ALL)
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL);
            am.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
            if (am.getStreamVolume(AudioManager.STREAM_RING) == 0) setVolume(c, 60);
        } else if ("vibrate".equals(mode)) {
            am.setRingerMode(AudioManager.RINGER_MODE_VIBRATE);
        } else if ("silent".equals(mode) && policy) {
            am.setRingerMode(AudioManager.RINGER_MODE_SILENT);
        }
    }

    private static void setVolume(Context c, int percent) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        percent = Math.max(0, Math.min(100, percent));
        int[] streams = {AudioManager.STREAM_RING, AudioManager.STREAM_NOTIFICATION};
        for (int s : streams) {
            int max = am.getStreamMaxVolume(s);
            int idx = Math.round(percent * max / 100f);
            if (percent > 0 && idx == 0) idx = 1;
            try { am.setStreamVolume(s, idx, 0); } catch (SecurityException ignored) {
                // Lowering to 0 can need Do Not Disturb access on some phones.
            }
        }
    }
}

package com.brandon.kidtracker.sender;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.UUID;

/** Small wrapper around the app's saved settings. */
final class Prefs {
    private final SharedPreferences sp;

    Prefs(Context c) {
        sp = c.getSharedPreferences("kidtracker", Context.MODE_PRIVATE);
    }

    String url() { return sp.getString("url", ""); }
    String name() { return sp.getString("name", ""); }
    String pin() { return sp.getString("pin", ""); }
    boolean enabled() { return sp.getBoolean("enabled", false); }
    String lastStatus() { return sp.getString("status", "Not started"); }

    String deviceId() {
        String id = sp.getString("device_id", null);
        if (id == null) {
            id = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            sp.edit().putString("device_id", id).apply();
        }
        return id;
    }

    void save(String url, String name, String pin) {
        sp.edit().putString("url", url.trim()).putString("name", name.trim())
                .putString("pin", pin.trim()).apply();
    }

    String parentPhone() { return sp.getString("parent_phone", ""); }
    void setParentPhone(String n) { sp.edit().putString("parent_phone", n.trim()).apply(); }

    boolean selfUpdateBlocked() { return sp.getBoolean("self_update_blocked", false); }
    void setSelfUpdateBlocked(boolean b) { sp.edit().putBoolean("self_update_blocked", b).apply(); }

    String serviceError() { return sp.getString("svc_error", ""); }
    void setServiceError(String e) { sp.edit().putString("svc_error", e == null ? "" : e.length() > 150 ? e.substring(0, 150) : e).apply(); }

    boolean locked() { return sp.getBoolean("locked", false); }
    void setLocked(boolean on) { sp.edit().putBoolean("locked", on).commit(); }

    /** Private ntfy topic this phone listens on for "check in now" pings. */
    String pushUrl() {
        String t = sp.getString("push_topic", null);
        if (t == null) {
            t = "kt-" + UUID.randomUUID().toString().replace("-", "");
            sp.edit().putString("push_topic", t).apply();
        }
        return sp.getString("push_server", "https://ntfy.sh") + "/" + t;
    }

    void setEnabled(boolean on) { sp.edit().putBoolean("enabled", on).apply(); }
    void setStatus(String s) { sp.edit().putString("status", s).apply(); }
}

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

    void setEnabled(boolean on) { sp.edit().putBoolean("enabled", on).apply(); }
    void setStatus(String s) { sp.edit().putString("status", s).apply(); }
}

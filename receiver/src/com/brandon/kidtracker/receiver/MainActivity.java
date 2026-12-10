package com.brandon.kidtracker.receiver;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/** Shows each child's phone on a map with battery, pulled from Home Assistant every 15 seconds. */
public class MainActivity extends Activity {
    private static final long POLL_MS = 15_000;

    private WebView web;
    private SharedPreferences sp;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean pageReady;
    private final Runnable poller = new Runnable() {
        @Override public void run() { fetch(); ui.postDelayed(this, POLL_MS); }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        sp = getSharedPreferences("kidsmap", MODE_PRIVATE);
        try {   // disk cache for map tiles (OpenStreetMap asks apps to cache)
            if (java.net.ResponseCache.getDefault() == null)
                Class.forName("android.net.http.HttpResponseCache")
                        .getMethod("install", File.class, long.class)
                        .invoke(null, new File(getCacheDir(), "tiles"), 50L * 1024 * 1024);
        } catch (Exception ignored) { }
        web = new WebView(this);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new android.webkit.WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                return osmTile(req.getUrl());
            }

            @Override public void onPageFinished(WebView v, String url) {
                pageReady = true;
                checkForUpdate(false);
                v.evaluateJavascript("setMapKey(" + JSONObject.quote(sp.getString("gkey", "")) + ")", null);
                fetch();
            }
        });
        web.loadUrl("file:///android_asset/index.html");
        setContentView(web);
        if (sp.getString("url", "").isEmpty()) showSettings();
    }

    @Override protected void onResume() {
        super.onResume();
        ui.post(poller);
        if (pageReady) checkForUpdate(false);
    }
    @Override protected void onPause() {
        super.onPause();
        ui.removeCallbacks(poller);
        if (pageReady) web.evaluateJavascript("liveOff(true)", null);   // stop LIVE when leaving the app
    }

    private void js(final String code) {
        ui.post(new Runnable() { @Override public void run() { if (pageReady) web.evaluateJavascript(code, null); } });
    }

    private void fetch() {
        final String base = sp.getString("url", "").replaceAll("/+$", "");
        final String token = sp.getString("token", "");
        if (base.isEmpty() || token.isEmpty()) {
            js("setError('Tap ⚙ to enter your Home Assistant address and token.')");
            return;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL(base + "/api/states").openConnection();
                    c.setConnectTimeout(10000);
                    c.setReadTimeout(15000);
                    c.setRequestProperty("Authorization", "Bearer " + token);
                    int code = c.getResponseCode();
                    if (code == 401) { js("setError('Home Assistant rejected the token. Tap ⚙ to fix it.')"); return; }
                    if (code != 200) { js("setError('Home Assistant answered " + code + "')"); return; }
                    StringBuilder sb = new StringBuilder();
                    BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line);
                    r.close();
                    JSONArray all = new JSONArray(sb.toString());
                    JSONArray kids = new JSONArray();
                    for (int i = 0; i < all.length(); i++) {
                        JSONObject s = all.getJSONObject(i);
                        JSONObject a = s.optJSONObject("attributes");
                        if (a == null || !a.optBoolean("kid_tracker", false)) continue;
                        JSONObject k = new JSONObject();
                        k.put("entity", s.getString("entity_id"));
                        k.put("name", a.optString("friendly_name", s.getString("entity_id")));
                        k.put("zone", s.optString("state"));
                        if (a.has("latitude")) { k.put("lat", a.getDouble("latitude")); k.put("lon", a.getDouble("longitude")); }
                        k.put("acc", a.optDouble("gps_accuracy", 0));
                        if (a.has("battery")) k.put("battery", a.getInt("battery"));
                        k.put("charging", a.optBoolean("charging", false));
                        k.put("last_seen", a.optString("last_seen", s.optString("last_updated")));
                        k.put("id", a.optString("kid_tracker_id", ""));
                        k.put("ringer", a.optString("ringer", ""));
                        if (a.has("ring_volume")) k.put("vol", a.getInt("ring_volume"));
                        k.put("can_lock", a.optBoolean("can_lock", false));
                        k.put("can_sound", a.optBoolean("can_set_sound", false));
                        k.put("waiting", a.optInt("commands_waiting", 0));
                        k.put("locked", a.optBoolean("locked", false));
                        k.put("can_full_lock", a.optBoolean("can_full_lock", false));
                        k.put("update_available", a.optBoolean("update_available", false));
                        k.put("app_version", a.optString("app_version", ""));
                        kids.put(k);
                    }
                    js("update(" + kids.toString() + ")");
                } catch (Exception e) {
                    js("setError(" + JSONObject.quote("Can't reach Home Assistant (" + e.getClass().getSimpleName() + ")") + ")");
                } finally {
                    if (c != null) c.disconnect();
                }
            }
        }).start();
    }

    /**
     * OpenStreetMap tiles need an identifying User-Agent, which a WebView page can't set,
     * so the app downloads tiles itself and hands them to the map.
     */
    private WebResourceResponse osmTile(Uri u) {
        if (!"tile.openstreetmap.org".equals(u.getHost())) return null;
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(u.toString()).openConnection();
            c.setUseCaches(true);
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", "KidsMap/1.2 (private family location app; Android)");
            int code = c.getResponseCode();
            if (code != 200) { c.disconnect(); return null; }
            Map<String, String> h = new HashMap<>();
            h.put("Access-Control-Allow-Origin", "*");
            h.put("Cache-Control", "max-age=86400");
            return new WebResourceResponse("image/png", null, 200, "OK", h, c.getInputStream());
        } catch (Exception e) {
            return null;
        }
    }

    @Override protected void onStop() {
        super.onStop();
        Object cache = java.net.ResponseCache.getDefault();
        if (cache != null) {
            try { cache.getClass().getMethod("flush").invoke(cache); } catch (Exception ignored) { }
        }
    }

    // ---------- Self-update from Home Assistant (/local/kid_tracker/receiver.json) ----------

    private long installedVersion() {
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return android.os.Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception e) { return 0; }
    }

    private JSONObject pendingUpdate;

    /** Looks for a newer Kids Map; installs right away unless this version was already offered. */
    private void checkForUpdate(final boolean userAsked) {
        final String base = sp.getString("url", "").replaceAll("/+$", "");
        if (base.isEmpty()) return;
        new Thread(new Runnable() {
            @Override public void run() {
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL(base + "/local/kid_tracker/receiver.json?t="
                            + System.currentTimeMillis()).openConnection();
                    c.setConnectTimeout(10000);
                    c.setReadTimeout(15000);
                    if (c.getResponseCode() != 200) return;
                    BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line);
                    r.close();
                    final JSONObject j = new JSONObject(sb.toString());
                    if (j.optLong("version", 0) <= installedVersion()) {
                        if (userAsked) js("toast('Kids Map is up to date')");
                        return;
                    }
                    pendingUpdate = j;
                    js("showUpdate(" + JSONObject.quote(j.optString("version_name", "")) + ")");
                    long offered = sp.getLong("offered_version", 0);
                    if (userAsked || offered != j.optLong("version")) {
                        sp.edit().putLong("offered_version", j.optLong("version")).apply();
                        installUpdate();
                    }
                } catch (Exception ignored) {
                } finally {
                    if (c != null) c.disconnect();
                }
            }
        }).start();
    }

    /** Download, check the SHA-256, then open Android's installer. Runs off the UI thread. */
    private void installUpdate() {
        final JSONObject j = pendingUpdate;
        if (j == null) return;
        if (!getPackageManager().canRequestPackageInstalls()) {
            js("toast('Allow \\'Install unknown apps\\' for Kids Map, then tap Update again')");
            ui.post(new Runnable() { @Override public void run() {
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
            }});
            return;
        }
        String base = sp.getString("url", "").replaceAll("/+$", "");
        java.io.File f = ApkProvider.apkFile(this);
        HttpURLConnection c = null;
        try {
            js("toast('Downloading Kids Map " + j.optString("version_name", "") + "…')");
            c = (HttpURLConnection) new URL(base + "/local/kid_tracker/" + j.getString("file")).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(60000);
            if (c.getResponseCode() != 200) { js("toast('Update download failed')"); return; }
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            java.io.InputStream in = c.getInputStream();
            java.io.OutputStream out = new java.io.FileOutputStream(f);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); md.update(buf, 0, n); }
            out.close();
            in.close();
            StringBuilder hex = new StringBuilder();
            for (byte b : md.digest()) hex.append(String.format("%02x", b));
            String want = j.optString("sha256").toLowerCase();
            if (!want.isEmpty() && !hex.toString().equals(want)) {
                f.delete();
                js("toast('Update rejected: checksum mismatch')");
                return;
            }
            final Intent view = new Intent(Intent.ACTION_VIEW);
            view.setDataAndType(Uri.parse("content://" + ApkProvider.AUTHORITY + "/update.apk"),
                    "application/vnd.android.package-archive");
            view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            ui.post(new Runnable() { @Override public void run() { startActivity(view); } });
        } catch (Exception e) {
            js("toast('Update failed: " + e.getClass().getSimpleName() + "')");
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void showSettings() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        col.setPadding(pad, pad / 2, pad, 0);
        TextView l1 = new TextView(this);
        l1.setText("Home Assistant address (use your Nabu Casa / external URL so it works away from home)");
        final EditText url = new EditText(this);
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        url.setHint("http://192.168.68.99:8123");
        url.setText(sp.getString("url", ""));
        TextView l2 = new TextView(this);
        l2.setText("\nLong-lived access token (HA: your profile > Security)");
        final EditText tok = new EditText(this);
        tok.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        tok.setText(sp.getString("token", ""));
        TextView l3 = new TextView(this);
        l3.setText("\nGoogle Maps API key (optional, leave blank for the free map)");
        final EditText gkey = new EditText(this);
        gkey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        gkey.setText(sp.getString("gkey", ""));
        col.addView(l1); col.addView(url); col.addView(l2); col.addView(tok); col.addView(l3); col.addView(gkey);
        new AlertDialog.Builder(this).setTitle("Settings").setView(col)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String newKey = gkey.getText().toString().trim();
                        boolean keyChanged = !newKey.equals(sp.getString("gkey", ""));
                        sp.edit().putString("url", url.getText().toString().trim())
                                .putString("token", tok.getText().toString().trim())
                                .putString("gkey", newKey).apply();
                        if (keyChanged) { pageReady = false; web.reload(); return; }  // switch map type
                        js("setError('Connecting…')");
                        fetch();
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    /** Methods the map page can call. */
    private class Bridge {
        @JavascriptInterface public void openSettings() {
            ui.post(new Runnable() { @Override public void run() { showSettings(); } });
        }

        @JavascriptInterface public void refresh() { fetch(); }

        @JavascriptInterface public void installUpdate() {
            new Thread(new Runnable() { @Override public void run() {
                if (pendingUpdate == null) checkForUpdate(true); else MainActivity.this.installUpdate();
            }}).start();
        }

        /** Sends lock / ringer / volume to a phone through Home Assistant. level < 0 = not set. */
        @JavascriptInterface public void command(final String kid, final String cmd, final String mode, final int level) {
            new Thread(new Runnable() {
                @Override public void run() {
                    String base = sp.getString("url", "").replaceAll("/+$", "");
                    HttpURLConnection c = null;
                    try {
                        JSONObject body = new JSONObject();
                        body.put("kid", kid);
                        body.put("command", cmd);
                        if (mode != null && !mode.isEmpty()) body.put("mode", mode);
                        if (level >= 0) body.put("live".equals(cmd) ? "seconds" : "level", level);
                        byte[] b = body.toString().getBytes("UTF-8");
                        c = (HttpURLConnection) new URL(base + "/api/services/kid_tracker/command").openConnection();
                        c.setConnectTimeout(10000);
                        c.setReadTimeout(15000);
                        c.setRequestMethod("POST");
                        c.setDoOutput(true);
                        c.setRequestProperty("Authorization", "Bearer " + sp.getString("token", ""));
                        c.setRequestProperty("Content-Type", "application/json");
                        c.getOutputStream().write(b);
                        int code = c.getResponseCode();
                        boolean quiet = "locate".equals(cmd) || "live".equals(cmd);
                        if (code == 200 && quiet) return;
                        js(code == 200 ? "toast('Sent to the phone.')"
                                : code == 400 ? "toast('Home Assistant needs the Kid Tracker integration update.')"
                                : "toast('Home Assistant answered " + code + "')");
                    } catch (Exception e) {
                        js("toast(\"Couldn't reach Home Assistant\")");
                    } finally {
                        if (c != null) c.disconnect();
                    }
                    ui.postDelayed(new Runnable() { @Override public void run() { fetch(); } }, 1500);
                }
            }).start();
        }

        @JavascriptInterface public void navigate(double lat, double lon, String name) {
            Uri u = Uri.parse("geo:0,0?q=" + lat + "," + lon + "(" + Uri.encode(name) + ")");
            Intent i = new Intent(Intent.ACTION_VIEW, u);
            try { startActivity(i); } catch (Exception e) {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://maps.google.com/?q=" + lat + "," + lon)));
            }
        }
    }
}

package com.brandon.kidtracker.sender;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.admin.DevicePolicyManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** One screen: webhook URL, child's name, optional parent PIN, Start/Stop. */
public class MainActivity extends Activity {
    private static final int REQ_FG = 1, REQ_BG = 2, REQ_NOTIF = 3, REQ_CALL = 4;

    private Prefs prefs;
    private EditText urlIn, nameIn, pinIn, phoneIn;
    private Button startBtn, testBtn;
    private TextView status;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable refresher = new Runnable() {
        @Override public void run() { refresh(); ui.postDelayed(this, 3000); }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        int pad = dp(20);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(pad, pad + dp(24), pad, pad);

        TextView title = new TextView(this);
        title.setText("Kid Tracker");
        title.setTextSize(28);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Shares this phone's location and battery with your family's Home Assistant.");
        sub.setPadding(0, dp(4), 0, dp(16));
        col.addView(sub);

        urlIn = field(col, "Home Assistant webhook URL", InputType.TYPE_TEXT_VARIATION_URI);
        nameIn = field(col, "Name (e.g. Gavin)", InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        pinIn = field(col, "Parent PIN to stop (optional)", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        urlIn.setText(prefs.url());
        nameIn.setText(prefs.name());
        pinIn.setText(prefs.pin());
        phoneIn = field(col, "Parent phone number for \"Call parent\" (optional)", InputType.TYPE_CLASS_PHONE);
        phoneIn.setText(prefs.parentPhone());

        startBtn = new Button(this);
        startBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onStartStop(); }
        });
        col.addView(startBtn, new LinearLayout.LayoutParams(-1, dp(56)));

        testBtn = new Button(this);
        testBtn.setText("Send a test update now");
        testBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { sendTest(); }
        });
        col.addView(testBtn);

        Button remoteBtn = new Button(this);
        remoteBtn.setText("Set up remote control");
        remoteBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                askedAdmin = false; askedDnd = false; askedOverlay = false; askedInstall = false; askedCall = false;
                if (Commands.canLock(MainActivity.this) && Commands.canSetSound(MainActivity.this)
                        && LockOverlay.canShow(MainActivity.this) && Updater.canInstall(MainActivity.this)) {
                    toast("Everything for remote control is already allowed.");
                    return;
                }
                if (prefs.enabled()) setupRemoteOnly = true;
                continueSetup();
            }
        });
        col.addView(remoteBtn);

        status = new TextView(this);
        status.setPadding(0, dp(16), 0, 0);
        status.setTextSize(15);
        col.addView(status);

        TextView tip = new TextView(this);
        tip.setText("\nSamsung tip: Settings > Battery > Background usage limits > Never sleeping apps > add Kid Tracker.");
        tip.setTextColor(Color.GRAY);
        col.addView(tip);

        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        setContentView(sv);
    }

    private EditText field(LinearLayout parent, String hint, int type) {
        TextView label = new TextView(this);
        label.setText(hint);
        label.setTextSize(13);
        parent.addView(label);
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | type);
        if ((type & InputType.TYPE_CLASS_NUMBER) != 0) e.setInputType(type);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        parent.addView(e, lp);
        return e;
    }

    @Override protected void onResume() {
        super.onResume();
        LockOverlay.sync(this);
        // Opening the app is the one moment Android always allows a full location service:
        // restart it here if it isn't running (after an update, reboot or crash).
        if (prefs.enabled() && !TrackerService.alive) {
            try { TrackerService.start(this); } catch (Exception e) { prefs.setServiceError("open start: " + e); }
        }
        ui.post(refresher);
        // Coming back from the "Allow all the time" settings page: continue setup.
        if (pendingSetup) { pendingSetup = false; continueSetup(); }
    }

    @Override protected void onPause() {
        super.onPause();
        ui.removeCallbacks(refresher);
    }

    private void refresh() {
        boolean on = prefs.enabled();
        boolean locked = on && !prefs.pin().isEmpty();
        startBtn.setText(on ? "Stop sharing" : "Start sharing");
        urlIn.setEnabled(!on);
        nameIn.setEnabled(!on);
        pinIn.setEnabled(!on);
        phoneIn.setEnabled(!on);
        if (locked) pinIn.setText("••••");
        String perms = "";
        if (!hasFine()) perms += "\n⚠ Location permission needed";
        else if (Build.VERSION.SDK_INT >= 29 && !hasBg()) perms += "\n⚠ Location must be set to \"Allow all the time\"";
        perms += "\n" + (Commands.canLock(this) && LockOverlay.canShow(this) ? "✓" : "✗") + " Remote lock"
                + "   " + (Commands.canSetSound(this) ? "✓" : "✗") + " Ring/silent"
                + "   " + (Updater.canInstall(this) ? "✓" : "✗") + " Updates"
                + "\nVersion " + Updater.installedVersionName(this);
        status.setText((on ? "● Sharing is ON\n" : "○ Sharing is OFF\n") + prefs.lastStatus() + perms);
        status.setTextColor(on ? Color.rgb(0, 130, 60) : Color.DKGRAY);
    }

    // ---------- Start / stop ----------

    /** True while we're away on a system settings screen and should continue setup on return. */
    private boolean pendingSetup;

    private void onStartStop() {
        if (prefs.enabled()) {
            if (prefs.pin().isEmpty()) { stopSharing(); return; }
            final EditText pin = new EditText(this);
            pin.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
            pin.setGravity(Gravity.CENTER);
            new AlertDialog.Builder(this).setTitle("Parent PIN").setView(pin)
                    .setPositiveButton("Stop", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            if (pin.getText().toString().equals(prefs.pin())) stopSharing();
                            else {
                                Sender.event(MainActivity.this, "wrong_pin", "Stop sharing button", false);
                                toast("Wrong PIN");
                            }
                        }
                    }).setNegativeButton("Cancel", null).show();
            return;
        }
        String url = urlIn.getText().toString().trim();
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            toast("Paste the full webhook URL from Home Assistant (starts with http).");
            return;
        }
        if (nameIn.getText().toString().trim().isEmpty()) { toast("Enter a name."); return; }
        prefs.save(url, nameIn.getText().toString(), pinIn.getText().toString());
        prefs.setParentPhone(phoneIn.getText().toString());
        continueSetup();
    }

    /** Walks through the permissions one at a time, then starts the service. */
    private void continueSetup() {
        if (!hasFine()) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_FG);
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED && !askedNotif) {
            askedNotif = true;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            return;
        }
        if (Build.VERSION.SDK_INT >= 29 && !hasBg()) {
            new AlertDialog.Builder(this)
                    .setTitle("One more step")
                    .setMessage("So location keeps working when the app is closed, choose\n\n\"Allow all the time\"\n\non the next screen, then come back.")
                    .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            requestPermissions(new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION}, REQ_BG);
                        }
                    })
                    .setNegativeButton("Cancel", null)
                    .setCancelable(false).show();
            return;
        }
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (!pm.isIgnoringBatteryOptimizations(getPackageName()) && !askedBattery) {
            askedBattery = true;
            pendingSetup = true;
            try {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
                return; // onResume continues
            } catch (Exception ignored) { }
        }
        if (!Commands.canLock(this) && !askedAdmin) {
            askedAdmin = true;
            pendingSetup = true;
            Intent i = new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN);
            i.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, AdminReceiver.component(this));
            i.putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Lets your parent lock this phone's screen from their phone. It can't see or erase anything.");
            try { startActivity(i); return; } catch (Exception e) { pendingSetup = false; }
        }
        if (!Commands.canSetSound(this) && !askedDnd) {
            askedDnd = true;
            new AlertDialog.Builder(this)
                    .setTitle("Allow sound control")
                    .setMessage("On the next screen, find Kid Tracker and turn it on.\n\nThis lets your parent switch the phone between ring, vibrate and silent.")
                    .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            pendingSetup = true;
                            try { startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)); }
                            catch (Exception e) { pendingSetup = false; continueSetup(); }
                        }
                    })
                    .setNegativeButton("Skip", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) { continueSetup(); }
                    })
                    .setCancelable(false).show();
            return;
        }
        if (!LockOverlay.canShow(this) && !askedOverlay) {
            askedOverlay = true;
            explainThenOpen("Allow full lock",
                    "On the next screen, turn on \"Allow display over other apps\" (Appear on top) for Kid Tracker.\n\nThis lets your parent lock the whole phone.",
                    new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
            return;
        }
        if (!prefs.parentPhone().isEmpty() && !askedCall
                && checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            askedCall = true;
            requestPermissions(new String[]{Manifest.permission.CALL_PHONE}, REQ_CALL);
            return;
        }
        if (!Updater.canInstall(this) && !askedInstall) {
            askedInstall = true;
            explainThenOpen("Allow app updates",
                    "On the next screen, turn on \"Allow from this source\" for Kid Tracker.\n\nThis lets your parent update the app without needing the phone.",
                    new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
            return;
        }
        if (setupRemoteOnly) { setupRemoteOnly = false; refresh(); return; }
        prefs.setEnabled(true);
        prefs.setStatus("Starting…");
        TrackerService.start(this);
        refresh();
    }

    private boolean askedNotif, askedBattery, askedAdmin, askedDnd, askedOverlay, askedInstall, askedCall, setupRemoteOnly;

    /** Explain a settings toggle, open its screen, and continue setup when the user comes back. */
    private void explainThenOpen(String title, String msg, final Intent target) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(msg)
                .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        pendingSetup = true;
                        try { startActivity(target); } catch (Exception e) { pendingSetup = false; continueSetup(); }
                    }
                })
                .setNegativeButton("Skip", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { continueSetup(); }
                })
                .setCancelable(false).show();
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        boolean granted = res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED;
        if (code == REQ_FG && !granted) {
            toast("Location permission is required. Allow it under Permissions > Location.");
            openAppSettings();
            pendingSetup = true;
            return;
        }
        if (code == REQ_BG && !granted) {
            toast("Pick \"Allow all the time\" under Permissions > Location.");
            openAppSettings();
            pendingSetup = true; // continue when they come back
            return;
        }
        continueSetup();
    }

    private void openAppSettings() {
        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName())));
    }

    private void stopSharing() {
        prefs.setEnabled(false);
        TrackerService.stop(this);
        prefs.setStatus("Stopped");
        pinIn.setText(prefs.pin());
        refresh();
    }

    private void sendTest() {
        if (!prefs.enabled()) {
            String url = urlIn.getText().toString().trim();
            if (url.isEmpty()) { toast("Enter the webhook URL first."); return; }
            prefs.save(url, nameIn.getText().toString(), pinIn.getText().toString());
        }
        testBtn.setEnabled(false);
        new Thread(new Runnable() {
            @Override public void run() {
                final boolean ok = Sender.send(getApplicationContext(), TrackerService.bestLastKnown(MainActivity.this));
                ui.post(new Runnable() {
                    @Override public void run() {
                        testBtn.setEnabled(true);
                        toast(ok ? "Home Assistant got it ✓" : prefs.lastStatus());
                        refresh();
                    }
                });
            }
        }).start();
    }

    private boolean hasFine() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasBg() {
        return Build.VERSION.SDK_INT < 29 || checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}

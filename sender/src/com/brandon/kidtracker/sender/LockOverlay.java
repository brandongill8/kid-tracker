package com.brandon.kidtracker.sender;

import android.app.admin.DevicePolicyManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.content.Intent;
import android.media.AudioManager;
import android.net.Uri;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Full-screen "locked by parent" cover drawn over every app. It stays up until a parent
 * unlocks it remotely or types the parent PIN. "Call parent" and "Emergency 911" step the cover
 * aside only while a call is going on; every PIN miss and call is reported to Home Assistant.
 */
final class LockOverlay {
    private static View view;
    private static long suspendUntil;      // cover stepped aside for a call until this time
    private static int wrongPins;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private LockOverlay() {}

    static boolean canShow(Context c) {
        return Settings.canDrawOverlays(c);
    }

    static boolean isShowing() { return view != null; }

    /** Show if the phone is marked locked; safe to call often. */
    static void sync(final Context ctx) {
        final Context c = ctx.getApplicationContext();
        MAIN.post(new Runnable() {
            @Override public void run() {
                if (!new Prefs(c).locked()) { suspendUntil = 0; hideNow(c); }
                else if (SystemClock.elapsedRealtime() >= suspendUntil) showNow(c);
            }
        });
    }

    private static void showNow(final Context c) {
        if (view != null || !canShow(c)) return;
        final Prefs p = new Prefs(c);
        int pad = dp(c, 28);

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setPadding(pad, pad, pad, pad);
        col.setBackgroundColor(Color.rgb(18, 24, 38));
        col.setClickable(true);   // swallow every touch
        col.setFocusable(true);

        TextView icon = new TextView(c);
        icon.setText("🔒");
        icon.setTextSize(72);
        icon.setGravity(Gravity.CENTER);
        col.addView(icon);

        TextView title = new TextView(c);
        title.setText("Phone locked");
        title.setTextColor(Color.WHITE);
        title.setTextSize(30);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        col.addView(title);

        TextView msg = new TextView(c);
        msg.setText("Your parent locked this phone.\nIt will unlock when they unlock it.");
        msg.setTextColor(Color.rgb(200, 208, 220));
        msg.setTextSize(17);
        msg.setGravity(Gravity.CENTER);
        msg.setPadding(0, dp(c, 12), 0, dp(c, 28));
        col.addView(msg);

        if (!p.pin().isEmpty()) {
            final EditText pin = new EditText(c);
            pin.setHint("Parent PIN");
            pin.setHintTextColor(Color.GRAY);
            pin.setTextColor(Color.WHITE);
            pin.setGravity(Gravity.CENTER);
            pin.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
            col.addView(pin, new LinearLayout.LayoutParams(dp(c, 220), -2));
            Button unlock = new Button(c);
            unlock.setText("Unlock");
            unlock.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (pin.getText().toString().equals(p.pin())) {
                        wrongPins = 0;
                        Sender.event(c, "pin_unlock", null, false);
                        p.setLocked(false);
                        hideNow(c);
                        TrackerService.pokeNow(c);   // tell Home Assistant it's unlocked
                    } else {
                        wrongPins++;
                        Sender.event(c, "wrong_pin", "lock screen, attempt " + wrongPins, false);
                        pin.setText("");
                        pin.setHint("Wrong PIN");
                    }
                }
            });
            col.addView(unlock, new LinearLayout.LayoutParams(dp(c, 220), -2));
        }

        if (!p.parentPhone().isEmpty()) {
            Button call = new Button(c);
            call.setText("📞 Call parent");
            call.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    Sender.event(c, "called_parent", null, false);
                    startCall(c, p.parentPhone(), true);
                }
            });
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(c, 220), -2);
            cp.topMargin = dp(c, 36);
            col.addView(call, cp);
        }

        Button sos = new Button(c);
        sos.setText("Emergency 911");
        sos.setTextColor(Color.WHITE);
        sos.setBackgroundColor(Color.rgb(198, 40, 40));
        sos.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Sender.event(c, "emergency_pressed", null, false);
                startCall(c, "911", false);
            }
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(c, 220), -2);
        sp.topMargin = dp(c, p.parentPhone().isEmpty() ? 36 : 12);
        col.addView(sos, sp);

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.OPAQUE);
        lp.gravity = Gravity.TOP;
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        lp.screenOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        try {
            ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).addView(col, lp);
            view = col;
        } catch (Exception e) {
            p.setStatus("Couldn't show the lock screen: " + e.getClass().getSimpleName());
        }
    }

    /**
     * Step the cover aside, start the call, and bring the cover back once the call ends
     * (or after 45 s if no call starts).
     */
    private static void startCall(final Context c, String number, boolean direct) {
        suspendUntil = SystemClock.elapsedRealtime() + 45_000;
        hideNow(c);
        boolean canCall = direct && c.checkSelfPermission(android.Manifest.permission.CALL_PHONE)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
        Intent i = new Intent(canCall ? Intent.ACTION_CALL : Intent.ACTION_DIAL, Uri.parse("tel:" + number));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { c.startActivity(i); } catch (Exception ignored) { }
        MAIN.postDelayed(new Runnable() {
            @Override public void run() {
                if (!new Prefs(c).locked()) { suspendUntil = 0; return; }
                AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
                int mode = am.getMode();
                long now = SystemClock.elapsedRealtime();
                if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
                        || mode == AudioManager.MODE_RINGTONE) {
                    suspendUntil = Math.max(suspendUntil, now + 6_000);   // still on the call
                }
                if (now >= suspendUntil) { suspendUntil = 0; showNow(c); }
                else MAIN.postDelayed(this, 3_000);
            }
        }, 3_000);
    }

    private static void hideNow(Context c) {
        if (view == null) return;
        try { ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).removeView(view); }
        catch (Exception ignored) { }
        view = null;
    }

    private static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }
}

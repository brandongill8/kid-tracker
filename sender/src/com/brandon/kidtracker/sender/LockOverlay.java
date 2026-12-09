package com.brandon.kidtracker.sender;

import android.app.admin.DevicePolicyManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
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
 * unlocks it remotely or types the parent PIN. Emergency calls stay available: the
 * Emergency button turns the screen off, and the phone's own lock screen has Emergency call.
 */
final class LockOverlay {
    private static View view;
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
                if (new Prefs(c).locked()) showNow(c); else hideNow(c);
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
                        p.setLocked(false);
                        hideNow(c);
                        TrackerService.pokeNow(c);   // tell Home Assistant it's unlocked
                    } else {
                        pin.setText("");
                        pin.setHint("Wrong PIN");
                    }
                }
            });
            col.addView(unlock, new LinearLayout.LayoutParams(dp(c, 220), -2));
        }

        Button sos = new Button(c);
        sos.setText("Emergency call");
        sos.setTextColor(Color.WHITE);
        sos.setBackgroundColor(Color.rgb(198, 40, 40));
        sos.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                // Turn the screen off; the phone's lock screen has "Emergency call".
                DevicePolicyManager dpm = (DevicePolicyManager) c.getSystemService(Context.DEVICE_POLICY_SERVICE);
                if (dpm.isAdminActive(AdminReceiver.component(c))) dpm.lockNow();
            }
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(c, 220), -2);
        sp.topMargin = dp(c, 36);
        col.addView(sos, sp);

        TextView hint = new TextView(c);
        hint.setText("Press Emergency call, then use \"Emergency call\" on the lock screen.");
        hint.setTextColor(Color.rgb(140, 150, 165));
        hint.setTextSize(12);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(c, 8), 0, 0);
        col.addView(hint);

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

package com.brandon.kidtracker.sender;

import android.app.admin.DeviceAdminReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

/** Device admin with only the "lock the screen" policy, so a parent can lock the phone remotely. */
public class AdminReceiver extends DeviceAdminReceiver {
    static ComponentName component(Context c) {
        return new ComponentName(c, AdminReceiver.class);
    }

    @Override public CharSequence onDisableRequested(Context c, Intent i) {
        return "Turning this off stops your parent from being able to lock this phone remotely.";
    }
}

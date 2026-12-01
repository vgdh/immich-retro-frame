package com.vitaly.immichframe;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Starts the slideshow after a reboot, if it is configured and the setting is on. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            String action = intent == null ? null : intent.getAction();
            if (action == null
                    || !(action.equals(Intent.ACTION_BOOT_COMPLETED)
                    || action.equals("android.intent.action.QUICKBOOT_POWERON"))) {
                return;
            }
            if (!Cfg.configured(context) || !Cfg.bool(context, Cfg.BOOT, true)) {
                return;
            }
            Intent start = new Intent(context, MainActivity.class);
            start.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(start);
        } catch (Throwable ignored) {
            // a boot receiver must never crash the boot
        }
    }
}

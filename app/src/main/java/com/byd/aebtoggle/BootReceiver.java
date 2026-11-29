package com.byd.aebtoggle;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;

import com.byd.aebtoggle.core.SettingsRules;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class BootReceiver extends BroadcastReceiver {
    private static volatile long lastOfflineBootElapsedMs = -1L;

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (!SettingsRules.isBootBroadcastAction(action)) {
            if (action != null) {
                Log.w("BYDAebToggle", "Ignoring invalid broadcast action: " + action);
            }
            return;
        }

        Log.i("BYDAebToggle", "Confirmed Boot Broadcast: " + action);

        AebSettings settings = new AebSettings(context);
        boolean startOnBoot = settings.startOnBoot(); // Default to true
        boolean quickboot = intent != null && intent.getBooleanExtra("from_quickboot", false);
        String shortAction = action.contains(".") ? action.substring(action.lastIndexOf('.') + 1) : action;
        String ts = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());
        StateStore.event("boot broadcast " + shortAction + " (quickboot=" + quickboot
                + "), auto-start " + (startOnBoot ? "on" : "off"));

        if (startOnBoot) {
            try {
                Intent serviceIntent = new Intent(context, AebService.class);
                serviceIntent.putExtra(AebService.EXTRA_IGNITION_CYCLE, true);
                serviceIntent.putExtra(AebService.EXTRA_START_SOURCE, "boot");
                context.startForegroundService(serviceIntent); // minSdk 31
                settings.recordLastBoot(ts + " " + shortAction + " quickboot=" + quickboot + " autoStart=true -> service-requested");
            } catch (Exception e) {
                String msg = e.getMessage();
                String err = e.getClass().getSimpleName() + (msg == null ? "" : ": " + msg);
                Log.e("BYDAebToggle", "Failed to start AebService on boot: " + msg);
                settings.recordLastBoot(ts + " " + shortAction + " quickboot=" + quickboot + " autoStart=true -> error: " + err);
                if (!StateStore.notifyIgnitionCycle()) {
                    long now = SystemClock.elapsedRealtime();
                    long attachedAt = StateStore.engineAttachedAtElapsedMs();
                    if (SettingsRules.shouldResetOfflineBoot(attachedAt, lastOfflineBootElapsedMs, now)) {
                        lastOfflineBootElapsedMs = now;
                        settings.setBootEnforceConsumed(false);
                    }
                }
            }
        } else {
            settings.recordLastBoot(ts + " " + shortAction + " quickboot=" + quickboot + " autoStart=false -> auto-start-off");
            long now = SystemClock.elapsedRealtime();
            long attachedAt = StateStore.engineAttachedAtElapsedMs();
            if (SettingsRules.shouldResetOfflineBoot(attachedAt, lastOfflineBootElapsedMs, now)) {
                lastOfflineBootElapsedMs = now;
                if (attachedAt >= 0L) {
                    try {
                        context.stopService(new Intent(context, AebService.class));
                    } catch (Exception ignored) {
                    }
                }
                settings.setBootEnforceConsumed(false);
                Log.i("BYDAebToggle", "Reset Once-on-Start consumed state for new ignition (auto-start off)");
            }
        }
    }
}

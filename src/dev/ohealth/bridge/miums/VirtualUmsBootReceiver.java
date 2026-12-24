package dev.ohealth.bridge.miums;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import dev.ohealth.bridge.Config;

/**
 * Starts {@link VirtualUmsKeepAliveService} and reapplies root keep-alive exemptions
 * after boot or module update so {@link VirtualUmsProvider} is immediately ready.
 */
public final class VirtualUmsBootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        SharedPreferences prefs = context.getSharedPreferences("ui_mirror", Context.MODE_PRIVATE);
        boolean enabled = prefs.getBoolean("enabled", true)
                && prefs.getBoolean(Config.FLUID_SYNC_KEY, true);
        if (!enabled) {
            return;
        }
        VirtualUmsProvider.setEnabled(context, true);
        VirtualUmsKeepAliveService.applyRootKeepAliveAsync();
        try {
            context.startService(new Intent(context, VirtualUmsKeepAliveService.class));
        } catch (Throwable ignored) {
        }
    }
}

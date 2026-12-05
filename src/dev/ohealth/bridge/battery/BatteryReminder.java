package dev.ohealth.bridge.battery;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;

import dev.ohealth.bridge.Targets;
import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.Config;

/** 将手机充满电事件通过健康应用的通知协议发送到手表。 */
public final class BatteryReminder {
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static boolean installed;
    private static boolean chargingFull;
    private static SharedPreferences preferences;

    private static final Runnable SEND = new Runnable() {
        @Override public void run() {
            if (!chargingFull || preferences.getBoolean("sent", false)) return;
            if (send()) {
                preferences.edit().putBoolean("sent", true).apply();
            } else {
                HANDLER.postDelayed(this, 15000L);
            }
        }
    };

    private BatteryReminder() {}

    public static synchronized void install(Context context) {
        if (installed || context == null) return;
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        preferences = app.getSharedPreferences("bridge_phone_charge", Context.MODE_PRIVATE);
        String generation = Config.get().batteryGeneration;
        if (!generation.equals(preferences.getString("generation", "0"))) {
            preferences.edit().putBoolean("sent", false).putString("generation", generation).apply();
        }
        app.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                chargingFull = plugged != 0 && (status == BatteryManager.BATTERY_STATUS_FULL
                        || (level >= 0 && scale > 0 && level >= scale));
                HANDLER.removeCallbacks(SEND);
                if (!chargingFull) preferences.edit().putBoolean("sent", false).apply();
                if (chargingFull) HANDLER.post(SEND);
            }
        }, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        installed = true;
    }

    private static boolean send() {
        try {
            Class<?> proto = Xp.findClass("com.heytap.health.watch.notification.ParsedNotificationProto");
            Object builder = Xp.callStaticMethod(proto, "newBuilder");
            long now = System.currentTimeMillis();
            Xp.callMethod(builder, "setPackageName", "com.android.systemui");
            Xp.callMethod(builder, "setAppName", "手机电量");
            Xp.callMethod(builder, "setTitle", "手机电量已充满");
            Xp.callMethod(builder, "setKey", "ohealthbridge.battery.full");
            Xp.callMethod(builder, "setId", 10006);
            Xp.callMethod(builder, "setPostTimeMillis", now);
            Xp.callMethod(builder, "setWhenTimeMillis", now);
            Xp.callMethod(builder, "setIsInterruptible", true);
            Object message = Xp.callMethod(builder, "build");
            byte[] data = (byte[]) Xp.callMethod(message, "toByteArray");
            Class<?> eventClass = Xp.findClass("com.oplus.wearable.linkservice.sdk.common.MessageEvent");
            Object event = eventClass.getConstructor(int.class, int.class, byte[].class)
                    .newInstance(2, 200, data);
            Xp.callMethod(event, "setEncryptOption", 2);
            boolean sent = Targets.sendMessageToWatch(event);
            Xp.log("OHealthBridge", "phone charge full notification sent=" + sent);
            return sent;
        } catch (Throwable error) {
            Xp.log("OHealthBridge", "phone charge full notification failed", error);
            return false;
        }
    }
}

package dev.ohealth.bridge.battery;

import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import dev.ohealth.bridge.Targets;
import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.Config;

/** 将手机充满电事件通过健康应用的通知协议发送到手表。 */
public final class BatteryReminder {
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static boolean installed;
    private final Context app;
    private final SharedPreferences preferences;
    private final ChargeCycle cycle;
    private final IntentFilter batteryFilter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);

    private BatteryReminder(Context app) {
        this.app = app;
        preferences = app.getSharedPreferences("bridge_phone_charge", Context.MODE_PRIVATE);
        String generation = Config.get().batteryGeneration;
        if (!generation.equals(preferences.getString("generation", "0"))) {
            preferences.edit().putBoolean("sent", false).putString("generation", generation).apply();
        }
        cycle = new ChargeCycle(preferences.getBoolean("sent", false));
    }

    public static synchronized void install(Context context) {
        if (installed || context == null) return;
        Context app = context.getApplicationContext();
        new BatteryReminder(app == null ? context : app).listen();
        installed = true;
    }

    private void listen() {
        IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(Intent.ACTION_POWER_DISCONNECTED);
        app.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                update(intent, false);
            }
        }, filter);
        try {
            app.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (cycle.reconnect(SystemClock.elapsedRealtime())) check.run();
                }
            }, new IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED));
        } catch (RuntimeException e) {
            Xp.log("OHealthBridge", "charge reconnect listener unavailable", e);
        }
    }

    private final Runnable check = new Runnable() {
        private int misses;

        @Override public void run() {
            // 每次发送前重新查询系统快照，不使用上次广播缓存的满电状态。
            Intent current = null;
            try {
                current = app.registerReceiver(null, batteryFilter);
            } catch (RuntimeException e) {
                Xp.log("OHealthBridge", "charge snapshot unavailable", e);
            }
            if (current == null) {
                HANDLER.removeCallbacks(this);
                if (++misses <= 2) HANDLER.postDelayed(this, 1000L);
                else misses = 0;
                return;
            }
            misses = 0;
            update(current, true);
        }
    };

    private void update(Intent intent, boolean verified) {
        HANDLER.removeCallbacks(check);
        int plugged = Intent.ACTION_POWER_DISCONNECTED.equals(intent.getAction())
                ? 0 : intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1);
        int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        boolean before = cycle.consumed();
        long delay = cycle.sample(SystemClock.elapsedRealtime(), plugged, status, level, scale);
        if (verified && delay == 0) {
            Config config = Config.get();
            if (!config.enabled || !config.batteryReminder) return;
            boolean accepted = send();
            delay = cycle.result(SystemClock.elapsedRealtime(), accepted);
            Xp.log("OHealthBridge", "phone charge full notification sent=" + accepted
                    + " level=" + level + "/" + scale + " status=" + status + " plugged=" + plugged);
        } else if (!before && cycle.consumed()) {
            Xp.log("OHealthBridge", "charge already full or expired, skip level=" + level
                    + "/" + scale + " status=" + status + " plugged=" + plugged);
        }
        if (before != cycle.consumed()) {
            preferences.edit().putBoolean("sent", cycle.consumed()).apply();
        }
        if (delay != ChargeCycle.IDLE) HANDLER.postDelayed(check, delay);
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
            return Targets.sendMessageToWatch(event);
        } catch (Throwable error) {
            Xp.log("OHealthBridge", "phone charge full notification failed", error);
            return false;
        }
    }
}

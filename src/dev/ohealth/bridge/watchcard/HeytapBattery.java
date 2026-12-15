/* Adapted from WatchBridge (酷安@无心者眠) for OHealthBridge. */
package dev.ohealth.bridge.watchcard;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.ohealth.bridge.Targets;
import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 在 {@code com.heytap.health} 进程采集手表真实电量、MAC 与型号，写入 {@link WatchStateProvider}
 * （集成自 WatchBridge，致谢：酷安@无心者眠）。
 */
public final class HeytapBattery {

    private static final String TAG = "OHealthBridge.WatchCard";
    private static final long REPUBLISH_MS = 60000L;
    private static final long HEARTBEAT_MS = 15000L;

    private static final Map<String, Integer> LAST_PCT = new HashMap<>();
    private static final Map<String, String> LAST_MODEL = new HashMap<>();
    private static final Map<String, Long> LAST_TS = new HashMap<>();
    private static final Map<String, Integer> LAST_CHARGING = new HashMap<>();
    private static volatile boolean sInstalled;
    private static volatile boolean sBtReceiverRegistered;
    private static volatile String sOnlineMac;
    private static volatile String sLastBtDisconnectLoggedMac;

    private HeytapBattery() {
    }

    public static synchronized void install(final XposedModule module, final ClassLoader cl,
                                            final ApplicationInfo appInfo, final String processName) {
        if (sInstalled || module == null || cl == null) {
            return;
        }
        sInstalled = true;

        final WatchCardHealthDexResolver.Targets targets =
                WatchCardHealthDexResolver.resolve(module, appInfo);

        int groups = 0;
        if (hookMessageReceived(module, cl, targets)) {
            groups++;
        }
        if (hookUserDeviceInfo(module, cl, targets)) {
            groups++;
        }
        if (processName != null && processName.endsWith(":transport")) {
            startHeartbeatLoop();
        }
        Log.i(TAG, "HeytapBattery installed proc=" + processName + " groups=" + groups);
    }

    private static void startHeartbeatLoop() {
        HandlerThread ht = new HandlerThread("OHealth-WatchHeartbeat");
        ht.setDaemon(true);
        ht.start();
        final Handler handler = new Handler(ht.getLooper());
        final Runnable immediateTick = new Runnable() {
            @Override
            public void run() {
                try {
                    runHeartbeatTick();
                } catch (Throwable ignored) {
                }
            }
        };
        final Runnable periodicTick = new Runnable() {
            @Override
            public void run() {
                try {
                    registerBtReceiver(handler, immediateTick);
                    runHeartbeatTick();
                } catch (Throwable ignored) {
                }
                handler.postDelayed(this, HEARTBEAT_MS);
            }
        };
        handler.postDelayed(periodicTick, 5000L);
    }

    private static void registerBtReceiver(final Handler handler, final Runnable immediateTick) {
        if (sBtReceiverRegistered) {
            return;
        }
        Context ctx = WatchState.context();
        if (ctx == null) {
            return;
        }
        Context appCtx = ctx.getApplicationContext();
        Context target = appCtx != null ? appCtx : ctx;
        synchronized (HeytapBattery.class) {
            if (sBtReceiverRegistered) {
                return;
            }
            try {
                IntentFilter filter = new IntentFilter();
                filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
                filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
                filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
                BroadcastReceiver receiver = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        handler.removeCallbacks(immediateTick);
                        handler.postDelayed(immediateTick, 500L);
                    }
                };
                if (Build.VERSION.SDK_INT >= 33) {
                    try {
                        target.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
                    } catch (Throwable ignored) {
                        target.registerReceiver(receiver, filter);
                    }
                } else {
                    target.registerReceiver(receiver, filter);
                }
                sBtReceiverRegistered = true;
            } catch (Throwable ignored) {
            }
        }
    }

    private static synchronized void runHeartbeatTick() {
        String current = currentMac();
        WatchState.invalidateCache();
        WatchState.BatterySnapshot snap = WatchState.readBatterySnapshot(WatchState.context());
        if (current != null) {
            int localPct = -1;
            long localTs = 0L;
            int charging = -1;
            String model = null;
            synchronized (LAST_PCT) {
                Integer p = LAST_PCT.get(current);
                if (p != null) {
                    localPct = p;
                }
                Long t = LAST_TS.get(current);
                if (t != null) {
                    localTs = t;
                }
                Integer chg = LAST_CHARGING.get(current);
                if (chg != null) {
                    charging = chg;
                }
                model = LAST_MODEL.get(current);
            }
            int pct = localPct;
            if (current.equals(snap.mac) && snap.percent >= 0
                    && (localPct < 0 || snap.ts > localTs)) {
                pct = snap.percent;
                charging = snap.charging ? 1 : 0;
                synchronized (LAST_PCT) {
                    LAST_PCT.put(current, pct);
                    LAST_TS.put(current, snap.ts);
                    LAST_CHARGING.put(current, charging);
                }
            }
            if ((model == null || model.isEmpty()) && current.equals(snap.mac) && !snap.model.isEmpty()) {
                model = snap.model;
            }
            long now = System.currentTimeMillis();
            boolean needRefresh = !current.equals(snap.mac) || snap.ts <= 0L || (now - snap.ts) >= 45000L;
            if (pct >= 0 && needRefresh && WatchState.publishBattery(current, pct, model, charging)) {
                synchronized (LAST_PCT) {
                    LAST_PCT.put(current, pct);
                    LAST_TS.put(current, now);
                }
            }
            if (pct >= 0 && !current.equals(sOnlineMac)) {
                WatchState.notifyStateChanged(null);
            }
            if (pct >= 0) {
                sOnlineMac = current;
            }
        } else {
            sOnlineMac = null;
            if (snap.ts > 0L) {
                WatchState.markOffline(snap);
            }
            synchronized (LAST_PCT) {
                LAST_PCT.clear();
                LAST_TS.clear();
                LAST_CHARGING.clear();
            }
        }
    }

    private static boolean hookMessageReceived(final XposedModule module, final ClassLoader cl,
                                               final WatchCardHealthDexResolver.Targets targets) {
        if (targets.batteryBusinessClass.isEmpty() || targets.batteryOnMessageMethod.isEmpty()) {
            return false;
        }
        try {
            final Class<?> bizCls = Class.forName(targets.batteryBusinessClass, false, cl);
            final Class<?> extCls = targets.eventExtClass.isEmpty() ? null
                    : Class.forName(targets.eventExtClass, false, cl);
            final Class<?> infoCls = targets.batteryInfoClass.isEmpty() ? null
                    : Class.forName(targets.batteryInfoClass, false, cl);
            if (extCls == null || infoCls == null
                    || targets.isBatteryMethod.isEmpty()
                    || targets.batteryParseFromMethod.isEmpty()
                    || targets.batteryGetPercentMethod.isEmpty()) {
                return false;
            }

            Class<?> eventCls = Class.forName(targets.messageEventClass, false, cl);
            final Method isBatM = findStaticOneArgMethod(extCls, targets.isBatteryMethod, eventCls);
            final Method parseFromM = findStaticOneArgMethod(infoCls, targets.batteryParseFromMethod, byte[].class);
            final Method getPctM = findZeroArgMethod(infoCls, targets.batteryGetPercentMethod);
            final Method getChargingM = findZeroArgMethod(infoCls, "getIsCharging");
            if (isBatM == null || isBatM.getReturnType() != boolean.class
                    || parseFromM == null || parseFromM.getReturnType() != infoCls
                    || getPctM == null || getPctM.getReturnType() != int.class) {
                return false;
            }

            final String getDataName = targets.messageEventGetDataMethod.isEmpty()
                    ? "getData" : targets.messageEventGetDataMethod;

            int hooked = 0;
            for (Method m : bizCls.getDeclaredMethods()) {
                if (!targets.batteryOnMessageMethod.equals(m.getName())) {
                    continue;
                }
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length != 2 || pts[0] != String.class || pts[1] != eventCls) {
                    continue;
                }
                m.setAccessible(true);
                module.hook(m).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object res = chain.proceed();
                        try {
                            Object arg0 = chain.getArg(0);
                            Object event = chain.getArg(1);
                            if (arg0 instanceof String && event != null) {
                                Object isBat = isBatM.invoke(null, event);
                                if (Boolean.TRUE.equals(isBat)) {
                                    Method gd = findZeroArgMethod(event.getClass(), getDataName);
                                    Object data = gd != null ? gd.invoke(event) : null;
                                    if (data instanceof byte[]) {
                                        Object info = parseFromM.invoke(null, data);
                                        Object pctObj = info != null ? getPctM.invoke(info) : null;
                                        int pct = pctObj instanceof Number ? ((Number) pctObj).intValue() : -1;
                                        int charging = -1;
                                        if (info != null && getChargingM != null) {
                                            try {
                                                Object chgObj = getChargingM.invoke(info);
                                                if (chgObj instanceof Number) {
                                                    charging = ((Number) chgObj).intValue() > 0 ? 1 : 0;
                                                }
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                        publish((String) arg0, pct, null, charging);
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        return res;
                    }
                });
                hooked++;
            }
            return hooked > 0;
        } catch (Throwable t) {
            Log.d(TAG, "hookMessageReceived skipped: " + t.getMessage());
            return false;
        }
    }

    private static boolean hookUserDeviceInfo(final XposedModule module, final ClassLoader cl,
                                              final WatchCardHealthDexResolver.Targets targets) {
        if (targets.userDeviceInfoClass.isEmpty()) {
            return false;
        }
        try {
            final Class<?> udiCls = Class.forName(targets.userDeviceInfoClass, false, cl);
            int hooked = 0;

            final String setName = targets.udiSetCapacityMethod.isEmpty()
                    ? "setCapacityPercent" : targets.udiSetCapacityMethod;
            for (Method m : udiCls.getDeclaredMethods()) {
                if (!setName.equals(m.getName()) || m.getParameterCount() != 1
                        || m.getParameterTypes()[0] != int.class || m.getReturnType() != void.class) {
                    continue;
                }
                m.setAccessible(true);
                module.hook(m).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object res = chain.proceed();
                        try {
                            Object self = chain.getThisObject();
                            Object arg0 = chain.getArg(0);
                            int pct = arg0 instanceof Number ? ((Number) arg0).intValue() : -1;
                            int charging = -1;
                            if (self != null) {
                                Method gcs = findZeroArgMethod(self.getClass(), "getChargeStatus");
                                if (gcs != null) {
                                    Object chgObj = gcs.invoke(self);
                                    if (chgObj instanceof Number) {
                                        charging = ((Number) chgObj).intValue() > 0 ? 1 : 0;
                                    }
                                }
                            }
                            publish(readDeviceMac(self), pct, readStringField(self, "deviceMarketName"), charging);
                        } catch (Throwable ignored) {
                        }
                        return res;
                    }
                });
                hooked++;
            }

            final String getName = targets.udiGetCapacityMethod.isEmpty()
                    ? "getCapacityPercent" : targets.udiGetCapacityMethod;
            for (Method m : udiCls.getDeclaredMethods()) {
                if (!getName.equals(m.getName()) || m.getParameterCount() != 0 || m.getReturnType() != int.class) {
                    continue;
                }
                m.setAccessible(true);
                module.hook(m).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object res = chain.proceed();
                        try {
                            // 读取本地缓存不代表收到新电量，只补充设备型号。
                            Object self = chain.getThisObject();
                            String mac = WatchPolicy.normalize(readDeviceMac(self));
                            String model = readStringField(self, "deviceMarketName");
                            if (mac != null && model != null && !model.trim().isEmpty()) {
                                synchronized (LAST_PCT) {
                                    LAST_MODEL.put(mac, model.trim());
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        return res;
                    }
                });
                hooked++;
            }

            for (Method m : udiCls.getDeclaredMethods()) {
                if (!"setChargeStatus".equals(m.getName()) || m.getParameterCount() != 1
                        || m.getParameterTypes()[0] != int.class || m.getReturnType() != void.class) {
                    continue;
                }
                m.setAccessible(true);
                module.hook(m).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object res = chain.proceed();
                        try {
                            Object self = chain.getThisObject();
                            Object arg0 = chain.getArg(0);
                            int chg = arg0 instanceof Number ? (((Number) arg0).intValue() > 0 ? 1 : 0) : -1;
                            String rawMac = readDeviceMac(self);
                            String mac = WatchPolicy.normalize(rawMac);
                            String model = readStringField(self, "deviceMarketName");
                            int pct = -1;
                            if (self != null) {
                                Method gcp = findZeroArgMethod(self.getClass(), getName);
                                if (gcp != null) {
                                    Object pctObj = gcp.invoke(self);
                                    if (pctObj instanceof Number) {
                                        pct = ((Number) pctObj).intValue();
                                    }
                                }
                            }
                            if (pct < 0 && mac != null) {
                                synchronized (LAST_PCT) {
                                    Integer cached = LAST_PCT.get(mac);
                                    if (cached != null) {
                                        pct = cached;
                                    }
                                }
                            }
                            if (pct >= 0 && chg >= 0) {
                                publish(rawMac, pct, model, chg);
                            }
                        } catch (Throwable ignored) {
                        }
                        return res;
                    }
                });
                hooked++;
            }
            return hooked > 0;
        } catch (Throwable t) {
            Log.d(TAG, "hookUserDeviceInfo skipped: " + t.getMessage());
            return false;
        }
    }

    private static boolean isBluetoothLinkAlive(String normalizedMac) {
        try {
            Context ctx = WatchState.context();
            BluetoothManager bm = ctx != null
                    ? (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE)
                    : null;
            BluetoothAdapter adapter = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) {
                return true;
            }
            if (!adapter.isEnabled()) {
                return false;
            }
            String formattedMac = WatchState.formatMac(normalizedMac);
            if (formattedMac.isEmpty()) {
                return true;
            }
            BluetoothDevice dev = adapter.getRemoteDevice(formattedMac);
            Method isConn = BluetoothDevice.class.getMethod("isConnected");
            Object res = isConn.invoke(dev);
            if (Boolean.TRUE.equals(res)) {
                return true;
            }
            if (Boolean.FALSE.equals(res)) {
                if (bm != null) {
                    int[] profiles = new int[]{BluetoothProfile.GATT, BluetoothProfile.GATT_SERVER};
                    for (int profile : profiles) {
                        try {
                            List<BluetoothDevice> devs = bm.getConnectedDevices(profile);
                            if (devs != null) {
                                for (BluetoothDevice d : devs) {
                                    if (d != null && normalizedMac.equals(WatchPolicy.normalize(d.getAddress()))) {
                                        return true;
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
                return false;
            }
            return true;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static String currentMac() {
        if (!Targets.isCurrentConnected()) return null;
        Object id = Xp.callMethod(Targets.managerApi(), "getCurrentConnectId");
        String mac = id instanceof String ? WatchPolicy.normalize((String) id) : null;
        if (mac != null && !isBluetoothLinkAlive(mac)) {
            if (!mac.equals(sLastBtDisconnectLoggedMac)) {
                sLastBtDisconnectLoggedMac = mac;
                Xp.log(TAG, "WatchCard bt disconnected while OHealth reports connected mac=" + mac);
            }
            return null;
        }
        if (mac != null) {
            sLastBtDisconnectLoggedMac = null;
        }
        return mac;
    }

    private static void publish(String mac, int pct, String model, int charging) {
        mac = WatchPolicy.normalize(mac);
        if (mac == null || pct < 0 || pct > 100 || !mac.equals(currentMac())) {
            return;
        }
        long now = System.currentTimeMillis();
        boolean firstPublish;
        boolean chargingChanged;
        synchronized (LAST_PCT) {
            if (model != null && !model.trim().isEmpty()) {
                LAST_MODEL.put(mac, model.trim());
            }
            model = LAST_MODEL.get(mac);
            Integer last = LAST_PCT.get(mac);
            Long ts = LAST_TS.get(mac);
            Integer lastChg = LAST_CHARGING.get(mac);
            firstPublish = last == null;
            chargingChanged = (charging == 0 || charging == 1)
                    && (lastChg == null || lastChg != charging);
            if (!chargingChanged && last != null && last == pct && ts != null && now >= ts && now - ts < REPUBLISH_MS) {
                return;
            }
        }
        if (WatchState.publishBattery(mac, pct, model, charging)) {
            int effCharging = charging;
            synchronized (LAST_PCT) {
                LAST_PCT.put(mac, pct);
                LAST_TS.put(mac, now);
                if (charging == 0 || charging == 1) {
                    LAST_CHARGING.put(mac, charging);
                } else {
                    Integer cachedChg = LAST_CHARGING.get(mac);
                    if (cachedChg != null) {
                        effCharging = cachedChg;
                    }
                }
            }
            if (firstPublish || chargingChanged) {
                Xp.log(TAG, "WatchCard battery publish mac=" + mac + " pct=" + pct + " charging=" + effCharging);
            }
            if (chargingChanged) {
                WatchState.notifyStateChanged(null);
            }
        }
    }

    private static String readDeviceMac(Object obj) {
        String mac = readStringField(obj, "mac");
        return (mac != null && !mac.isEmpty()) ? mac : readStringField(obj, "bleMac");
    }

    private static String readStringField(Object obj, String name) {
        if (obj == null) {
            return null;
        }
        Class<?> c = obj.getClass();
        while (c != null && c != Object.class) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                Object v = f.get(obj);
                return v instanceof String ? (String) v : null;
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static Method findZeroArgMethod(Class<?> cls, String name) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            try {
                Method m = c.getDeclaredMethod(name);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    private static Method findStaticOneArgMethod(Class<?> cls, String name, Class<?> paramType) {
        try {
            Method m = cls.getDeclaredMethod(name, paramType);
            if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) return null;
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }
}

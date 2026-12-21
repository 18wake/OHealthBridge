/* Adapted from WatchBridge (酷安@无心者眠) for OHealthBridge. */
package dev.ohealth.bridge.watchcard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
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

import dev.ohealth.bridge.Config;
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
    private static final long REFRESH_COOLDOWN_MS = 30000L;
    private static final long LOW_BATTERY_POLL_MS = 12L * 60L * 1000L;
    private static final String LOW_BATTERY_CHANNEL_ID = "ohealth_watch_low_battery";
    private static final String LOW_BATTERY_CHANNEL_NAME = "手表低电量提醒";
    private static final int LOW_BATTERY_NOTIF_ID = 0x4F484254;
    private static final int LOW_BATTERY_REARM_DELTA = 5;

    private static final Map<String, Integer> LAST_PCT = new HashMap<>();
    private static final Map<String, String> LAST_MODEL = new HashMap<>();
    private static final Map<String, Long> LAST_TS = new HashMap<>();
    private static final Map<String, Integer> LAST_CHARGING = new HashMap<>();
    private static final Map<String, Boolean> LOW_BATTERY_ALERTED = new HashMap<>();
    private static volatile boolean sInstalled;
    private static volatile boolean sIsTransportProcess;
    private static volatile boolean sBtReceiverRegistered;
    private static volatile boolean sRefreshReceiverRegistered;
    private static volatile String sOnlineMac;
    private static volatile String sLastBtDisconnectLoggedMac;
    private static volatile WatchCardHealthDexResolver.Targets sTargets;
    private static volatile ClassLoader sAppCl;
    private static volatile Object sBatteryBizInstance;
    private static volatile Method sIsBatteryMethod;
    private static volatile boolean sBatteryIdProbed;
    private static volatile int sBatteryServiceId = -1;
    private static volatile int sBatteryCommandId = -1;
    private static volatile long sLastRefreshReqMs = 0L;
    private static volatile boolean sMacNullLogged;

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
        sTargets = targets;
        sAppCl = cl;

        int groups = 0;
        if (hookMessageReceived(module, cl, targets)) {
            groups++;
        }
        if (hookUserDeviceInfo(module, cl, targets)) {
            groups++;
        }
        if (processName != null && processName.endsWith(":transport")) {
            sIsTransportProcess = true;
            startHeartbeatLoop();
        }
        Xp.log(TAG, "HeytapBattery installed proc=" + processName
                + " groups=" + groups
                + " biz=" + targets.batteryBusinessClass
                + " batQuery=" + targets.batteryQueryClass + "#" + targets.batteryQueryMethod);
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
                    registerRefreshReceiver(handler);
                    runHeartbeatTick();
                } catch (Throwable ignored) {
                }
                handler.postDelayed(this, HEARTBEAT_MS);
            }
        };
        handler.postDelayed(periodicTick, 5000L);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                probeBatteryIds();
            }
        }, 5000L);
        Config cfg = Config.get();
        if (cfg.enabled && cfg.watchLowBattery) {
            final Runnable lowBatPollTick = new Runnable() {
                @Override
                public void run() {
                    try {
                        requestWatchBattery("low-battery-poll");
                    } catch (Throwable ignored) {
                    }
                    handler.postDelayed(this, LOW_BATTERY_POLL_MS);
                }
            };
            handler.postDelayed(lowBatPollTick, 15000L);
            Xp.log(TAG, "WatchCard low-battery 12m polling armed threshold=" + cfg.watchLowBatteryThreshold);
        }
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

    private static void registerRefreshReceiver(final Handler handler) {
        if (sRefreshReceiverRegistered) {
            return;
        }
        Context ctx = WatchState.context();
        if (ctx == null) {
            return;
        }
        Context appCtx = ctx.getApplicationContext();
        Context target = appCtx != null ? appCtx : ctx;
        synchronized (HeytapBattery.class) {
            if (sRefreshReceiverRegistered) {
                return;
            }
            try {
                IntentFilter filter = new IntentFilter(WatchState.ACTION_REFRESH_BATTERY);
                BroadcastReceiver receiver = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        handler.post(new Runnable() {
                            @Override
                            public void run() {
                                requestWatchBattery("milink-query");
                            }
                        });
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
                sRefreshReceiverRegistered = true;
            } catch (Throwable ignored) {
            }
        }
    }

    private static void probeBatteryIds() {
        if (sBatteryIdProbed || (sBatteryServiceId > 0 && sBatteryCommandId > 0) || sIsBatteryMethod == null) {
            return;
        }
        sBatteryIdProbed = true;
        int[][] ranges = new int[][]{new int[]{1, 64}, new int[]{256, 300}};
        for (int[] range : ranges) {
            for (int svc = range[0]; svc <= range[1]; svc++) {
                for (int cmd = 1; cmd <= 128; cmd++) {
                    try {
                        Object ev = FindWatchDispatcher.newEvent(svc, cmd, new byte[0]);
                        if (Boolean.TRUE.equals(sIsBatteryMethod.invoke(null, ev))) {
                            sBatteryServiceId = svc;
                            sBatteryCommandId = cmd;
                            Xp.log(TAG, "WatchCard probed battery svc=" + svc + " cmd=" + cmd);
                            return;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    private static void requestWatchBattery(String source) {
        probeBatteryIds();
        long now = System.currentTimeMillis();
        if (sLastRefreshReqMs > 0L && now >= sLastRefreshReqMs && now - sLastRefreshReqMs < REFRESH_COOLDOWN_MS) {
            return;
        }
        String mac = currentMac();
        if (mac == null) {
            if (!sMacNullLogged) {
                sMacNullLogged = true;
                Xp.log(TAG, "WatchCard battery refresh skipped src=" + source
                        + " mac=null connected=" + Targets.isCurrentConnected());
            }
            return;
        }
        sMacNullLogged = false;
        sLastRefreshReqMs = now;
        String rawConnectId = rawConnectId();
        if (rawConnectId == null || rawConnectId.isEmpty()) {
            rawConnectId = WatchState.formatMac(mac);
        }
        WatchCardHealthDexResolver.Targets targets = sTargets;
        // Priority 1: BatteryBusiness request method (supports 2-arg (String, callback), 0-arg, 1-arg (String))
        if (targets != null && !targets.batteryBusinessClass.isEmpty() && !targets.batteryRequestMethod.isEmpty()) {
            Class<?> bizCls = null;
            Object biz = sBatteryBizInstance;
            if (biz != null) {
                bizCls = biz.getClass();
            } else if (sAppCl != null) {
                try {
                    bizCls = Class.forName(targets.batteryBusinessClass, false, sAppCl);
                } catch (Throwable t) {
                    Xp.log(TAG, "WatchCard battery biz class load failed: " + t.getClass().getSimpleName());
                }
            }
            if (bizCls != null) {
                int arity = invokeBatteryQueryMethodArity(bizCls, targets.batteryRequestMethod, rawConnectId, biz);
                if (arity >= 0) {
                    return;
                }
            }
        }
        // Priority 2: Separate batteryQueryClass#batteryQueryMethod (if distinct from Priority 1)
        if (targets != null && !targets.batteryQueryClass.isEmpty()
                && !targets.batteryQueryMethod.isEmpty() && sAppCl != null) {
            boolean sameAsBiz = targets.batteryQueryClass.equals(targets.batteryBusinessClass)
                    && targets.batteryQueryMethod.equals(targets.batteryRequestMethod);
            if (!sameAsBiz) {
                try {
                    Class<?> qCls = Class.forName(targets.batteryQueryClass, false, sAppCl);
                    int arity = invokeBatteryQueryMethodArity(qCls, targets.batteryQueryMethod, rawConnectId, null);
                    if (arity >= 0) {
                        return;
                    }
                } catch (Throwable t) {
                    Xp.log(TAG, "WatchCard battery query invoke failed: " + t.getClass().getSimpleName());
                }
            }
        }
        // Priority 3: Raw MessageEvent with probed/captured (svc, cmd)
        int svc = sBatteryServiceId;
        int cmd = sBatteryCommandId;
        if (svc > 0 && cmd > 0) {
            FindWatchDispatcher.sendRawEvent(svc, cmd, new byte[0]);
        } else {
            Xp.log(TAG, "WatchCard battery refresh skipped src=" + source + " no biz/svc");
        }
    }

    private static Method findOneArgMethod(Class<?> cls, String name, Class<?> paramType) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            try {
                Method m = c.getDeclaredMethod(name, paramType);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
                c = c.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static synchronized void runHeartbeatTick() {
        String current = currentMac();
        WatchState.invalidateCache();
        WatchState.BatterySnapshot snap = WatchState.readBatterySnapshot(WatchState.context());
        long now = System.currentTimeMillis();
        if (current != null) {
            // 快照缺失、切表或读取失败不代表蓝牙断开。
            if (!WatchPolicy.canRenew(current, snap.mac, snap.percent, snap.ts, now)) return;
            long age = now - snap.ts;
            if (age >= 45000L && !WatchState.renewBattery(snap)) return;
            if (age > WatchPolicy.ONLINE_MAX_AGE_MS || !current.equals(sOnlineMac)) {
                WatchState.notifyStateChanged(null);
            }
            sOnlineMac = current;
            checkWatchLowBattery(current, snap.percent, snap.model, snap.charging ? 1 : 0);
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
            Xp.log(TAG, "WatchCard hookMessageReceived skip: biz/method empty");
            return false;
        }
        try {
            final Class<?> bizCls = Class.forName(targets.batteryBusinessClass, false, cl);
            final Class<?> infoCls = targets.batteryInfoClass.isEmpty() ? null
                    : Class.forName(targets.batteryInfoClass, false, cl);
            if (infoCls == null || targets.batteryGetPercentMethod.isEmpty()) {
                Xp.log(TAG, "WatchCard hookMessageReceived skip: infoCls=" + (infoCls != null)
                        + " getPct=" + targets.batteryGetPercentMethod);
                return false;
            }

            Class<?> eventCls = Class.forName(targets.messageEventClass, false, cl);
            Method resolvedIsBat = null;
            if (!targets.eventExtClass.isEmpty() && !targets.isBatteryMethod.isEmpty()) {
                try {
                    Class<?> extCls = Class.forName(targets.eventExtClass, false, cl);
                    Method m = findStaticOneArgMethod(extCls, targets.isBatteryMethod, eventCls);
                    if (m != null && m.getReturnType() == boolean.class) {
                        resolvedIsBat = m;
                    }
                } catch (Throwable ignored) {
                }
            }
            final Method isBatM = resolvedIsBat;
            Method resolvedParseFrom = null;
            if (!targets.batteryParseFromMethod.isEmpty()) {
                resolvedParseFrom = findStaticOneArgMethod(infoCls, targets.batteryParseFromMethod, byte[].class);
                if (resolvedParseFrom != null && resolvedParseFrom.getReturnType() != infoCls) {
                    resolvedParseFrom = null;
                }
            }
            if (resolvedParseFrom == null) {
                for (Method dm : infoCls.getDeclaredMethods()) {
                    if (java.lang.reflect.Modifier.isStatic(dm.getModifiers())
                            && dm.getParameterCount() == 1
                            && dm.getParameterTypes()[0] == byte[].class
                            && dm.getReturnType() == infoCls) {
                        dm.setAccessible(true);
                        resolvedParseFrom = dm;
                        break;
                    }
                }
            }
            final Method parseFromM = resolvedParseFrom;
            final Method getPctM = findZeroArgMethod(infoCls, targets.batteryGetPercentMethod);
            final Method getChargingM = findZeroArgMethod(infoCls, "getIsCharging");
            if (parseFromM == null || getPctM == null || getPctM.getReturnType() != int.class) {
                Xp.log(TAG, "WatchCard hookMessageReceived skip: parseFrom="
                        + (parseFromM != null ? parseFromM.getName() : "null")
                        + " getPct=" + (getPctM != null ? getPctM.getName() : "null")
                        + " ret=" + (getPctM != null ? getPctM.getReturnType().getSimpleName() : "null"));
                return false;
            }
            if (isBatM != null) {
                sIsBatteryMethod = isBatM;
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
                            Object self = chain.getThisObject();
                            if (self != null) {
                                sBatteryBizInstance = self;
                            }
                            Object arg0 = chain.getArg(0);
                            Object event = chain.getArg(1);
                            if (arg0 instanceof String && event != null) {
                                int evSvc = -1;
                                int evCmd = -1;
                                try {
                                    Method gSvc = findZeroArgMethod(event.getClass(), "getServiceId");
                                    Method gCmd = findZeroArgMethod(event.getClass(), "getCommandId");
                                    if (gSvc != null && gCmd != null) {
                                        Object svcObj = gSvc.invoke(event);
                                        Object cmdObj = gCmd.invoke(event);
                                        if (svcObj instanceof Number && cmdObj instanceof Number) {
                                            evSvc = ((Number) svcObj).intValue();
                                            evCmd = ((Number) cmdObj).intValue();
                                        }
                                    }
                                } catch (Throwable ignored) {
                                }
                                boolean isBat;
                                if (isBatM != null && isBatM.getReturnType() == boolean.class) {
                                    isBat = Boolean.TRUE.equals(isBatM.invoke(null, event));
                                } else {
                                    isBat = (evSvc == 1 && (evCmd == 8 || evCmd == 147));
                                }
                                if (isBat) {
                                    Method gd = findZeroArgMethod(event.getClass(), getDataName);
                                    Object data = gd != null ? gd.invoke(event) : null;
                                    if (data instanceof byte[] && ((byte[]) data).length > 0) {
                                        byte[] payload = (byte[]) data;
                                        Object info = parseFromM.invoke(null, payload);
                                        Object pctObj = info != null ? getPctM.invoke(info) : null;
                                        int pct = pctObj instanceof Number ? ((Number) pctObj).intValue() : -1;
                                        if (pct >= 0 && pct <= 100) {
                                            if (evSvc > 0 && evCmd > 0
                                                    && (sBatteryServiceId != evSvc || sBatteryCommandId != evCmd)) {
                                                sBatteryServiceId = evSvc;
                                                sBatteryCommandId = evCmd;
                                            }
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
                            }
                        } catch (Throwable ignored) {
                        }
                        return res;
                    }
                });
                hooked++;
            }
            if (hooked > 0) {
                return true;
            }
            Xp.log(TAG, "WatchCard hookMessageReceived skip: no matching method "
                    + targets.batteryBusinessClass + "#" + targets.batteryOnMessageMethod);
            return false;
        } catch (Throwable t) {
            Xp.log(TAG, "WatchCard hookMessageReceived skip: " + t.getClass().getSimpleName()
                    + " " + t.getMessage());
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

    private static String rawConnectId() {
        try {
            Object id = Xp.callMethod(Targets.managerApi(), "getCurrentConnectId");
            if (id instanceof String) {
                String s = (String) id;
                if (!s.isEmpty()) {
                    return s;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String currentMac() {
        if (!Targets.isCurrentConnected()) return null;
        String id = rawConnectId();
        String mac = id != null ? WatchPolicy.normalize(id) : null;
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
        boolean pctChanged;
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
            pctChanged = (last == null || last != pct);
            chargingChanged = (charging == 0 || charging == 1)
                    && (lastChg == null || lastChg != charging);
            if (!chargingChanged && !pctChanged && ts != null && now >= ts && now - ts < REPUBLISH_MS) {
                checkWatchLowBattery(mac, pct, model, charging >= 0 ? charging : (lastChg != null ? lastChg : -1));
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
            if (firstPublish || chargingChanged || pctChanged) {
                Xp.log(TAG, "WatchCard battery publish mac=" + mac + " pct=" + pct + " charging=" + effCharging);
            }
            if (pctChanged || chargingChanged) {
                WatchState.notifyStateChanged(null);
            }
            checkWatchLowBattery(mac, pct, model, effCharging);
        }
    }

    private static int invokeBatteryQueryMethodArity(Class<?> qCls, String name, String rawConnectId,
                                                     Object preferredReceiver) {
        Method m2 = findTwoArgStringObjectMethod(qCls, name);
        Method m0 = m2 == null ? findZeroArgMethod(qCls, name) : null;
        Method m1 = (m2 == null && m0 == null) ? findOneArgMethod(qCls, name, String.class) : null;
        Method target = m2 != null ? m2 : (m0 != null ? m0 : m1);
        if (target == null) {
            return -1;
        }
        boolean isStatic = java.lang.reflect.Modifier.isStatic(target.getModifiers());
        Object receiver = isStatic ? null : (preferredReceiver != null ? preferredReceiver : resolveQueryReceiver(qCls));
        if (!isStatic && receiver == null) {
            return -1;
        }
        try {
            if (m2 != null) {
                m2.invoke(receiver, rawConnectId, null);
                return 2;
            }
            if (m0 != null) {
                m0.invoke(receiver);
                return 0;
            }
            m1.invoke(receiver, rawConnectId);
            return 1;
        } catch (Throwable t) {
            Xp.log(TAG, "WatchCard query#invoke failed: " + t.getClass().getSimpleName());
            return -1;
        }
    }

    private static Method findTwoArgStringObjectMethod(Class<?> cls, String name) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            for (Method m : c.getDeclaredMethods()) {
                if (!name.equals(m.getName())) {
                    continue;
                }
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length == 2 && pts[0] == String.class && !pts[1].isPrimitive()) {
                    m.setAccessible(true);
                    return m;
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static Object resolveQueryReceiver(Class<?> qCls) {
        String[] fieldNames = new String[]{"INSTANCE", "a", "sInstance"};
        for (String fn : fieldNames) {
            try {
                Field f = qCls.getDeclaredField(fn);
                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                Object v = f.get(null);
                if (v != null && qCls.isInstance(v)) {
                    return v;
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            Method gi = qCls.getDeclaredMethod("getInstance");
            if (java.lang.reflect.Modifier.isStatic(gi.getModifiers())) {
                gi.setAccessible(true);
                Object v = gi.invoke(null);
                if (v != null && qCls.isInstance(v)) {
                    return v;
                }
            }
        } catch (Throwable ignored) {
        }
        Object[] hosts = new Object[]{Targets.managerApi(), null};
        try {
            Field dpF = Targets.dmHolderClass().getDeclaredField("devicePrimary");
            dpF.setAccessible(true);
            hosts[1] = dpF.get(null);
        } catch (Throwable ignored) {
        }
        for (Object host : hosts) {
            if (host == null) continue;
            for (Class<?> c = host.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(host);
                        if (v != null && qCls.isInstance(v)) {
                            return v;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return null;
    }

    private static void checkWatchLowBattery(String mac, int pct, String model, int charging) {
        Config cfg = Config.get();
        if (!cfg.enabled || !cfg.watchLowBattery) {
            return;
        }
        int threshold = cfg.watchLowBatteryThreshold;
        if (charging == 1 || pct >= threshold + LOW_BATTERY_REARM_DELTA) {
            boolean wasAlerted;
            synchronized (LOW_BATTERY_ALERTED) {
                wasAlerted = Boolean.TRUE.equals(LOW_BATTERY_ALERTED.remove(mac));
            }
            if (charging == 1 && wasAlerted) {
                try {
                    Context ctx = WatchState.context();
                    NotificationManager nm = ctx == null ? null
                            : (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
                    if (nm != null) {
                        nm.cancel(LOW_BATTERY_NOTIF_ID);
                    }
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        if (pct <= threshold && charging != 1) {
            synchronized (LOW_BATTERY_ALERTED) {
                if (Boolean.TRUE.equals(LOW_BATTERY_ALERTED.get(mac))) {
                    return;
                }
                LOW_BATTERY_ALERTED.put(mac, Boolean.TRUE);
            }
            postLowBatteryNotification(mac, pct, model, threshold);
        }
    }

    private static void postLowBatteryNotification(String mac, int pct, String model, int threshold) {
        try {
            Context ctx = WatchState.context();
            if (ctx == null) {
                return;
            }
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(
                        LOW_BATTERY_CHANNEL_ID, LOW_BATTERY_CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("手表电量低于自定义阈值时提醒");
                nm.createNotificationChannel(ch);
            }
            String deviceName = (model != null && !model.trim().isEmpty()) ? model.trim() : "OPPO 手表";
            String title = "手表电量低（" + pct + "%）";
            String body = deviceName + " 剩余电量 " + pct + "%（≤ " + threshold + "%），请及时充电";
            Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx, LOW_BATTERY_CHANNEL_ID)
                    : new Notification.Builder(ctx);
            nb.setSmallIcon(ctx.getApplicationInfo().icon)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(new Notification.BigTextStyle().bigText(body))
                    .setAutoCancel(true);
            try {
                Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(Config.TARGET_PKG);
                if (launch != null) {
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        flags |= PendingIntent.FLAG_IMMUTABLE;
                    }
                    nb.setContentIntent(PendingIntent.getActivity(ctx, LOW_BATTERY_NOTIF_ID, launch, flags));
                }
            } catch (Throwable ignored) {
            }
            nm.notify(LOW_BATTERY_NOTIF_ID, nb.build());
            Xp.log(TAG, "WatchCard low battery notified mac=" + mac + " pct=" + pct + " threshold=" + threshold);
        } catch (Throwable t) {
            Xp.log(TAG, "WatchCard low battery notify failed: " + t.getClass().getSimpleName());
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

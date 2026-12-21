/* Adapted from WatchBridge (酷安@无心者眠) for OHealthBridge. */
package dev.ohealth.bridge.watchcard;

import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.TextView;

import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import dev.ohealth.bridge.Config;
import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 让 OPPO 手表在小米「融合设备中心」出现健康类目卡片（集成自 WatchBridge，致谢：酷安@无心者眠）。
 *
 * <p>所有 {@code com.milink.service} 内部混淆类、方法、字段均通过 {@link MilinkDexResolver}
 * 的结构化/调用图扫描动态定位，不在代码中硬编码任何混淆类名或资源字面量 ID。
 */
public final class MilinkWatchCard {

    private static final String TAG = "OHealthBridge.WatchCard";
    private static final String AUTHORITY = "com.milink.service.device";
    private static final String CATEGORY_HEALTH = "health";
    private static final String DEVICE_TYPE_WATCH = "watch";

    private static final Uri DEVICE_URI = Uri.parse("content://" + AUTHORITY + "/device");
    private static final Uri HEALTH_URI = Uri.parse("content://" + AUTHORITY + "/category/health");

    private static final Set<String> INT_COLUMNS = new HashSet<>(Arrays.asList("state", "priority", "serialNum"));
    private static final Set<String> LONG_COLUMNS = new HashSet<>(Arrays.asList("updateTime", "pinTime"));

    private static final long SYNC_THROTTLE_MS = 2000L;
    private static final long PERIODIC_SYNC_MS = 15000L;
    private static final long BATTERY_REFRESH_COOLDOWN_MS = 30000L;
    private static volatile long sLastBatteryRefreshMs = 0L;
    private static volatile boolean sReadingHealth;
    private static final Runnable QUERY_SYNC = new Runnable() {
        @Override
        public void run() {
            syncCard("health-query");
        }
    };

    private static volatile boolean sInstalled;
    private static volatile Context sAppContext;
    private static volatile String sBatteryText = "0";
    private static volatile long sLastSyncMs = 0L;
    private static volatile String sLastCardId;
    private static volatile boolean sSeeded;
    private static volatile boolean sOnline;
    private static volatile boolean sClickHookInstalled;
    private static volatile boolean sStateReceiverRegistered;
    private static int sSeedAttempts;

    private static volatile Method sSetCurStatus;
    private static volatile Object sStatusNormal;
    private static volatile Object sStatusSuccess;
    private static volatile Field sDeviceInfoField;
    private static volatile Field sStatusField;
    private static final long RING_TIMEOUT_MS = 180000L;
    private static final WeakHashMap<Object, Boolean> sRingingViews = new WeakHashMap<>();
    private static final WeakHashMap<Object, Long> sRingingTs = new WeakHashMap<>();
    private static volatile long sLastClickHandledTs = 0L;
    private static final WeakHashMap<Object, String> sActiveWatchViews = new WeakHashMap<>();
    private static volatile Class<?> sBatteryInfoClass;
    private static final WeakHashMap<View, String> sActiveBatteryViews = new WeakHashMap<>();
    private static volatile boolean sForcingNormal;
    private static volatile boolean sBatteryCharging;
    private static volatile Method sMlSetBattery;
    private static final ThreadLocal<Boolean> sRedirectMoreToOHealth = new ThreadLocal<>();

    private static Handler sBg;
    private static ClassLoader sLoader;
    private static MilinkDexResolver.Targets sTargets;

    private MilinkWatchCard() {
    }

    public static synchronized void install(final XposedModule module, final ClassLoader cl,
                                            final ApplicationInfo appInfo, final String processName) {
        if (sInstalled || module == null || cl == null) {
            return;
        }
        sInstalled = true;
        sLoader = cl;
        sTargets = MilinkDexResolver.resolve(module, appInfo);

        HandlerThread ht = new HandlerThread("OHealth-WatchCard");
        ht.setDaemon(true);
        ht.start();
        sBg = new Handler(ht.getLooper());

        installKeepAliveHooks(module);
        installFindDeviceHooks(module);
        installCardClickHook(module);
        installWatchMoreClickHook(module);
        installWatchBatteryChargeHook(module);
        installWatchIconHook(module);
        installSeedTriggers(module);

        sBg.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    syncCard("init");
                } catch (Throwable ignored) {
                }
            }
        }, 1500L);

        sBg.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    syncCard("periodic");
                } catch (Throwable ignored) {
                }
                if (sBg != null) {
                    sBg.postDelayed(this, PERIODIC_SYNC_MS);
                }
            }
        }, PERIODIC_SYNC_MS);

        Log.i(TAG, "MilinkWatchCard installed proc=" + processName);
    }

    private static void installSeedTriggers(XposedModule module) {
        if (!sTargets.providerClass.isEmpty()) {
            try {
                Class<?> providerCls = Class.forName(sTargets.providerClass, false, sLoader);
                Method onCreate = providerCls.getDeclaredMethod("onCreate");
                onCreate.setAccessible(true);
                module.hook(onCreate).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object res = chain.proceed();
                        try {
                            Object provider = chain.getThisObject();
                            if (provider != null) {
                                Method getCtx = provider.getClass().getMethod("getContext");
                                Object ctx = getCtx.invoke(provider);
                                if (ctx instanceof Context) {
                                    Context ac = ((Context) ctx).getApplicationContext();
                                    sAppContext = ac != null ? ac : (Context) ctx;
                                    sBg.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            syncCard("provider-onCreate");
                                        }
                                    });
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        return res;
                    }
                });
            } catch (Throwable t) {
                Log.d(TAG, "hook provider.onCreate skipped: " + t.getMessage());
            }
        }

        if (!sTargets.queryCategoryClass.isEmpty() && !sTargets.queryCategoryMethod.isEmpty()) {
            try {
                Class<?> queryCls = Class.forName(sTargets.queryCategoryClass, false, sLoader);
                Method query = queryCls.getDeclaredMethod(sTargets.queryCategoryMethod,
                        Uri.class, String[].class, String.class, String[].class, String.class);
                query.setAccessible(true);
                module.hook(query).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object u = chain.getArg(0);
                        if (HEALTH_URI.equals(u) && WatchPolicy.allowQuerySync(sReadingHealth,
                                SystemClock.elapsedRealtime(), sLastSyncMs, SYNC_THROTTLE_MS)) {
                            if (sAppContext == null) sAppContext = WatchState.context();
                            sBg.removeCallbacks(QUERY_SYNC);
                            sBg.post(QUERY_SYNC);
                        }
                        return chain.proceed();
                    }
                });
            } catch (Throwable t) {
                Log.d(TAG, "hook queryCategory skipped: " + t.getMessage());
            }
        }
    }

    private static void registerStateReceiver(Context ctx) {
        if (sStateReceiverRegistered || ctx == null) {
            return;
        }
        synchronized (MilinkWatchCard.class) {
            if (sStateReceiverRegistered) {
                return;
            }
            try {
                Context appCtx = ctx.getApplicationContext();
                Context target = appCtx != null ? appCtx : ctx;
                IntentFilter filter = new IntentFilter(WatchState.ACTION_STATE_CHANGED);
                BroadcastReceiver receiver = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        WatchState.invalidateCache();
                        if (sBg != null) {
                            sBg.post(new Runnable() {
                                @Override
                                public void run() {
                                    syncCard("state-changed");
                                }
                            });
                        }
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
                sStateReceiverRegistered = true;
            } catch (Throwable ignored) {
            }
        }
    }

    private static synchronized void syncCard(String reason) {
        Context ctx = sAppContext != null ? sAppContext : WatchState.context();
        if (ctx == null) {
            return;
        }
        sAppContext = ctx;
        registerStateReceiver(ctx);
        ContentResolver resolver = ctx.getContentResolver();

        long now = SystemClock.elapsedRealtime();
        if ("health-query".equals(reason)
                && !WatchPolicy.allowQuerySync(sReadingHealth, now, sLastSyncMs, SYNC_THROTTLE_MS)) return;
        sLastSyncMs = now;
        WatchState.BatterySnapshot snap = WatchState.readBatterySnapshot(ctx);
        int pct = snap.percent;
        String normMac = WatchPolicy.normalize(snap.mac);

        String prevBatteryText = sBatteryText;
        int prevPct = parsePercent(prevBatteryText);
        String text = pct >= 0 ? String.valueOf(pct) : "0";
        String column = pct >= 0
                ? "[" + String.format(Locale.US, "%.2f", pct / 100.0) + "]"
                : "[0.00]";
        sBatteryText = text;

        // 电量报文超时或未连上手表：立即撤除手表卡，避免设备中心留下幽灵卡
        if (!WatchPolicy.online(normMac, snap.mac, pct, snap.ts, System.currentTimeMillis())) {
            sOnline = false;
            sBatteryCharging = false;
            synchronized (sRingingViews) {
                sRingingViews.clear();
                sRingingTs.clear();
            }
            synchronized (sActiveWatchViews) {
                sActiveWatchViews.clear();
            }
            synchronized (sActiveBatteryViews) {
                sActiveBatteryViews.clear();
            }
            boolean deletedAny = false;
            String targetId = sLastCardId;
            if (isOurId(targetId)) {
                try {
                    if (resolver.delete(Uri.withAppendedPath(DEVICE_URI, targetId), null, null) > 0) {
                        deletedAny = true;
                    }
                } catch (Throwable ignored) {
                }
            }
            for (Map<String, String> row : readHealthRows(resolver)) {
                String rId = row.get("id");
                if (isOurId(rId) && !rId.equals(targetId)) {
                    try {
                        if (resolver.delete(Uri.withAppendedPath(DEVICE_URI, rId), null, null) > 0) {
                            deletedAny = true;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (deletedAny || sSeeded) {
                try {
                    resolver.notifyChange(HEALTH_URI, null);
                    resolver.notifyChange(DEVICE_URI, null);
                } catch (Throwable ignored) {
                }
                Log.i(TAG, "watch offline -> removed card id=" + targetId
                        + " deleted=" + deletedAny + " reason=" + reason);
            }
            sLastCardId = null;
            sSeeded = false;
            sSeedAttempts = 0;
            return;
        }
        sOnline = true;
        boolean prevCharging = sBatteryCharging;
        sBatteryCharging = snap.charging;

        final String cardId = WatchPolicy.CARD_PREFIX + normMac.toLowerCase(Locale.US);
        boolean switched = !cardId.equals(sLastCardId);
        sLastCardId = cardId;
        if (switched || prevCharging != sBatteryCharging || !text.equals(prevBatteryText)) {
            refreshWatchViewsBattery(cardId, prevPct, pct);
        }
        final String watchTitle = !snap.model.isEmpty() ? snap.model : "OPPO Watch";
        final String formattedMac = WatchState.formatMac(normMac);
        final String privateData = buildWatchPrivateData(watchTitle);

        List<Map<String, String>> rows = readHealthRows(resolver);
        Map<String, String> ours = null;
        boolean removed = false;
        for (Map<String, String> r : rows) {
            String id = r.get("id");
            if (cardId.equals(id)) {
                ours = r;
            } else if (WatchPolicy.staleCard(id, cardId)) {
                try {
                    removed |= resolver.delete(Uri.withAppendedPath(DEVICE_URI, id), null, null) > 0;
                } catch (Throwable t) {
                    Log.w(TAG, "remove old watch card failed", t);
                }
            }
        }
        if (removed) {
            try {
                resolver.notifyChange(HEALTH_URI, null);
                resolver.notifyChange(DEVICE_URI, null);
            } catch (Throwable t) {
                Log.w(TAG, "notify watch removal failed", t);
            }
        }
        if (ours != null && watchTitle.equals(ours.get("title"))
                && column.equals(ours.get("battery"))
                && DEVICE_TYPE_WATCH.equals(ours.get("deviceType"))
                && isWatchShape(ours.get("privateData"))) {
            sSeeded = true;
            return;
        }

        ContentValues cv = new ContentValues();
        Map<String, String> template = null;
        for (Map<String, String> r : rows) {
            String rId = r.get("id");
            if (isOurId(rId)) {
                continue;
            }
            String dt = r.get("deviceType");
            if ("watch".equals(dt) || "band".equals(dt) || "appleWatch".equals(dt)) {
                template = r;
                break;
            }
        }
        if (template == null) {
            for (Map<String, String> r : rows) {
                if (!isOurId(r.get("id"))) {
                    template = r;
                    break;
                }
            }
        }
        if (template != null) {
            for (Map.Entry<String, String> e : template.entrySet()) {
                putColumn(cv, e.getKey(), e.getValue());
            }
        } else {
            cv.put("accountId", "");
            cv.put("ssid", "");
            cv.put("localAccountId", "");
            cv.put("homeId", "");
            cv.put("ownerId", "");
            cv.put("priority", 0);
            cv.put("pinTime", 0L);
            cv.put("pinIcon", "");
            cv.put("serialNum", 0);
        }

        cv.put("id", cardId);
        cv.put("category", CATEGORY_HEALTH);
        cv.put("deviceType", DEVICE_TYPE_WATCH);
        cv.put("title", watchTitle);
        cv.put("subtitle", "");
        cv.put("mac", formattedMac);
        cv.put("battery", column);
        int watchIconRes = resolveWatchDrawableId(ctx);
        if (watchIconRes != 0) {
            cv.put("icon", "{\"t\":1,\"d\":{\"pkg\":\"com.milink.service\",\"id\":" + watchIconRes + "}}");
        }
        cv.put("privateData", privateData);
        cv.put("state", 1);
        cv.put("updateTime", System.currentTimeMillis());

        if (!WatchState.claimSeed(ctx, cardId, 1500L)) {
            return;
        }

        try {
            resolver.delete(Uri.withAppendedPath(DEVICE_URI, cardId), null, null);
        } catch (Throwable ignored) {
        }

        int inserted = 0;
        try {
            inserted = resolver.bulkInsert(DEVICE_URI, new ContentValues[]{cv});
        } catch (Throwable t) {
            Log.w(TAG, "bulkInsert /device failed: " + t.getMessage());
        }
        Log.i(TAG, "bulkInsert /device result=" + inserted + " id=" + cardId
                + " title=" + watchTitle + " pct=" + pct);

        if (inserted > 0) {
            sSeeded = true;
            sSeedAttempts = 0;
            try {
                resolver.notifyChange(HEALTH_URI, null);
            } catch (Throwable ignored) {
            }
        } else if (++sSeedAttempts < 6) {
            sBg.postDelayed(new Runnable() {
                @Override
                public void run() {
                    syncCard("retry");
                }
            }, 5000L);
        }
    }

    private static String buildWatchPrivateData(String model) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("isSupportStopFind", true);
            obj.put("width", 466);
            obj.put("height", 466);
            obj.put("radius", 233);
            obj.put("model", model);
            return obj.toString();
        } catch (Throwable ignored) {
            return "{\"isSupportStopFind\":true,\"width\":466,\"height\":466,\"radius\":233}";
        }
    }

    private static int resolveWatchDrawableId(Context ctx) {
        if (ctx == null) {
            return 0;
        }
        try {
            return ctx.getResources().getIdentifier("circulate_device_watch", "drawable", "com.milink.service");
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static List<Map<String, String>> readHealthRows(ContentResolver resolver) {
        List<Map<String, String>> rows = new ArrayList<>();
        Cursor c = null;
        sReadingHealth = true;
        try {
            c = resolver.query(HEALTH_URI, null, null, null, null);
        } catch (Throwable ignored) {
        } finally {
            sReadingHealth = false;
        }
        if (c == null) {
            return rows;
        }
        try {
            String[] cols = c.getColumnNames();
            while (c.moveToNext()) {
                Map<String, String> row = new LinkedHashMap<>();
                for (int i = 0; i < cols.length; i++) {
                    String v = null;
                    try {
                        switch (c.getType(i)) {
                            case Cursor.FIELD_TYPE_INTEGER:
                                v = String.valueOf(c.getLong(i));
                                break;
                            case Cursor.FIELD_TYPE_FLOAT:
                                v = String.valueOf(c.getDouble(i));
                                break;
                            case Cursor.FIELD_TYPE_STRING:
                                v = c.getString(i);
                                break;
                            default:
                                v = null;
                                break;
                        }
                    } catch (Throwable ignored) {
                    }
                    row.put(cols[i], v);
                }
                rows.add(row);
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                c.close();
            } catch (Throwable ignored) {
            }
        }
        return rows;
    }

    private static void putColumn(ContentValues cv, String key, String value) {
        if (value == null) {
            cv.putNull(key);
            return;
        }
        if (INT_COLUMNS.contains(key)) {
            try {
                cv.put(key, Integer.parseInt(value));
            } catch (Throwable ignored) {
                cv.put(key, 0);
            }
        } else if (LONG_COLUMNS.contains(key)) {
            try {
                cv.put(key, Long.parseLong(value));
            } catch (Throwable ignored) {
                cv.put(key, 0L);
            }
        } else {
            cv.put(key, value);
        }
    }

    private static void installKeepAliveHooks(XposedModule module) {
        if (!sTargets.sportsClientClass.isEmpty()) {
            installIdGuard(module, sTargets.sportsClientClass, sTargets.isDeviceConnectedMethod, Boolean.TRUE);
            installIdGuard(module, sTargets.sportsClientClass, sTargets.checkConnectStatusMethod, 1);
            installIdGuardDynamic(module, sTargets.sportsClientClass, sTargets.getDeviceBatteryMethod);
        }

        for (MilinkDexResolver.MethodRef ref : sTargets.managerConnectMethods) {
            installIdGuard(module, ref.className, ref.methodName, 1);
        }
        for (MilinkDexResolver.MethodRef ref : sTargets.managerBatteryStringMethods) {
            installIdGuardDynamic(module, ref.className, ref.methodName);
        }
        for (MilinkDexResolver.MethodRef ref : sTargets.panelBatteryInfoMethods) {
            installPanelBatteryGuard(module, ref.className, ref.methodName);
        }

        if (!sTargets.deviceDeleteClass.isEmpty() && !sTargets.deviceDeleteMethod.isEmpty()) {
            try {
                Class<?> delCls = Class.forName(sTargets.deviceDeleteClass, false, sLoader);
                Method delM = delCls.getDeclaredMethod(sTargets.deviceDeleteMethod,
                        ContentResolver.class, String.class);
                delM.setAccessible(true);
                module.hook(delM).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object id = chain.getArg(1);
                        if (sOnline && id instanceof String && isOurId((String) id)) {
                            return Boolean.TRUE;
                        }
                        return chain.proceed();
                    }
                });
            } catch (Throwable t) {
                Log.d(TAG, "hook deviceDelete skipped: " + t.getMessage());
            }
        }
    }

    private static void installIdGuard(final XposedModule module, String className,
                                       String methodName, final Object forced) {
        if (className.isEmpty() || methodName.isEmpty()) {
            return;
        }
        try {
            Class<?> cls = Class.forName(className, false, sLoader);
            for (final Method m : cls.getDeclaredMethods()) {
                if (!methodName.equals(m.getName())) {
                    continue;
                }
                Class<?>[] ps = m.getParameterTypes();
                if (ps.length != 1 || ps[0] != String.class) {
                    continue;
                }
                m.setAccessible(true);
                if (m.getReturnType() != (forced instanceof Boolean ? boolean.class : int.class)) continue;
                module.hook(m).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object id = chain.getArg(0);
                        if (id instanceof String && isOurId((String) id)) {
                            if (sOnline) {
                                return forced;
                            }
                            return forced instanceof Boolean ? Boolean.FALSE : Integer.valueOf(0);
                        }
                        return chain.proceed();
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    private static void installIdGuardDynamic(final XposedModule module, String className, String methodName) {
        if (className.isEmpty() || methodName.isEmpty()) {
            return;
        }
        try {
            Class<?> cls = Class.forName(className, false, sLoader);
            for (final Method m : cls.getDeclaredMethods()) {
                if (!methodName.equals(m.getName())) {
                    continue;
                }
                Class<?>[] ps = m.getParameterTypes();
                if (ps.length != 1 || ps[0] != String.class || m.getReturnType() != String.class) {
                    continue;
                }
                m.setAccessible(true);
                module.hook(m).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object id = chain.getArg(0);
                        if (id instanceof String && isOurId((String) id)) {
                            return sBatteryText;
                        }
                        return chain.proceed();
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    private static void installPanelBatteryGuard(final XposedModule module, String className, String methodName) {
        if (className.isEmpty() || methodName.isEmpty() || sTargets.deviceInfoClass.isEmpty()) {
            return;
        }
        try {
            Class<?> cls = Class.forName(className, false, sLoader);
            Class<?> infoCls = Class.forName(sTargets.deviceInfoClass, false, sLoader);
            Method m = cls.getDeclaredMethod(methodName, infoCls);
            if (m.getReturnType() != String.class) return;
            m.setAccessible(true);
            module.hook(m).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object info = chain.getArg(0);
                    String id = readInfoId(info);
                    if (id != null && isOurId(id)) {
                        return sBatteryText;
                    }
                    return chain.proceed();
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void installCardClickHook(final XposedModule module) {
        if (sTargets.watchControlViewClass.isEmpty() || sTargets.watchClickMethod.isEmpty()) {
            return;
        }
        try {
            final Class<?> viewCls = Class.forName(sTargets.watchControlViewClass, false, sLoader);
            final Class<?> infoCls = sTargets.deviceInfoClass.isEmpty() ? null
                    : Class.forName(sTargets.deviceInfoClass, false, sLoader);
            final Method clickM = viewCls.getDeclaredMethod(sTargets.watchClickMethod, viewCls, View.class);
            clickM.setAccessible(true);

            // 按字段类型动态定位 deviceInfo 字段，不写死字段名
            if (infoCls != null) {
                sDeviceInfoField = findFieldByType(viewCls, infoCls);
            }
            // 按 setMCurStatus 参数枚举类型动态定位当前状态字段
            if (!sTargets.setCurStatusMethod.isEmpty()) {
                for (Method m : viewCls.getDeclaredMethods()) {
                    if (sTargets.setCurStatusMethod.equals(m.getName()) && m.getParameterCount() == 1
                            && m.getParameterTypes()[0].isEnum() && m.getReturnType() == void.class
                            && !Modifier.isStatic(m.getModifiers())) {
                        Class<?> statusCls = m.getParameterTypes()[0];
                        m.setAccessible(true);
                        sSetCurStatus = m;
                        sStatusField = findFieldByType(viewCls, statusCls);
                        try {
                            sStatusNormal = statusCls.getField("NORMAL").get(null);
                            sStatusSuccess = statusCls.getField("SUCCESS").get(null);
                        } catch (Throwable ignored) {
                        }
                        module.hook(sSetCurStatus).intercept(new XposedInterface.Hooker() {
                            @Override
                            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                                try {
                                    Object inst = chain.getThisObject();
                                    Object arg = chain.getArgs().size() > 0 ? chain.getArg(0) : null;
                                    if (inst != null) {
                                        String id = readViewDeviceId(inst, infoCls);
                                        if (id != null && isOurId(id)) {
                                            synchronized (sActiveWatchViews) {
                                                sActiveWatchViews.put(inst, id);
                                            }
                                            if (!sForcingNormal) {
                                                Xp.log(TAG, "FindWatch setMCurStatus status="
                                                        + enumName(arg) + " id=" + id
                                                        + " view=" + inst.getClass().getName());
                                            }
                                        }
                                    }
                                } catch (Throwable ignored) {
                                }
                                return chain.proceed();
                            }
                        });
                        break;
                    }
                }
            }

            module.hook(clickM).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    try {
                        Object inst = chain.getArg(0);
                        if (inst != null && viewCls.isInstance(inst)) {
                            Object info = sDeviceInfoField != null ? sDeviceInfoField.get(inst) : null;
                            String id = readInfoId(info);
                            if (id == null) {
                                id = readViewDeviceId(inst, infoCls);
                            }
                            if (id != null && isOurId(id)) {
                                Object st = sStatusField != null ? sStatusField.get(inst) : null;
                                String statusName = enumName(st);
                                boolean takeover = sSetCurStatus != null
                                        && sStatusNormal != null && sStatusSuccess != null;
                                long now = System.currentTimeMillis();
                                Boolean prev;
                                Long prevTs;
                                synchronized (sRingingViews) {
                                    prev = sRingingViews.get(inst);
                                    prevTs = sRingingTs.get(inst);
                                }
                                boolean wasRinging;
                                if (prev != null && prev && prevTs != null && (now - prevTs) < RING_TIMEOUT_MS) {
                                    wasRinging = true;
                                } else if (prev != null && !prev) {
                                    wasRinging = false;
                                } else {
                                    wasRinging = "SUCCESS".equalsIgnoreCase(statusName)
                                            || "LOADING".equalsIgnoreCase(statusName);
                                }
                                boolean start = !wasRinging;
                                String state = start ? "start" : "stop";
                                sLastClickHandledTs = now;
                                Xp.log(TAG, "FindWatch click status=" + statusName
                                        + " takeover=" + takeover + " prev=" + prev + " start=" + start);
                                Context c = ((View) inst).getContext();
                                WatchState.setFind(c, state);

                                if (takeover) {
                                    try {
                                        sSetCurStatus.invoke(inst, start ? sStatusSuccess : sStatusNormal);
                                    } catch (Throwable ignored) {
                                        takeover = false;
                                    }
                                }
                                synchronized (sRingingViews) {
                                    sRingingViews.put(inst, start);
                                    sRingingTs.put(inst, now);
                                }
                                if (takeover) {
                                    return null;
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                }
            });
            sClickHookInstalled = true;
        } catch (Throwable t) {
            Log.d(TAG, "hook WatchControlView click skipped: " + t.getMessage());
        }
    }

    private static void installWatchMoreClickHook(final XposedModule module) {
        if (sTargets.watchControlViewClass.isEmpty()
                || (sTargets.watchMoreClickMethod.isEmpty() && sTargets.watchMoreBridgeMethod.isEmpty())) {
            Xp.log(TAG, "WatchCard moreHook skipped view=" + sTargets.watchControlViewClass
                    + " bridge=" + sTargets.watchMoreBridgeMethod
                    + " click=" + sTargets.watchMoreClickMethod);
            return;
        }
        try {
            final Class<?> viewCls = Class.forName(sTargets.watchControlViewClass, false, sLoader);
            final Class<?> infoCls = sTargets.deviceInfoClass.isEmpty() ? null
                    : Class.forName(sTargets.deviceInfoClass, false, sLoader);

            boolean hookedJump = false;
            if (!sTargets.jumpMiHealthClass.isEmpty() && !sTargets.jumpMiHealthMethod.isEmpty()) {
                try {
                    Class<?> jumpCls = Class.forName(sTargets.jumpMiHealthClass, false, sLoader);
                    Method jumpM = jumpCls.getDeclaredMethod(sTargets.jumpMiHealthMethod, Context.class);
                    jumpM.setAccessible(true);
                    module.hook(jumpM).intercept(new XposedInterface.Hooker() {
                        @Override
                        public Object intercept(XposedInterface.Chain chain) throws Throwable {
                            if (Boolean.TRUE.equals(sRedirectMoreToOHealth.get())) {
                                Object arg = chain.getArgs().size() > 0 ? chain.getArg(0) : null;
                                Context ctx = arg instanceof Context ? (Context) arg : sAppContext;
                                launchOHealth(ctx);
                                return null;
                            }
                            return chain.proceed();
                        }
                    });
                    hookedJump = true;
                } catch (Throwable t) {
                    Xp.log(TAG, "WatchCard jumpMiHealth hook failed: " + t.getMessage());
                }
            }
            final boolean jumpHooked = hookedJump;
            Xp.log(TAG, "WatchCard jumpMiHealth hooked=" + jumpHooked
                    + " target=" + sTargets.jumpMiHealthClass + "#" + sTargets.jumpMiHealthMethod);

            XposedInterface.Hooker moreHooker = new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    if (Boolean.TRUE.equals(sRedirectMoreToOHealth.get())) {
                        return chain.proceed();
                    }
                    Object inst = null;
                    boolean ours = false;
                    try {
                        inst = chain.getArg(0);
                        ours = inst != null && viewCls.isInstance(inst)
                                && isOurId(readViewDeviceId(inst, infoCls));
                    } catch (Throwable t) {
                        Xp.log(TAG, "WatchCard moreClick error: " + t.getMessage());
                    }
                    if (!ours) return chain.proceed();
                    if (!jumpHooked) {
                        try {
                            launchOHealth(((View) inst).getContext());
                        } catch (Throwable t) {
                            Xp.log(TAG, "WatchCard moreClick context unavailable", t);
                        }
                        return null;
                    }
                    sRedirectMoreToOHealth.set(Boolean.TRUE);
                    try {
                        return chain.proceed();
                    } finally {
                        sRedirectMoreToOHealth.remove();
                    }
                }
            };

            if (!sTargets.watchMoreBridgeMethod.isEmpty()) {
                Method bridgeM = viewCls.getDeclaredMethod(
                        sTargets.watchMoreBridgeMethod, viewCls, View.class);
                bridgeM.setAccessible(true);
                module.hook(bridgeM).intercept(moreHooker);
            }
            if (!sTargets.watchMoreClickMethod.isEmpty()
                    && !sTargets.watchMoreClickMethod.equals(sTargets.watchMoreBridgeMethod)) {
                Method moreClickM = viewCls.getDeclaredMethod(
                        sTargets.watchMoreClickMethod, viewCls, View.class);
                moreClickM.setAccessible(true);
                module.hook(moreClickM).intercept(moreHooker);
            }
            Xp.log(TAG, "WatchCard moreHook installed view=" + sTargets.watchControlViewClass
                    + " bridge=" + sTargets.watchMoreBridgeMethod
                    + " click=" + sTargets.watchMoreClickMethod);
        } catch (Throwable t) {
            Xp.log(TAG, "hook WatchControlView more click skipped: " + t.getMessage());
        }
    }

    private static void launchOHealth(Context ctx) {
        try {
            Context c = ctx != null ? ctx : (sAppContext != null ? sAppContext : WatchState.context());
            if (c == null) {
                return;
            }
            Intent intent = c.getPackageManager().getLaunchIntentForPackage(Config.TARGET_PKG);
            if (intent == null) {
                intent = new Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_LAUNCHER)
                        .setPackage(Config.TARGET_PKG);
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(intent);
            Xp.log(TAG, "WatchCard more -> launched " + Config.TARGET_PKG);
        } catch (Throwable t) {
            Xp.log(TAG, "WatchCard more launch failed: " + t.getMessage());
        }
    }

    private static void installWatchBatteryChargeHook(final XposedModule module) {
        if (sTargets.mlBatteryViewClass.isEmpty() || sTargets.mlSetBatteryMethod.isEmpty()) {
            Xp.log(TAG, "WatchCard batteryChargeHook skipped cls=" + sTargets.mlBatteryViewClass
                    + " method=" + sTargets.mlSetBatteryMethod);
            return;
        }
        try {
            final Class<?> mlCls = Class.forName(sTargets.mlBatteryViewClass, false, sLoader);
            final Class<?> infoCls = sTargets.deviceInfoClass.isEmpty() ? null
                    : Class.forName(sTargets.deviceInfoClass, false, sLoader);
            Method setBatM = mlCls.getDeclaredMethod(sTargets.mlSetBatteryMethod, Integer.class, boolean.class);
            setBatM.setAccessible(true);
            sBatteryInfoClass = infoCls;
            sMlSetBattery = setBatM;

            module.hook(setBatM).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object[] override = null;
                    try {
                        Object self = chain.getThisObject();
                        if (self instanceof View) {
                            View bv = (View) self;
                            String id = findOurParentCardId(bv, infoCls);
                            synchronized (sActiveBatteryViews) {
                                if (id == null) sActiveBatteryViews.remove(bv);
                                else sActiveBatteryViews.put(bv, id);
                            }
                            Integer pctOverride = null;
                            Boolean charging = null;
                            if (id != null && sLastSyncMs == 0L) {
                                // UI 首次绑定可能早于 init 同步。仅使用本卡有效快照，不改全局状态。
                                WatchState.BatterySnapshot snap = WatchState.readBatterySnapshot(bv.getContext());
                                if (WatchPolicy.matchesOnlineCard(id, snap.mac, snap.percent, snap.ts,
                                        System.currentTimeMillis())) {
                                    pctOverride = Integer.valueOf(snap.percent);
                                    charging = Boolean.valueOf(snap.charging);
                                }
                            }
                            if (sLastSyncMs != 0L && sOnline && id != null && id.equals(sLastCardId)) {
                                int curPct = parsePercent(sBatteryText);
                                if (curPct >= 0) {
                                    pctOverride = Integer.valueOf(curPct);
                                }
                                charging = Boolean.valueOf(sBatteryCharging);
                            }
                            Object arg0 = chain.getArg(0);
                            Object arg1 = chain.getArg(1);
                            boolean pctDiff = pctOverride != null && !pctOverride.equals(arg0);
                            boolean chgDiff = charging != null && !charging.equals(arg1);
                            if (pctDiff || chgDiff) {
                                override = new Object[]{
                                        pctOverride != null ? pctOverride : arg0,
                                        charging != null ? charging : arg1
                                };
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return override == null ? chain.proceed() : chain.proceed(override);
                }
            });
            Xp.log(TAG, "WatchCard batteryChargeHook mlBattery=" + sTargets.mlBatteryViewClass
                    + "#" + sTargets.mlSetBatteryMethod + " hooked=" + (sMlSetBattery != null));
            try {
                Method onWinVis = findMethodInHierarchy(mlCls, "onWindowVisibilityChanged", int.class);
                if (onWinVis != null) {
                    onWinVis.setAccessible(true);
                    module.hook(onWinVis).intercept(new XposedInterface.Hooker() {
                        @Override
                        public Object intercept(XposedInterface.Chain chain) throws Throwable {
                            Object r = chain.proceed();
                            try {
                                Object arg0 = chain.getArg(0);
                                Object self = chain.getThisObject();
                                if (self instanceof View && arg0 instanceof Integer
                                        && ((Integer) arg0) == View.VISIBLE) {
                                    maybeTriggerBatteryRefresh((View) self, infoCls);
                                }
                            } catch (Throwable ignored) {
                            }
                            return r;
                        }
                    });
                }
            } catch (Throwable ignored) {
            }
            try {
                Method onAttach = findMethodInHierarchy(mlCls, "onAttachedToWindow");
                if (onAttach != null) {
                    onAttach.setAccessible(true);
                    module.hook(onAttach).intercept(new XposedInterface.Hooker() {
                        @Override
                        public Object intercept(XposedInterface.Chain chain) throws Throwable {
                            Object r = chain.proceed();
                            try {
                                Object self = chain.getThisObject();
                                if (self instanceof View
                                        && ((View) self).getWindowVisibility() == View.VISIBLE) {
                                    maybeTriggerBatteryRefresh((View) self, infoCls);
                                }
                            } catch (Throwable ignored) {
                            }
                            return r;
                        }
                    });
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            Xp.log(TAG, "WatchCard batteryChargeHook failed: " + t.getMessage());
        }
    }

    private static Method findMethodInHierarchy(Class<?> cls, String name, Class<?>... params) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            try {
                return c.getDeclaredMethod(name, params);
            } catch (NoSuchMethodException ignored) {
                c = c.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static boolean isScreenInteractive(Context ctx) {
        if (ctx == null) return true;
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static void maybeTriggerBatteryRefresh(View bv, Class<?> infoCls) {
        if (!sOnline || bv == null || sBg == null) {
            return;
        }
        String cardId = findOurParentCardId(bv, infoCls);
        if (cardId == null) {
            return;
        }
        synchronized (sActiveBatteryViews) {
            sActiveBatteryViews.put(bv, cardId);
        }
        Context ctx = bv.getContext();
        final Context refreshCtx = sAppContext != null ? sAppContext : ctx;
        registerStateReceiver(refreshCtx);
        if (!isScreenInteractive(ctx)) {
            return;
        }
        long nowElapsed = SystemClock.elapsedRealtime();
        if (sLastBatteryRefreshMs != 0L && nowElapsed - sLastBatteryRefreshMs < BATTERY_REFRESH_COOLDOWN_MS) {
            return;
        }
        sLastBatteryRefreshMs = nowElapsed;
        sBg.post(new Runnable() {
            @Override
            public void run() {
                WatchState.requestBatteryRefresh(refreshCtx);
            }
        });
    }

    private static String findOurParentCardId(View bv, Class<?> infoCls) {
        ViewParent p = bv.getParent();
        for (int depth = 0; depth < 10 && p != null; depth++) {
            if (p instanceof View) {
                String id = readViewDeviceId(p, infoCls);
                if (id != null && isOurId(id)) {
                    return id;
                }
            }
            p = p.getParent();
        }
        return null;
    }

    private static int parsePercent(String text) {
        if (text == null || text.isEmpty()) {
            return -1;
        }
        try {
            int val = Integer.parseInt(text);
            return (val >= 0 && val <= 100) ? val : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static void refreshWatchViewsBattery(final String targetId, final int prevPct, final int newPct) {
        if (sMlSetBattery == null) {
            return;
        }
        int pctVal = newPct >= 0 && newPct <= 100 ? newPct : parsePercent(sBatteryText);
        if (pctVal < 0) {
            return;
        }
        final List<View> views = new ArrayList<>();
        synchronized (sActiveBatteryViews) {
            for (Map.Entry<View, String> e : sActiveBatteryViews.entrySet()) {
                View key = e.getKey();
                String vId = e.getValue();
                if (key != null && targetId.equals(vId)) {
                    views.add(key);
                }
            }
        }
        final Integer pctArg = Integer.valueOf(pctVal);
        final Boolean chargingArg = Boolean.valueOf(sBatteryCharging);
        final String oldLabel = prevPct >= 0 ? (prevPct + "%") : null;
        final String newLabel = pctVal + "%";
        for (final View v : views) {
            v.post(new Runnable() {
                @Override
                public void run() {
                    if (sMlSetBattery == null) {
                        return;
                    }
                    try {
                        if (!sOnline || !targetId.equals(sLastCardId)
                                || !targetId.equals(findOurParentCardId(v, sBatteryInfoClass))
                                || chargingArg.booleanValue() != sBatteryCharging
                                || !pctArg.toString().equals(sBatteryText)) return;
                        sMlSetBattery.invoke(v, pctArg, chargingArg);
                        v.invalidate();
                        if (oldLabel != null && !oldLabel.equals(newLabel)) {
                            updateSiblingBatteryText(v, oldLabel, newLabel);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        }
    }

    private static void updateSiblingBatteryText(View bv, String oldLabel, String newLabel) {
        ViewParent p = bv.getParent();
        for (int depth = 0; depth < 2 && p instanceof ViewGroup; depth++) {
            ViewGroup vg = (ViewGroup) p;
            if (replaceBatteryTextInGroup(vg, oldLabel, newLabel)) {
                return;
            }
            if (isOurId(readViewDeviceId(vg, sBatteryInfoClass))) {
                return;
            }
            p = vg.getParent();
        }
    }

    private static boolean replaceBatteryTextInGroup(ViewGroup vg, String oldLabel, String newLabel) {
        boolean updated = false;
        int count = vg.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = vg.getChildAt(i);
            if (child instanceof TextView) {
                TextView tv = (TextView) child;
                CharSequence cs = tv.getText();
                if (cs != null && oldLabel.equals(cs.toString().trim())) {
                    tv.setText(newLabel);
                    updated = true;
                }
            } else if (child instanceof ViewGroup) {
                if (replaceBatteryTextInGroup((ViewGroup) child, oldLabel, newLabel)) {
                    updated = true;
                }
            }
        }
        return updated;
    }

    private static void installWatchIconHook(final XposedModule module) {
        if (sTargets.iconHelperClass.isEmpty() || sTargets.iconHelperMethod.isEmpty()
                || sTargets.deviceInfoClass.isEmpty()) {
            return;
        }
        try {
            Class<?> helperCls = Class.forName(sTargets.iconHelperClass, false, sLoader);
            Class<?> infoCls = Class.forName(sTargets.deviceInfoClass, false, sLoader);
            Method iconM = helperCls.getDeclaredMethod(sTargets.iconHelperMethod, infoCls);
            iconM.setAccessible(true);
            module.hook(iconM).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    try {
                        Object info = chain.getArg(0);
                        String id = readInfoId(info);
                        if (id != null && isOurId(id)) {
                            int res = resolveWatchDrawableId(
                                    sAppContext != null ? sAppContext : WatchState.context());
                            if (res != 0) {
                                return res;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                }
            });
        } catch (Throwable t) {
            Log.d(TAG, "hook iconHelper skipped: " + t.getMessage());
        }
    }

    private static void installFindDeviceHooks(final XposedModule module) {
        if (sTargets.sportsClientClass.isEmpty() || sTargets.findDeviceMethods.isEmpty()) {
            return;
        }
        try {
            Class<?> cls = Class.forName(sTargets.sportsClientClass, false, sLoader);
            final Set<String> targetNames = new HashSet<>(sTargets.findDeviceMethods);
            for (final Method m : cls.getDeclaredMethods()) {
                if (!targetNames.contains(m.getName())) {
                    continue;
                }
                Class<?>[] ps = m.getParameterTypes();
                if (ps.length == 0 || ps[0] != String.class) {
                    continue;
                }
                m.setAccessible(true);
                final String name = m.getName();
                module.hook(m).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object id = chain.getArg(0);
                        if (!(id instanceof String) || !isOurId((String) id)) {
                            return chain.proceed();
                        }
                        Object cb = chain.getArgs().size() > 1 ? chain.getArg(1) : null;
                        if (cb != null) {
                            try {
                                if ("startFindDevice".equals(name) || "stopFindDevice".equals(name)) {
                                    cb.getClass().getMethod("onResult", int.class).invoke(cb, 1);
                                } else if ("subscribeFindDevice".equals(name)) {
                                    cb.getClass().getMethod("onResult", String.class, int.class)
                                            .invoke(cb, id, 1);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                        Xp.log(TAG, "FindWatch sportsClient." + name + " clickHook=" + sClickHookInstalled);
                        if (System.currentTimeMillis() - sLastClickHandledTs >= 1500L) {
                            Context c = sAppContext != null ? sAppContext : WatchState.context();
                            if ("stopFindDevice".equals(name)) {
                                WatchState.setFind(c, "stop");
                            } else if ("startFindDevice".equals(name)) {
                                WatchState.setFind(c, "start");
                            }
                        }
                        if ("stopFindDevice".equals(name)) {
                            resetWatchViewsToNormal((String) id);
                        }
                        return null;
                    }
                });
            }
        } catch (Throwable t) {
            Log.d(TAG, "hook findDevice skipped: " + t.getMessage());
        }
    }

    private static void resetWatchViewsToNormal(final String targetId) {
        if (sSetCurStatus == null || sStatusNormal == null) {
            return;
        }
        final List<View> views = new ArrayList<>();
        synchronized (sActiveWatchViews) {
            for (Map.Entry<Object, String> e : sActiveWatchViews.entrySet()) {
                Object key = e.getKey();
                String vId = e.getValue();
                if (key instanceof View && ((vId != null && isOurId(vId))
                        || (targetId != null && targetId.equalsIgnoreCase(vId)))) {
                    views.add((View) key);
                }
            }
        }
        Xp.log(TAG, "FindWatch resetUI views=" + views.size() + " target=" + targetId);
        for (final View v : views) {
            Runnable r = new Runnable() {
                @Override
                public void run() {
                    try {
                        sForcingNormal = true;
                        sSetCurStatus.invoke(v, sStatusNormal);
                    } catch (Throwable ignored) {
                    } finally {
                        sForcingNormal = false;
                    }
                }
            };
            v.post(r);
            v.postDelayed(r, 150L);
        }
    }

    private static boolean isWatchShape(String pd) {
        if (pd == null) {
            return false;
        }
        try {
            JSONObject o = new JSONObject(pd);
            return o.optInt("width", -1) == 466
                    && o.optInt("height", -1) == 466
                    && o.optInt("radius", -1) == 233;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isOurId(String id) {
        return WatchPolicy.ownsCard(id);
    }

    private static String readInfoId(Object info) {
        if (info == null) {
            return null;
        }
        Class<?> c = info.getClass();
        while (c != null && c != Object.class) {
            try {
                Field f = c.getDeclaredField("id");
                f.setAccessible(true);
                Object v = f.get(info);
                return v instanceof String ? (String) v : null;
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static String readViewDeviceId(Object inst, Class<?> infoCls) {
        if (inst == null) {
            return null;
        }
        if (sDeviceInfoField != null) {
            try {
                String id = readInfoId(sDeviceInfoField.get(inst));
                if (id != null && !id.isEmpty()) {
                    return id;
                }
            } catch (Throwable ignored) {
            }
        }
        // 优先认解析出的设备类型；若 DexKit 匹到同名 DTO（非 CirculateDeviceInfo），退回扫描含我方卡 ID 的业务对象字段。
        if (infoCls != null) {
            for (Class<?> c = inst.getClass(); c != null && c != View.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || !infoCls.isAssignableFrom(f.getType())) continue;
                    try {
                        f.setAccessible(true);
                        String id = readInfoId(f.get(inst));
                        if (isOurId(id)) {
                            sDeviceInfoField = f;
                            return id;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        for (Class<?> c = inst.getClass(); c != null && c != View.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                Class<?> ft = f.getType();
                if (ft.isPrimitive() || ft.isArray() || ft == String.class) continue;
                String fn = ft.getName();
                if (fn.startsWith("android.") || fn.startsWith("java.") || fn.startsWith("androidx.")) continue;
                try {
                    f.setAccessible(true);
                    String id = readInfoId(f.get(inst));
                    if (isOurId(id)) {
                        sDeviceInfoField = f;
                        return id;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static Field findFieldByType(Class<?> cls, Class<?> targetType) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && targetType.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    return f;
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static String enumName(Object st) {
        if (st == null) {
            return "NULL";
        }
        try {
            return String.valueOf(st.getClass().getMethod("name").invoke(st));
        } catch (Throwable ignored) {
            return String.valueOf(st);
        }
    }
}

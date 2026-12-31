/* Adapted from OHealth Fluid Unlock, MIT License.
 * Copyright (c) 2026 OHealth Fluid Unlock contributors.
 * See META-INF/OHealthFluidUnlock-LICENSE.txt.
 */
package dev.ohealth.bridge.fluid;

import android.app.Application;
import android.app.BroadcastOptions;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.json.JSONArray;
import org.json.JSONObject;

import dev.ohealth.bridge.Config;
import io.github.libxposed.api.XposedInterface;

/**
 * 百度地图（{@code com.baidu.BaiduMap} 22.2.20+）全场景（除打车外）实时引导 Hook（libxposed API 101/102）。
 *
 * <p>特性：
 * <ul>
 *   <li>解锁 4 个非打车云控开关（巡航/公交/驾车/步行）及订阅白名单，不依赖手机侧手表联动；</li>
 *   <li>优先按 22.2.20 已知混淆名直接反射（零开销），任意点位缺失时自动回退
 *       {@link DexKitResolver} 按稳定字符串与签名动态定位并缓存，适配百度地图后续更新；</li>
 *   <li>仅当关键 Hook 失效时通过 {@link HookAlertNotifier} 发送一次系统通知，成功时静默。</li>
 * </ul>
 */
public final class BaiduTransitHook {

    private static final String TAG = "OHealthBridge.BaiduSource";

    public static final String BAIDU_MAP_PKG = "com.baidu.BaiduMap";
    static final String OHEALTH_PKG = Config.TARGET_PKG;
    static final String ACTION = "dev.ohealth.bridge.action.BAIDU_GUIDANCE";

    static final String SCENE_BUS = "bus";
    static final String SCENE_WALK = "walk";
    static final String SCENE_WALK_TRAFFIC = "walk_traffic";
    static final String SCENE_CAR = "car";
    static final String SCENE_CAR_TRAFFIC = "car_traffic";
    static final String SCENE_CRUISE = "cruise";
    static final String SCENE_END = "end";
    static final String END_ALL = "*";

    static final String SUBSCRIBE_BUS = "busGuideInfo";
    static final String SUBSCRIBE_WALK = "walkGuideInfo";
    static final String SUBSCRIBE_CAR = "carGuideInfo";
    static final String SUBSCRIBE_CRUISE = "cruiseTrafficLightInfo";

    private static final Set<String> ALLOWED_SUBSCRIBES = new HashSet<>(Arrays.asList(
            SUBSCRIBE_BUS,
            SUBSCRIBE_WALK,
            SUBSCRIBE_CAR,
            SUBSCRIBE_CRUISE
    ));

    private static final String CLS_MATERIAL_MANAGER =
            "com.baidu.baidumaps.desktopwidget.walkinfo.w0";
    private static final String CLS_INNER_CLIENT =
            "com.baidu.baidumaps.desktopwidget.walkinfo.v0";
    private static final String CLS_CLIENT_MANAGER =
            "com.baidu.baidumaps.desktopwidget.walkinfo.ExtGuideClientManager";
    private static final String CLS_SUBSCRIBE_TYPE =
            "com.baidu.baidumaps.desktopwidget.walkinfo.ExtGuideClientManager$SubscribeType";
    private static final String CLS_BUS_GUIDE_MANAGER =
            "com.baidu.baidumaps.desktopwidget.walkinfo.ExtBusGuideInfoManager";
    private static final String CLS_BUS_GUIDE_INFO =
            "com.baidu.baidumaps.desktopwidget.walkinfo.ExtBusGuideInfo";
    private static final String CLS_BUS_OEM_REALTIME_INFO =
            "com.baidu.baidumaps.desktopwidget.walkinfo.BusOemRealtimeInfo";
    private static final String CLS_BUS_OEM_GUIDE_MANAGER =
            "com.baidu.baidumaps.route.busnavi.oem.BusOemGuideManager";
    private static final String CLS_BUS_POSITION_MANAGER =
            "com.baidu.baidumaps.route.bus.position.BusPositionManager";
    private static final String CLS_BSD_WIDGET2 =
            "com.baidu.baidumaps.route.bus.detail2.BSDWidget2";
    private static final String CLS_BSD_TIMER_CALLBACK =
            "com.baidu.baidumaps.route.bus.detail2.BSDWidget2$MyTimerCallback";
    private static final String CLS_BSD_PAGE_CONTROLLER =
            "com.baidu.baidumaps.route.bus.controller.BSDPageController";
    private static final String CLS_BUS_TIMER_UTIL =
            "com.baidu.baidumaps.route.bus.busutil.BusSolutionTimerUtil";
    private static final int MAX_RT_BUS_INTERVAL_SEC = 10;
    private static final long RT_BUS_KEEPALIVE_MS = 12_000L;
    private static final long RT_BUS_STALE_MS = 11_000L;
    private static final String CLS_WALK_GUIDE_INFO =
            "com.baidu.baidumaps.desktopwidget.walkinfo.ExtGuideInfo";
    private static final String CLS_CAR_GUIDE_INFO =
            "com.baidu.baidumaps.desktopwidget.walkinfo.ExtCarGuideInfo";
    private static final String CLS_CAR_TRAFFIC_INFO =
            "com.baidu.baidumaps.desktopwidget.walkinfo.ExtCarTrafficInfo";
    private static final String CLS_CRUISE_LIGHT_INFO =
            "com.baidu.baidumaps.desktopwidget.walkinfo.ExtCruiseTrafficLightInfo";
    private static final String CLS_CRUISE_HELPER =
            "com.baidu.baidumaps.desktopwidget.walkinfo.p0";
    private static final String CLS_GUIDE_INFO_UTILS =
            "com.baidu.baidumaps.desktopwidget.walkinfo.ExtGuideInfoUtils";
    private static final String CLS_EXT_GUIDE_SERVICE =
            "com.baidu.baidumaps.desktopwidget.walkinfo.ExtGuideService";
    private static final String CLS_WALK_JNI_CONTROL =
            "com.baidu.walknavi.jni.JNIGuidanceControl";
    private static final String CLS_WNAVIGATOR =
            "com.baidu.walknavi.WNavigator";

    static final int MAX_PAYLOAD = 380_000;
    private static final Object PROBE_LOCK = new Object();

    private static final class ActiveSession {
        final String mainScene;
        final String navSessionId;
        String scene = "";
        int type = -1;
        String payload = "";
        String proc = "";
        XposedInterface xp;

        ActiveSession(String mainScene, String navSessionId) {
            this.mainScene = mainScene;
            this.navSessionId = navSessionId;
        }
    }

    private static final Map<String, ActiveSession> ACTIVE_SESSIONS =
            new java.util.LinkedHashMap<String, ActiveSession>();
    private static final AtomicBoolean sSyncReceiverRegistered = new AtomicBoolean(false);
    private static final android.os.Handler PROBE_HANDLER =
            new android.os.Handler(android.os.Looper.getMainLooper());

    private static final android.os.Binder HOST_TOKEN = new android.os.Binder() {
        @Override
        protected boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply,
                                     int flags) throws android.os.RemoteException {
            if (dev.ohealth.bridge.miums.NavProbeProtocol.dispatchProbeTransact(
                    code, data, reply, new dev.ohealth.bridge.miums.NavProbeProtocol.ProbeHandler() {
                        @Override
                        public String onProbe(String expectedSessionId) {
                            final String matchedMainScene;
                            final String matchedSessionId;
                            synchronized (PROBE_LOCK) {
                                ActiveSession matched = findActiveSessionLocked(expectedSessionId);
                                if (matched != null) {
                                    matchedMainScene = matched.mainScene;
                                    matchedSessionId = matched.navSessionId;
                                } else {
                                    matchedMainScene = "";
                                    matchedSessionId = "";
                                }
                            }
                            if (!matchedSessionId.isEmpty()) {
                                PROBE_HANDLER.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        repushSession(matchedMainScene, "probe");
                                    }
                                });
                            }
                            return matchedSessionId;
                        }
                    })) {
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    };

    private static ActiveSession findActiveSessionLocked(String expectedSessionId) {
        if (ACTIVE_SESSIONS.isEmpty()) {
            return null;
        }
        if (expectedSessionId != null && !expectedSessionId.isEmpty()) {
            for (ActiveSession s : ACTIVE_SESSIONS.values()) {
                if (expectedSessionId.equals(s.navSessionId)) {
                    return s;
                }
            }
            return null;
        }
        for (ActiveSession s : ACTIVE_SESSIONS.values()) {
            return s;
        }
        return null;
    }

    private static String mainSceneFor(String scene) {
        if (SCENE_WALK_TRAFFIC.equals(scene)) {
            return SCENE_WALK;
        }
        if (SCENE_CAR_TRAFFIC.equals(scene)) {
            return SCENE_CAR;
        }
        return (scene == null || scene.isEmpty()) ? "unknown" : scene;
    }

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static volatile Context sAppContext;
    private static volatile Map<String, DexKitResolver.TargetMethod> sDexKitCache;

    // 步行/骑行红绿灯 JNI 状态（纯原生推送，无轮询）
    private static volatile boolean sWalkNavActive = false;
    private static volatile Object sWalkJniControl;
    private static volatile long sWalkNativeHandle = 0L;
    private static volatile java.lang.reflect.Method sWalkSetEnableMethod;
    private static volatile java.lang.ref.WeakReference<Object> sWalkGuidanceRef =
            new java.lang.ref.WeakReference<Object>(null);
    private static volatile long sLastEnabledWalkHandle = 0L;
    private static volatile long sLastWalkEnableAttemptMs = 0L;
    private static volatile boolean sWalkTrafficConfirmed = false;
    private static volatile boolean sLoggedFirstWalkTrafficPush = false;
    private static volatile String sLastWalkTrafficJson = "";
    private static volatile long sLastWalkTrafficSentMs = 0L;
    private static final long WALK_ENABLE_RETRY_MS = 5_000L;
    private static final long WALK_ENABLE_REARM_MS = 15_000L;
    private static final ThreadLocal<Boolean> sAllowDisableWalkTraffic = new ThreadLocal<Boolean>();

    private BaiduTransitHook() {
    }

    public static void install(ClassLoader cl, XposedInterface xp) {
        if (cl == null || xp == null) {
            return;
        }
        final String proc = currentProcessName();
        xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] Loaded package=" + BAIDU_MAP_PKG
                + ", process=" + proc);

        if (tryInstallHooks(cl, proc, xp)) {
            return;
        }

        try {
            final Method attach = Application.class.getDeclaredMethod("attach", Context.class);
            attach.setAccessible(true);
            xp.hook(attach).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    final Object ret = chain.proceed();
                    final Object arg0 = chain.getArg(0);
                    if (arg0 instanceof Context) {
                        final Context base = (Context) arg0;
                        sAppContext = base.getApplicationContext() != null
                                ? base.getApplicationContext() : base;
                        tryInstallHooks(base.getClassLoader(), proc, xp);
                    }
                    return ret;
                }
            });
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] hook Application#attach failed: " + t);
        }

        try {
            final Method onCreate = Application.class.getDeclaredMethod("onCreate");
            onCreate.setAccessible(true);
            xp.hook(onCreate).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    final Object ret = chain.proceed();
                    final Object self = chain.getThisObject();
                    if (self instanceof Context) {
                        final Context ctx = (Context) self;
                        sAppContext = ctx.getApplicationContext() != null
                                ? ctx.getApplicationContext() : ctx;
                        tryInstallHooks(ctx.getClassLoader(), proc, xp);
                    }
                    return ret;
                }
            });
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] hook Application#onCreate failed: " + t);
        }
    }

    private static Map<String, DexKitResolver.TargetMethod> dexKitTargets() {
        if (sDexKitCache == null) {
            synchronized (BaiduTransitHook.class) {
                if (sDexKitCache == null) {
                    final Context ctx = resolveContext();
                    if (ctx == null) return Collections.emptyMap();
                    sDexKitCache = DexKitResolver.resolveBaiduTargets(ctx);
                }
            }
        }
        return sDexKitCache;
    }

    private static boolean tryInstallHooks(ClassLoader cl, String proc, XposedInterface xp) {
        final Class<?> subTypeClass = findClassOrNull(CLS_SUBSCRIBE_TYPE, cl);
        final Class<?> w0Class = findClassOrNull(CLS_MATERIAL_MANAGER, cl);
        if (subTypeClass == null && w0Class == null && dexKitTargets().isEmpty()) {
            return false;
        }
        if (!INSTALLED.compareAndSet(false, true)) {
            return true;
        }

        final List<String> failedHooks = new ArrayList<>();

        // 1. 解锁全部非打车云控开关（d=巡航红绿灯, e=公交, f=驾车, g=步行/骑行）
        hookCloudToggle(cl, w0Class, "d", "toggle_cruise", proc, xp, failedHooks);
        hookCloudToggle(cl, w0Class, "e", "toggle_bus", proc, xp, failedHooks);
        hookCloudToggle(cl, w0Class, "f", "toggle_car", proc, xp, failedHooks);
        hookCloudToggle(cl, w0Class, "g", "toggle_walk", proc, xp, failedHooks);

        // 2. 解锁白名单
        if (subTypeClass != null) {
            hookWhitelist(cl, w0Class, subTypeClass, proc, xp, failedHooks);
        } else {
            failedHooks.add("SubscribeType");
        }

        // 3. 拦截各场景结构化数据出口
        final Method toJson = findToJsonMethod(cl, xp);
        if (toJson == null) {
            failedHooks.add("ExtGuideInfoUtils#toJson");
        }
        hookBusGuideDispatch(cl, toJson, proc, xp, failedHooks);
        hookBusOemRealtime(cl, proc, xp);
        hookBusOemRealtimeRefresh(cl, proc, xp);
        hookBusRealtimeTimer(cl, proc, xp);
        hookInnerClientDispatches(cl, subTypeClass, toJson, proc, xp, failedHooks);
        hookExtGuideServiceDestroy(cl, proc, xp);

        xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] Hooks installed in process=" + proc
                + ", failed=" + failedHooks.size());

        if (!failedHooks.isEmpty() && BAIDU_MAP_PKG.equals(proc)) {
            HookAlertNotifier.notifyIfFailed(resolveContext(), "百度地图", BAIDU_MAP_PKG, failedHooks);
        }
        return true;
    }

    private static Method resolveMethod(ClassLoader cl, String defaultClass, String defaultMethod,
                                        String dexKitKey, Class<?>... paramTypes) {
        if (dexKitKey != null) {
            Method resolved = DexKitResolver.loadMethod(cl, dexKitTargets().get(dexKitKey), paramTypes);
            if (resolved != null) return resolved;
        }
        if (defaultClass != null && defaultMethod != null) {
            try {
                final Class<?> c = Class.forName(defaultClass, false, cl);
                final Method m = c.getDeclaredMethod(defaultMethod, paramTypes);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void hookCloudToggle(ClassLoader cl, Class<?> w0Class, String methodName,
                                        String dexKitKey, String proc, XposedInterface xp,
                                        List<String> failedHooks) {
        final String clsName = w0Class != null ? w0Class.getName() : CLS_MATERIAL_MANAGER;
        final Method m = resolveMethod(cl, clsName, methodName, dexKitKey);
        if (m == null || m.getReturnType() != boolean.class) {
            xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc + "] missing toggle " + dexKitKey);
            failedHooks.add("云控开关(" + dexKitKey + ")");
            return;
        }
        try {
            xp.hook(m).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) {
                    return true;
                }
            });
            xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc + "] hooked "
                    + m.getDeclaringClass().getSimpleName() + "#" + m.getName() + "() -> true");
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc + "] hook " + dexKitKey + " failed: " + t);
            failedHooks.add("云控开关(" + dexKitKey + ")");
        }
    }

    private static void hookWhitelist(ClassLoader cl, Class<?> w0Class,
                                      Class<?> subscribeTypeClass, String proc,
                                      XposedInterface xp, List<String> failedHooks) {
        final String w0Name = w0Class != null ? w0Class.getName() : CLS_MATERIAL_MANAGER;
        final Method m1 = resolveMethod(cl, w0Name, "c", "material_auth",
                String.class, String.class, String.class, subscribeTypeClass);
        if (m1 != null && m1.getReturnType() == boolean.class) {
            hookAllowSubscribes(m1, proc, xp);
        } else {
            failedHooks.add("白名单(material_auth)");
        }
        final Class<?> clientMgr = findClassOrNull(CLS_CLIENT_MANAGER, cl);
        if (clientMgr != null) {
            Method m2 = resolveMethod(cl, CLS_CLIENT_MANAGER, "r", null,
                    String.class, String.class, String.class, subscribeTypeClass);
            if (m2 == null) {
                for (Method cand : clientMgr.getDeclaredMethods()) {
                    if (cand.getReturnType() == boolean.class
                            && Arrays.equals(cand.getParameterTypes(), new Class<?>[]{
                                    String.class, String.class, String.class, subscribeTypeClass})) {
                        if (m2 != null) return;
                        cand.setAccessible(true);
                        m2 = cand;
                    }
                }
            }
            if (m2 != null && m2.getReturnType() == boolean.class) {
                hookAllowSubscribes(m2, proc, xp);
            }
        }
    }

    private static void hookAllowSubscribes(Method m, String proc, XposedInterface xp) {
        try {
            xp.hook(m).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    final Object subType = chain.getArg(3);
                    final String val = subType != null ? readFieldString(subType, "mValue") : null;
                    if (val != null && ALLOWED_SUBSCRIBES.contains(val)) {
                        return true;
                    }
                    return chain.proceed();
                }
            });
            xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc + "] hooked "
                    + m.getDeclaringClass().getSimpleName() + "#" + m.getName() + "(...)");
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc + "] hook whitelist failed: " + t);
        }
    }

    private static Method findToJsonMethod(ClassLoader cl, XposedInterface xp) {
        final Method m = resolveMethod(cl, CLS_GUIDE_INFO_UTILS, "i", "utils_to_json", Object.class);
        if (m == null) {
            xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] find ExtGuideInfoUtils#i(Object) failed");
        }
        return m;
    }

    private static void hookBusGuideDispatch(ClassLoader cl, Method toJson,
                                             String proc, XposedInterface xp,
                                             List<String> failedHooks) {
        if (toJson == null) {
            return;
        }
        try {
            final Class<?> infoClass = Class.forName(CLS_BUS_GUIDE_INFO, false, cl);
            final Method e0 = resolveMethod(cl, CLS_BUS_GUIDE_MANAGER, "e0", "bus_dispatch", infoClass);
            if (e0 == null) {
                failedHooks.add("公交引导(ExtBusGuideInfoManager)");
                return;
            }
            Method getType = null;
            try {
                getType = infoClass.getDeclaredMethod("i");
                if (getType.getReturnType() != int.class) getType = null;
                else getType.setAccessible(true);
            } catch (Throwable ignored) {
                for (Method cand : infoClass.getDeclaredMethods()) {
                    if (cand.getParameterCount() == 0 && cand.getReturnType() == int.class) {
                        if (getType != null) {
                            getType = null;
                            break;
                        }
                        cand.setAccessible(true);
                        getType = cand;
                    }
                }
            }
            final Method finalGetType = getType;
            xp.hook(e0).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    try {
                        final Object info = chain.getArg(0);
                        if (info != null) {
                            final Object tObj = finalGetType != null ? finalGetType.invoke(info) : null;
                            final int type = (tObj instanceof Integer) ? (Integer) tObj : -1;
                            if (type == 1) {
                                sBusNavActive = true;
                                sPendingInitialRealtime = true;
                                sLastOemRealtimeJson = "";
                                sLastBusRouteIndex = 0;
                                resetBsdlState();
                                scheduleRtBusKeepalive(xp);
                            } else if (type == 3) {
                                sBusNavActive = true;
                                scheduleRtBusKeepalive(xp);
                                if (sPendingInitialRealtime) {
                                    sPendingInitialRealtime = false;
                                    triggerBusRealtimeRefresh(350L, xp);
                                }
                            } else if (type == 9) {
                                sBusNavActive = true;
                                scheduleRtBusKeepalive(xp);
                            } else if (type == 8 || type == 11 || type == 12) {
                                sBusNavActive = false;
                                sPendingInitialRealtime = false;
                                sLastBusRouteIndex = 0;
                                resetBsdlState();
                                stopRtBusKeepalive();
                            }
                            String json = serializeJson(toJson, info);
                            if (json != null && !json.isEmpty()) {
                                if (type == 2) {
                                    updateLastBusRouteIndex(json);
                                } else if (type == 3) {
                                    json = enrichBindDataWithHasPassed(cl, json, xp);
                                }
                                sendToOHealth(SCENE_BUS, type, json, proc, xp);
                            }
                        }
                    } catch (Throwable t) {
                        xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] bus dispatch error: " + t);
                    }
                    return chain.proceed();
                }
            });
            xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc
                    + "] hooked " + e0.getDeclaringClass().getSimpleName() + "#" + e0.getName());
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc + "] hook bus dispatch failed: " + t);
            failedHooks.add("公交引导(ExtBusGuideInfoManager)");
        }
    }

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static volatile long sLastOemRealtimeMs = 0L;
    private static volatile String sLastOemRealtimeJson = "";
    private static volatile boolean sBusNavActive = false;
    private static volatile boolean sPendingInitialRealtime = false;
    private static volatile Object sBusOemGuideInstance;
    private static volatile Method sBusOemOnRealtimeMethod;
    private static final ThreadLocal<Boolean> sInBusOnRealtime = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> sInRtBusTimerCallback = new ThreadLocal<>();
    private static volatile WeakReference<Object> sLastBsdWidget;
    private static volatile Method sBsdUpdateRtBusMethod;
    private static volatile Method sBusTimerCancelMethod;
    private static volatile long sLastRtBusTickMs = 0L;
    private static volatile Runnable sRtBusKeepaliveTask;
    private static volatile Object sSavedBusLeg;
    private static volatile int sSavedBusStepIndex = 0;
    private static volatile Method sFindBusStepsMethod;
    private static volatile Method sProcessPushRtMethod;
    private static final class BindBsdlSnapshot {
        final int routeIndex;
        final int stepIndex;
        final int stationIndexInStep;
        final boolean hasPassedForBsdl;
        final long updatedElapsedMs;

        BindBsdlSnapshot(int routeIndex, int stepIndex, int stationIndexInStep,
                         boolean hasPassedForBsdl, long updatedElapsedMs) {
            this.routeIndex = routeIndex;
            this.stepIndex = stepIndex;
            this.stationIndexInStep = stationIndexInStep;
            this.hasPassedForBsdl = hasPassedForBsdl;
            this.updatedElapsedMs = updatedElapsedMs;
        }
    }

    private static final long BSDL_SNAPSHOT_MAX_AGE_MS = 15_000L;
    private static final long BSDL_PASSED_HOLD_MS = 3_000L;
    private static final long BSDL_PASSED_MAX_GAP_MS = 10_000L;
    private static final Object BSDL_LOCK = new Object();
    private static final java.util.concurrent.ConcurrentHashMap<Integer, BindBsdlSnapshot> sLatestBsdlByRoute =
            new java.util.concurrent.ConcurrentHashMap<Integer, BindBsdlSnapshot>();
    private static volatile Field sBusOemRouteIndexField;
    private static volatile Method sStationGetIndexInStep;
    private static String sLastBusBindJson = "";
    private static int sLastBusBindStepIndex = -1;
    private static boolean sLastBusBindSentConfirmed = false;
    private static int sPassedHoldStepIndex = -1;
    private static long sPassedHoldSinceMs = 0L;
    private static long sPassedHoldLastMs = 0L;
    private static String sLastLoggedBsdlDiag = "";

    private static volatile int sLastBusRouteIndex = 0;
    private static volatile Method sPosMgrGetInstance;
    private static volatile Method sPosMgrGetResult;
    private static volatile Field sPosResultMapField;
    private static volatile Method sBindDataGetStepIndex;
    private static volatile Method sBindDataGetStationBean;
    private static volatile Method sStationGetHasPassedForBsdl;

    private static void resetBsdlState() {
        sLatestBsdlByRoute.clear();
        synchronized (BSDL_LOCK) {
            sLastBusBindJson = "";
            sLastBusBindStepIndex = -1;
            sLastBusBindSentConfirmed = false;
            sPassedHoldStepIndex = -1;
            sPassedHoldSinceMs = 0L;
            sPassedHoldLastMs = 0L;
            sLastLoggedBsdlDiag = "";
        }
    }

    private static int readActiveBusRouteIndex() {
        final Field f = sBusOemRouteIndexField;
        if (f != null) {
            try {
                final int r = f.getInt(null);
                if (r >= 0) {
                    return r;
                }
            } catch (Throwable ignored) {
            }
        }
        return sLastBusRouteIndex;
    }

    private static String patchBindJsonHasPassed(String json, boolean passed, boolean confirmed) {
        if (json == null || json.isEmpty()) {
            return json;
        }
        try {
            final JSONObject root = new JSONObject(json);
            final JSONObject bind = root.optJSONObject("extBindDataInfo");
            if (bind == null) {
                return json;
            }
            bind.put("has_passed_for_bsdl", passed);
            if (confirmed) {
                bind.put("has_passed_confirmed", true);
            }
            return root.toString();
        } catch (Throwable ignored) {
            return json;
        }
    }

    private static void handleBusOemBindDataUpdate(Object bindData, Object routeIdxObj,
                                                   String proc, XposedInterface xp) {
        if (bindData == null || !(routeIdxObj instanceof Integer)) {
            return;
        }
        final int routeIdx = ((Integer) routeIdxObj).intValue();
        final int stepIndex;
        final Object station;
        final Boolean passed;
        final int stationIdx;
        try {
            stepIndex = invokeGetStepIndex(bindData);
            if (stepIndex < 0) {
                return;
            }
            station = invokeGetBindStationBean(bindData);
            if (station == null) {
                return;
            }
            passed = invokeGetHasPassedForBsdl(station);
            if (passed == null) {
                return;
            }
            stationIdx = invokeGetStationIndexInStep(station);
        } catch (Throwable ignored) {
            return;
        }
        final long nowMs = android.os.SystemClock.elapsedRealtime();
        sLatestBsdlByRoute.put(Integer.valueOf(routeIdx),
                new BindBsdlSnapshot(routeIdx, stepIndex, stationIdx, passed.booleanValue(), nowMs));
        final int activeRouteIdx = readActiveBusRouteIndex();
        if (!sBusNavActive || routeIdx != activeRouteIdx) {
            return;
        }
        String repushJson = null;
        synchronized (BSDL_LOCK) {
            if (stepIndex != sPassedHoldStepIndex) {
                sPassedHoldStepIndex = stepIndex;
                sPassedHoldSinceMs = 0L;
                sPassedHoldLastMs = 0L;
            }
            if (stationIdx == 0 && passed.booleanValue()) {
                if (sPassedHoldSinceMs <= 0L
                        || sPassedHoldLastMs <= 0L
                        || nowMs < sPassedHoldLastMs
                        || (nowMs - sPassedHoldLastMs) > BSDL_PASSED_MAX_GAP_MS) {
                    sPassedHoldSinceMs = nowMs;
                    sPassedHoldLastMs = nowMs;
                } else {
                    sPassedHoldLastMs = nowMs;
                    if ((nowMs - sPassedHoldSinceMs) > BSDL_PASSED_HOLD_MS
                            && sLastBusBindStepIndex == stepIndex
                            && !sLastBusBindSentConfirmed
                            && !sLastBusBindJson.isEmpty()) {
                        sLastBusBindSentConfirmed = true;
                        repushJson = sLastBusBindJson;
                    }
                }
            } else if (stationIdx == 0) {
                sPassedHoldSinceMs = 0L;
                sPassedHoldLastMs = 0L;
            }
        }
        if (repushJson != null) {
            final String patched = patchBindJsonHasPassed(repushJson, true, true);
            xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] repush confirmed boarding step=" + stepIndex);
            sendToOHealth(SCENE_BUS, 3, patched, proc, xp);
        }
    }

    private static void updateLastBusRouteIndex(String json) {
        try {
            final JSONObject root = new JSONObject(json);
            final JSONObject overview = root.optJSONObject("overviewInfo");
            if (overview != null && overview.has("route_index")) {
                sLastBusRouteIndex = overview.optInt("route_index", sLastBusRouteIndex);
            }
        } catch (Throwable ignored) {
        }
    }

    private static String enrichBindDataWithHasPassed(ClassLoader cl, String json,
                                                      XposedInterface xp) {
        if (cl == null || json == null || json.isEmpty()) {
            return json;
        }
        try {
            final JSONObject root = new JSONObject(json);
            final JSONObject bind = root.optJSONObject("extBindDataInfo");
            if (bind == null) {
                return json;
            }
            final int stepIndex = bind.optInt("step_index", -1);
            if (stepIndex < 0) {
                return json;
            }
            final int activeRoute = readActiveBusRouteIndex();
            final long nowMs = android.os.SystemClock.elapsedRealtime();
            Boolean passed = null;
            final BindBsdlSnapshot exactSnap = sLatestBsdlByRoute.get(Integer.valueOf(activeRoute));
            if (exactSnap != null
                    && exactSnap.stepIndex == stepIndex
                    && nowMs >= exactSnap.updatedElapsedMs
                    && (nowMs - exactSnap.updatedElapsedMs) < BSDL_SNAPSHOT_MAX_AGE_MS) {
                passed = Boolean.valueOf(exactSnap.hasPassedForBsdl);
            }
            if (passed == null) {
                for (BindBsdlSnapshot snap : sLatestBsdlByRoute.values()) {
                    if (snap != null
                            && snap.stepIndex == stepIndex
                            && nowMs >= snap.updatedElapsedMs
                            && (nowMs - snap.updatedElapsedMs) < BSDL_SNAPSHOT_MAX_AGE_MS) {
                        passed = Boolean.valueOf(snap.hasPassedForBsdl);
                        break;
                    }
                }
            }
            if (passed == null) {
                passed = readHasPassedForBsdl(cl, activeRoute, stepIndex);
            }
            final String outJson;
            final String diagToLog;
            synchronized (BSDL_LOCK) {
                final boolean confirmed = Boolean.TRUE.equals(passed)
                        && sPassedHoldStepIndex == stepIndex
                        && sPassedHoldSinceMs > 0L
                        && sPassedHoldLastMs > 0L
                        && nowMs >= sPassedHoldLastMs
                        && (nowMs - sPassedHoldLastMs) <= BSDL_PASSED_MAX_GAP_MS
                        && (nowMs - sPassedHoldSinceMs) > BSDL_PASSED_HOLD_MS;
                if (passed != null) {
                    bind.put("has_passed_for_bsdl", passed.booleanValue());
                }
                if (confirmed) {
                    bind.put("has_passed_confirmed", true);
                }
                outJson = root.toString();
                sLastBusBindJson = outJson;
                sLastBusBindStepIndex = stepIndex;
                sLastBusBindSentConfirmed = confirmed;
                final String diag = "[BAIDU_GUIDE] bind bsdl step=" + stepIndex
                        + " route=" + activeRoute
                        + " passed=" + passed
                        + " confirmed=" + confirmed;
                if (!diag.equals(sLastLoggedBsdlDiag)) {
                    sLastLoggedBsdlDiag = diag;
                    diagToLog = diag;
                } else {
                    diagToLog = null;
                }
            }
            if (diagToLog != null && xp != null) {
                xp.log(Log.INFO, TAG, diagToLog);
            }
            return outJson;
        } catch (Throwable ignored) {
            return json;
        }
    }

    private static Boolean readHasPassedForBsdl(ClassLoader cl, int routeIndex, int stepIndex) {
        try {
            Method getInst = sPosMgrGetInstance;
            Method getResult = sPosMgrGetResult;
            if (getInst == null || getResult == null) {
                final Class<?> mgrCls = Class.forName(CLS_BUS_POSITION_MANAGER, false, cl);
                getInst = mgrCls.getMethod("getInstance");
                getResult = mgrCls.getMethod("getPositionResult");
                getInst.setAccessible(true);
                getResult.setAccessible(true);
                sPosMgrGetInstance = getInst;
                sPosMgrGetResult = getResult;
            }
            final Object mgr = getInst.invoke(null);
            if (mgr == null) {
                return null;
            }
            final Object posResult = getResult.invoke(mgr);
            if (posResult == null) {
                return null;
            }
            Field mapField = sPosResultMapField;
            if (mapField == null) {
                mapField = posResult.getClass().getDeclaredField("mPositionResultHashMap");
                mapField.setAccessible(true);
                sPosResultMapField = mapField;
            }
            final Object mapObj = mapField.get(posResult);
            if (!(mapObj instanceof Map<?, ?>)) {
                return null;
            }
            final Map<?, ?> map = (Map<?, ?>) mapObj;
            if (map.isEmpty()) {
                return null;
            }
            Object bindData = map.get(Integer.valueOf(routeIndex));
            if (bindData != null) {
                final int bdStep = invokeGetStepIndex(bindData);
                if (bdStep != stepIndex) {
                    bindData = null;
                }
            }
            if (bindData == null) {
                for (Object cand : map.values()) {
                    if (cand != null && invokeGetStepIndex(cand) == stepIndex) {
                        bindData = cand;
                        break;
                    }
                }
            }
            if (bindData == null) {
                return null;
            }
            final Object station = invokeGetBindStationBean(bindData);
            if (station == null) {
                return null;
            }
            return invokeGetHasPassedForBsdl(station);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int invokeGetStepIndex(Object bindData) throws Exception {
        Method m = sBindDataGetStepIndex;
        if (m == null) {
            m = bindData.getClass().getMethod("getStepIndex");
            m.setAccessible(true);
            sBindDataGetStepIndex = m;
        }
        final Object v = m.invoke(bindData);
        return (v instanceof Integer) ? ((Integer) v).intValue() : -1;
    }

    private static Object invokeGetBindStationBean(Object bindData) throws Exception {
        Method m = sBindDataGetStationBean;
        if (m == null) {
            m = bindData.getClass().getMethod("getBindStationBean");
            m.setAccessible(true);
            sBindDataGetStationBean = m;
        }
        return m.invoke(bindData);
    }

    private static Boolean invokeGetHasPassedForBsdl(Object station) throws Exception {
        Method m = sStationGetHasPassedForBsdl;
        if (m == null) {
            m = station.getClass().getMethod("getHasPassedForBSDL");
            m.setAccessible(true);
            sStationGetHasPassedForBsdl = m;
        }
        final Object ret = m.invoke(station);
        return (ret instanceof Boolean) ? (Boolean) ret : null;
    }

    private static int invokeGetStationIndexInStep(Object station) {
        try {
            Method m = sStationGetIndexInStep;
            if (m == null) {
                m = station.getClass().getMethod("getStationIndexInStep");
                m.setAccessible(true);
                sStationGetIndexInStep = m;
            }
            final Object v = m.invoke(station);
            return (v instanceof Integer) ? ((Integer) v).intValue() : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static void hookBusOemRealtime(ClassLoader cl, final String proc, final XposedInterface xp) {
        try {
            final Class<?> mgrCls = Class.forName(CLS_BUS_GUIDE_MANAGER, false, cl);
            final List<Method> targets = new ArrayList<>();
            for (String mName : new String[]{"t0", "u0"}) {
                try {
                    final Method m = mgrCls.getDeclaredMethod(mName, List.class);
                    m.setAccessible(true);
                    targets.add(m);
                } catch (Throwable ignored) {
                }
            }
            if (targets.isEmpty()) {
                for (Method cand : mgrCls.getDeclaredMethods()) {
                    if (cand.getReturnType() != void.class
                            || cand.getParameterCount() != 1
                            || cand.getParameterTypes()[0] != List.class
                            || "o0".equals(cand.getName())) {
                        continue;
                    }
                    cand.setAccessible(true);
                    targets.add(cand);
                }
            }
            if (targets.isEmpty()) {
                xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc + "] BusOemRealtime target not found");
                return;
            }
            for (int i = 0; i < targets.size(); i++) {
                final Method target = targets.get(i);
                xp.hook(target).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        try {
                            if (!sBusNavActive) {
                                return chain.proceed();
                            }
                            final Object arg0 = chain.getArg(0);
                            if (arg0 instanceof List) {
                                final String json = serializeOemRealtimeList((List<?>) arg0);
                                if (json != null && !json.isEmpty()) {
                                    final long now = System.currentTimeMillis();
                                    if (!json.equals(sLastOemRealtimeJson)
                                            || (now - sLastOemRealtimeMs) >= 500L) {
                                        sLastOemRealtimeJson = json;
                                        sLastOemRealtimeMs = now;
                                        sendToOHealth(SCENE_BUS, 4, json, proc, xp);
                                    }
                                }
                            }
                        } catch (Throwable t) {
                            xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] oem realtime error: " + t);
                        }
                        return chain.proceed();
                    }
                });
                xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc
                        + "] hooked " + target.getDeclaringClass().getSimpleName()
                        + "#" + target.getName() + " (BusOemRealtimeInfo)");
            }
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc + "] hook BusOemRealtime failed: " + t);
        }
    }

    private static void hookBusOemRealtimeRefresh(ClassLoader cl, final String proc, final XposedInterface xp) {
        try {
            final Class<?> cls = Class.forName(CLS_BUS_OEM_GUIDE_MANAGER, false, cl);
            final Field instField = cls.getDeclaredField("INSTANCE");
            instField.setAccessible(true);
            sBusOemGuideInstance = instField.get(null);
            try {
                final Field rIdxField = cls.getDeclaredField("mRouteIndex");
                rIdxField.setAccessible(true);
                sBusOemRouteIndexField = rIdxField;
            } catch (Throwable ignored) {
            }

            final Method onRt = cls.getDeclaredMethod("onRealtimeInfo");
            onRt.setAccessible(true);
            sBusOemOnRealtimeMethod = onRt;

            try {
                for (Method cand : cls.getDeclaredMethods()) {
                    if ("findBusSteps".equals(cand.getName()) && cand.getParameterCount() == 2) {
                        cand.setAccessible(true);
                        sFindBusStepsMethod = cand;
                    } else if ("processAndPushRealtimeInfo".equals(cand.getName())
                            && cand.getParameterCount() == 1) {
                        cand.setAccessible(true);
                        sProcessPushRtMethod = cand;
                    } else if ("onBindDataUpdate".equals(cand.getName())
                            && cand.getParameterCount() == 2
                            && cand.getParameterTypes()[1] == int.class) {
                        cand.setAccessible(true);
                        xp.hook(cand).intercept(new XposedInterface.Hooker() {
                            @Override
                            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                                try {
                                    handleBusOemBindDataUpdate(
                                            chain.getArg(0), chain.getArg(1), proc, xp);
                                } catch (Throwable ignored) {
                                }
                                return chain.proceed();
                            }
                        });
                        xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc
                                + "] hooked BusOemGuideManager#onBindDataUpdate");
                    } else if ("access$setLeg$p".equals(cand.getName())
                            && cand.getParameterCount() == 1) {
                        cand.setAccessible(true);
                        xp.hook(cand).intercept(new XposedInterface.Hooker() {
                            @Override
                            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                                final Object v = chain.getArg(0);
                                if (v != null) {
                                    sSavedBusLeg = v;
                                }
                                return chain.proceed();
                            }
                        });
                    } else if ("access$setStepIndex$p".equals(cand.getName())
                            && cand.getParameterCount() == 1) {
                        cand.setAccessible(true);
                        xp.hook(cand).intercept(new XposedInterface.Hooker() {
                            @Override
                            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                                final Object v = chain.getArg(0);
                                if (v instanceof Integer && (Integer) v >= 0) {
                                    sSavedBusStepIndex = (Integer) v;
                                }
                                return chain.proceed();
                            }
                        });
                    }
                }
            } catch (Throwable t) {
                xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc
                        + "] hook BusOemGuideManager helpers failed: " + t);
            }

            final Method needBack = cls.getDeclaredMethod("isNeedRealTimeBusOnBack");
            needBack.setAccessible(true);
            xp.hook(needBack).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    if (sBusNavActive) {
                        return true;
                    }
                    return chain.proceed();
                }
            });
            xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc
                    + "] hooked BusOemGuideManager#isNeedRealTimeBusOnBack()");

            xp.hook(onRt).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    if (!sBusNavActive) {
                        return chain.proceed();
                    }
                    final Object rIdx = readStaticFieldObj(cls, "mRouteIndex");
                    final Object sIdx = readStaticFieldObj(cls, "stepIndex");
                    final Object legObj = readStaticFieldObj(cls, "leg");
                    final int routeIdx = rIdx instanceof Integer ? (Integer) rIdx : -1;
                    final int stepIdx = sIdx instanceof Integer ? (Integer) sIdx : -1;
                    if (routeIdx >= 0 && legObj != null) {
                        sSavedBusLeg = legObj;
                        if (stepIdx >= 0) {
                            sSavedBusStepIndex = stepIdx;
                        }
                        sInBusOnRealtime.set(Boolean.TRUE);
                        try {
                            return chain.proceed();
                        } finally {
                            sInBusOnRealtime.remove();
                        }
                    }

                    Object fallbackLeg = sSavedBusLeg;
                    final int fallbackStep = Math.max(0, sSavedBusStepIndex);
                    if (fallbackLeg == null) {
                        fallbackLeg = resolveLegFromWidget();
                    }
                    if (fallbackLeg != null && sBusOemGuideInstance != null
                            && sFindBusStepsMethod != null && sProcessPushRtMethod != null) {
                        try {
                            final Object steps = sFindBusStepsMethod.invoke(
                                    sBusOemGuideInstance, fallbackLeg, fallbackStep);
                            if (steps != null) {
                                sProcessPushRtMethod.invoke(sBusOemGuideInstance, steps);
                            }
                            return null;
                        } catch (Throwable t) {
                            xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc
                                    + "] onRealtimeInfo fallback failed: " + t);
                        }
                    }
                    sInBusOnRealtime.set(Boolean.TRUE);
                    try {
                        return chain.proceed();
                    } finally {
                        sInBusOnRealtime.remove();
                    }
                }
            });
            try {
                for (Method cand : cls.getDeclaredMethods()) {
                    if ("onNavEndUpdate".equals(cand.getName()) && cand.getParameterCount() == 1) {
                        cand.setAccessible(true);
                        xp.hook(cand).intercept(new XposedInterface.Hooker() {
                            @Override
                            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                                final Object legObj = readStaticFieldObj(cls, "leg");
                                if (legObj != null) {
                                    sSavedBusLeg = legObj;
                                }
                                final Object sIdxObj = readStaticFieldObj(cls, "stepIndex");
                                if (sIdxObj instanceof Integer && (Integer) sIdxObj >= 0) {
                                    sSavedBusStepIndex = (Integer) sIdxObj;
                                }
                                try {
                                    return chain.proceed();
                                } finally {
                                    final Object reasonObj = chain.getArg(0);
                                    final String reasonStr = reasonObj != null
                                            ? String.valueOf(reasonObj) : "";
                                    if ("USER_CANCEL".equals(reasonStr)
                                            || "ARRIVE_DESTINATION".equals(reasonStr)) {
                                        sSavedBusLeg = null;
                                        sSavedBusStepIndex = 0;
                                    }
                                }
                            }
                        });
                        xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc
                                + "] hooked BusOemGuideManager#onNavEndUpdate");
                        break;
                    }
                }
            } catch (Throwable t) {
                xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc
                        + "] hook onNavEndUpdate failed: " + t);
            }
            try {
                final Method otherNavi = cls.getDeclaredMethod("isOtherNaviBindSuccess");
                otherNavi.setAccessible(true);
                xp.hook(otherNavi).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (sBusNavActive && Boolean.TRUE.equals(sInBusOnRealtime.get())) {
                            return false;
                        }
                        return chain.proceed();
                    }
                });
                xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc
                        + "] hooked BusOemGuideManager#onRealtimeInfo/isOtherNaviBindSuccess");
            } catch (Throwable t) {
                xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc
                        + "] hook isOtherNaviBindSuccess failed: " + t);
            }
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc
                    + "] hook BusOemRealtimeRefresh failed: " + t);
        }
    }

    private static void hookBusRealtimeTimer(ClassLoader cl, final String proc, final XposedInterface xp) {
        // Block A: 步行导航或详情页不在栈顶时，允许定时器回调触发实时公交/地铁 HTTP 刷新，并捕获 BSDWidget2 实例供保活兜底
        try {
            final Class<?> cbCls = Class.forName(CLS_BSD_TIMER_CALLBACK, false, cl);
            final Class<?> ctrlCls = Class.forName(CLS_BSD_PAGE_CONTROLLER, false, cl);
            final Method onReminded = cbCls.getDeclaredMethod("onReminded", Context.class);
            onReminded.setAccessible(true);
            final Method isAtTop = ctrlCls.getDeclaredMethod("isBusSolutionDetailPageAtTop");
            isAtTop.setAccessible(true);

            try {
                final Class<?> widgetCls = Class.forName(CLS_BSD_WIDGET2, false, cl);
                final Method updateRtBus = widgetCls.getDeclaredMethod("updateRtBus", int.class);
                updateRtBus.setAccessible(true);
                sBsdUpdateRtBusMethod = updateRtBus;

                final Method onStart = widgetCls.getDeclaredMethod("onStart");
                onStart.setAccessible(true);
                xp.hook(onStart).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        final Object self = chain.getThisObject();
                        if (self != null) {
                            sLastBsdWidget = new WeakReference<>(self);
                            if (sBusNavActive) {
                                scheduleRtBusKeepalive(xp);
                            }
                        }
                        return chain.proceed();
                    }
                });

                final Method onDestroyExit = widgetCls.getDeclaredMethod("onDestroyWhenExitPage");
                onDestroyExit.setAccessible(true);
                xp.hook(onDestroyExit).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        sLastBsdWidget = null;
                        return chain.proceed();
                    }
                });
                xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc
                        + "] hooked BSDWidget2#onStart/onDestroyWhenExitPage");
            } catch (Throwable t) {
                xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc
                        + "] hook BSDWidget2 lifecycle failed: " + t);
            }

            xp.hook(onReminded).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    if (!sBusNavActive) {
                        return chain.proceed();
                    }
                    sLastRtBusTickMs = System.currentTimeMillis();
                    if (sLastBsdWidget == null || sLastBsdWidget.get() == null) {
                        final Object owner = readFieldObj(chain.getThisObject(), "this$0");
                        if (owner != null) {
                            sLastBsdWidget = new WeakReference<>(owner);
                        }
                    }
                    sInRtBusTimerCallback.set(Boolean.TRUE);
                    try {
                        return chain.proceed();
                    } finally {
                        sInRtBusTimerCallback.remove();
                    }
                }
            });
            xp.hook(isAtTop).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    if (sBusNavActive && Boolean.TRUE.equals(sInRtBusTimerCallback.get())) {
                        return true;
                    }
                    return chain.proceed();
                }
            });
            xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc
                    + "] hooked BSDWidget2$MyTimerCallback#onReminded/isBusSolutionDetailPageAtTop");
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc
                    + "] hook BusRealtimeTimer callback failed: " + t);
        }

        // Block B: 将实时公交/地铁列表刷新间隔封顶为 <= 10 秒，并在公交导航期间阻止其它页面取消全局刷新定时器
        try {
            final Class<?> utilCls = Class.forName(CLS_BUS_TIMER_UTIL, false, cl);
            Method getInterval = null;
            try {
                final Class<?> busCls = Class.forName("com.baidu.entity.pb.Bus", false, cl);
                getInterval = utilCls.getDeclaredMethod("getRtbusUpdateInterval", busCls);
            } catch (Throwable ignored) {
                for (Method cand : utilCls.getDeclaredMethods()) {
                    if ("getRtbusUpdateInterval".equals(cand.getName())
                            && cand.getParameterCount() == 1
                            && cand.getReturnType() == int.class) {
                        getInterval = cand;
                        break;
                    }
                }
            }
            if (getInterval != null) {
                getInterval.setAccessible(true);
                xp.hook(getInterval).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        final Object ret = chain.proceed();
                        if (ret instanceof Integer) {
                            final int sec = (Integer) ret;
                            if (sec <= 0) {
                                return sBusNavActive ? MAX_RT_BUS_INTERVAL_SEC : ret;
                            }
                            if (sec > MAX_RT_BUS_INTERVAL_SEC) {
                                return MAX_RT_BUS_INTERVAL_SEC;
                            }
                        }
                        return ret;
                    }
                });
                xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc
                        + "] hooked BusSolutionTimerUtil#getRtbusUpdateInterval (<= "
                        + MAX_RT_BUS_INTERVAL_SEC + "s)");
            } else {
                xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc
                        + "] BusSolutionTimerUtil#getRtbusUpdateInterval not found");
            }

            try {
                final Method cancelTimer = utilCls.getDeclaredMethod("cancelRefreshTimer");
                cancelTimer.setAccessible(true);
                sBusTimerCancelMethod = cancelTimer;
                xp.hook(cancelTimer).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (sBusNavActive) {
                            return null;
                        }
                        return chain.proceed();
                    }
                });
                xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc
                        + "] hooked BusSolutionTimerUtil#cancelRefreshTimer");
            } catch (Throwable t) {
                xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc
                        + "] hook cancelRefreshTimer failed: " + t);
            }
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc
                    + "] hook BusSolutionTimerUtil failed: " + t);
        }
    }

    private static synchronized void scheduleRtBusKeepalive(final XposedInterface xp) {
        if (!sBusNavActive || sRtBusKeepaliveTask != null) {
            return;
        }
        if (sLastRtBusTickMs == 0L) {
            sLastRtBusTickMs = System.currentTimeMillis();
        }
        final Runnable task = new Runnable() {
            @Override
            public void run() {
                if (!sBusNavActive || sRtBusKeepaliveTask != this) {
                    return;
                }
                final long now = System.currentTimeMillis();
                if ((now - sLastRtBusTickMs) >= RT_BUS_STALE_MS) {
                    final WeakReference<Object> ref = sLastBsdWidget;
                    final Object widget = ref != null ? ref.get() : null;
                    final Method update = sBsdUpdateRtBusMethod;
                    if (widget != null && update != null) {
                        sLastRtBusTickMs = now;
                        try {
                            update.invoke(widget, 2);
                        } catch (Throwable t) {
                            xp.log(Log.WARN, TAG,
                                    "[BAIDU_GUIDE] keepalive updateRtBus failed: " + t);
                        }
                    }
                }
                if (sBusNavActive && sRtBusKeepaliveTask == this) {
                    MAIN_HANDLER.postDelayed(this, RT_BUS_KEEPALIVE_MS);
                }
            }
        };
        sRtBusKeepaliveTask = task;
        MAIN_HANDLER.postDelayed(task, RT_BUS_KEEPALIVE_MS);
    }

    private static Object resolveLegFromWidget() {
        try {
            final WeakReference<Object> ref = sLastBsdWidget;
            final Object widget = ref != null ? ref.get() : null;
            if (widget == null) {
                return null;
            }
            final Object ctrl = readFieldObj(widget, "mController");
            if (ctrl == null) {
                return null;
            }
            final Object model = callZeroArg(ctrl, "getBSDPModel");
            if (model == null) {
                return null;
            }
            final Object idxObj = readFieldObj(model, "mCurrentRouteIndex");
            final int routeIdx = idxObj instanceof Integer ? Math.max(0, (Integer) idxObj) : 0;
            Object bus = callZeroArg(model, "getOriginBus");
            if (bus == null) {
                bus = callZeroArg(model, "getBus");
            }
            if (bus == null) {
                return null;
            }
            final Object routes = bus.getClass().getMethod("getRoutes", int.class).invoke(bus, routeIdx);
            if (routes == null) {
                return null;
            }
            try {
                return routes.getClass().getMethod("getLegs", int.class).invoke(routes, 0);
            } catch (Throwable ignored) {
                final Object legsList = callZeroArg(routes, "getLegsList");
                if (legsList instanceof List && !((List<?>) legsList).isEmpty()) {
                    return ((List<?>) legsList).get(0);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void stopRtBusKeepalive() {
        final Runnable task;
        synchronized (BaiduTransitHook.class) {
            task = sRtBusKeepaliveTask;
            sRtBusKeepaliveTask = null;
            sLastRtBusTickMs = 0L;
            sSavedBusLeg = null;
            sSavedBusStepIndex = 0;
        }
        if (task != null) {
            MAIN_HANDLER.removeCallbacks(task);
        }
        final Method cancel = sBusTimerCancelMethod;
        if (!sBusNavActive && cancel != null) {
            try {
                cancel.invoke(null);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void triggerBusRealtimeRefresh(long delayMs, final XposedInterface xp) {
        final Object inst = sBusOemGuideInstance;
        final Method onRt = sBusOemOnRealtimeMethod;
        if (inst == null || onRt == null) {
            return;
        }
        MAIN_HANDLER.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!sBusNavActive) {
                    return;
                }
                try {
                    onRt.invoke(inst);
                } catch (Throwable t) {
                    xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] triggerBusRealtimeRefresh failed: " + t);
                }
            }
        }, delayMs);
    }

    private static String serializeOemRealtimeList(List<?> list) {
        if (list == null || list.isEmpty()) {
            return null;
        }
        final JSONArray arr = new JSONArray();
        for (int i = 0; i < list.size(); i++) {
            final Object item = list.get(i);
            if (item == null || !CLS_BUS_OEM_REALTIME_INFO.equals(item.getClass().getName())) {
                continue;
            }
            final JSONObject obj = new JSONObject();
            try {
                Object typeObj = callZeroArg(item, "r");
                if (typeObj == null) typeObj = readFieldObj(item, "a");
                obj.put("type", typeObj != null ? String.valueOf(typeObj) : "");

                String line = firstStr(callZeroArg(item, "i"), readFieldObj(item, "b"));
                if (line.isEmpty()) {
                    line = firstStr(callZeroArg(item, "j"), readFieldObj(item, "c"));
                }
                obj.put("line_name", line);
                obj.put("station_name", firstStr(readFieldObj(item, "e")));

                Object remStopsObj = callZeroArg(item, "n");
                if (remStopsObj == null) remStopsObj = readFieldObj(item, "r");
                obj.put("remain_station_num",
                        remStopsObj instanceof Number ? ((Number) remStopsObj).intValue() : -1);

                obj.put("remain_time", firstStr(callZeroArg(item, "o"), readFieldObj(item, "o")));
                obj.put("arrive_time", firstStr(callZeroArg(item, "c"), readFieldObj(item, "y")));
                obj.put("arrive_schedule", firstStr(callZeroArg(item, "b"), readFieldObj(item, "x")));

                Object arrStatusObj = callZeroArg(item, "a");
                if (arrStatusObj == null) arrStatusObj = readFieldObj(item, "s");
                obj.put("arrival_status",
                        arrStatusObj instanceof Number ? ((Number) arrStatusObj).intValue() : 0);

                obj.put("etw_text", firstStr(callZeroArg(item, "e"), readFieldObj(item, "k")));
                Object etwTimeObj = callZeroArg(item, "f");
                if (etwTimeObj == null) etwTimeObj = readFieldObj(item, "j");
                obj.put("etw_time",
                        etwTimeObj instanceof Number ? ((Number) etwTimeObj).intValue() : -1);

                obj.put("headway", firstStr(callZeroArg(item, "h"), readFieldObj(item, "g")));
                Object stepIdxObj = readFieldObj(item, "A");
                obj.put("step_index",
                        stepIdxObj instanceof Number ? ((Number) stepIdxObj).intValue() : -1);

                Object hasVehObj = callZeroArg(item, "g");
                obj.put("has_vehicle", Boolean.TRUE.equals(hasVehObj));
                arr.put(obj);
            } catch (Throwable ignored) {
            }
        }
        if (arr.length() == 0) {
            return null;
        }
        try {
            final JSONObject root = new JSONObject();
            root.put("oemRealtimeList", arr);
            return root.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object callZeroArg(Object obj, String methodName) {
        try {
            final Method m = obj.getClass().getMethod(methodName);
            return m.invoke(obj);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object readStaticFieldObj(Class<?> cls, String fieldName) {
        try {
            final Field f = cls.getDeclaredField(fieldName);
            f.setAccessible(true);
            return f.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object readFieldObj(Object obj, String fieldName) {
        try {
            final Field f = obj.getClass().getDeclaredField(fieldName);
            f.setAccessible(true);
            return f.get(obj);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String firstStr(Object... values) {
        for (int i = 0; i < values.length; i++) {
            if (values[i] instanceof String) {
                final String t = ((String) values[i]).trim();
                if (!t.isEmpty() && !"null".equalsIgnoreCase(t)) {
                    return t;
                }
            }
        }
        return "";
    }

    private static void hookInnerClientDispatches(ClassLoader cl, Class<?> subscribeTypeClass,
                                                  Method toJson, String proc, XposedInterface xp,
                                                  List<String> failedHooks) {
        if (toJson != null) {
            hookSimpleUpdate("b0", CLS_WALK_GUIDE_INFO, "inner_walk", SCENE_WALK, toJson, cl, proc, xp, failedHooks);
            hookSimpleUpdate("Y", CLS_CAR_GUIDE_INFO, "inner_car", SCENE_CAR, toJson, cl, proc, xp, failedHooks);
            hookSimpleUpdate("Z", CLS_CAR_TRAFFIC_INFO, "inner_car_traffic", SCENE_CAR_TRAFFIC, toJson, cl, proc, xp, failedHooks);
        }
        hookCruiseDispatch(cl, proc, xp);
        hookWalkTrafficLight(cl, proc, xp);
        if (subscribeTypeClass != null) {
            hookSendEnd(subscribeTypeClass, cl, proc, xp, failedHooks);
        }
    }

    private static void hookExtGuideServiceDestroy(ClassLoader cl, String proc, XposedInterface xp) {
        try {
            final Class<?> svcCls = Class.forName(CLS_EXT_GUIDE_SERVICE, false, cl);
            final Method onDestroy = svcCls.getDeclaredMethod("onDestroy");
            onDestroy.setAccessible(true);
            xp.hook(onDestroy).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    try {
                        sBusNavActive = false;
                        sPendingInitialRealtime = false;
                        stopRtBusKeepalive();
                        sWalkNavActive = false;
                        sLastEnabledWalkHandle = 0L;
                        sLastWalkEnableAttemptMs = 0L;
                        sWalkTrafficConfirmed = false;
                        sLoggedFirstWalkTrafficPush = false;
                        sLastWalkTrafficJson = "";
                        sLastWalkTrafficSentMs = 0L;
                        disableWalkTrafficLight();
                        sendToOHealth(SCENE_END, 0, END_ALL, proc, xp);
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                }
            });
            xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc + "] hooked ExtGuideService#onDestroy()");
        } catch (Throwable ignored) {
        }
    }

    private static void hookSimpleUpdate(String methodName, String argClassName, String dexKitKey,
                                         String scene, Method toJson, ClassLoader cl,
                                         String proc, XposedInterface xp, List<String> failedHooks) {
        try {
            final Class<?> argClass = Class.forName(argClassName, false, cl);
            final Method m = resolveMethod(cl, CLS_INNER_CLIENT, methodName, dexKitKey, argClass);
            if (m == null) {
                failedHooks.add(scene + "(" + dexKitKey + ")");
                return;
            }
            xp.hook(m).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    try {
                        final Object info = chain.getArg(0);
                        if (info != null) {
                            if (SCENE_WALK.equals(scene)) {
                                final boolean wasWalkActive = sWalkNavActive;
                                sWalkNavActive = true;
                                final long nowWalk = System.currentTimeMillis();
                                if (!wasWalkActive
                                        || sLastEnabledWalkHandle == 0L
                                        || (!sWalkTrafficConfirmed
                                        && (nowWalk - sLastWalkEnableAttemptMs) >= WALK_ENABLE_RETRY_MS)
                                        || ((nowWalk - sLastWalkTrafficSentMs) >= WALK_ENABLE_REARM_MS
                                        && (nowWalk - sLastWalkEnableAttemptMs) >= WALK_ENABLE_REARM_MS)) {
                                    enableWalkTrafficLight(null, xp, true);
                                }
                            }
                            final String json = serializeJson(toJson, info);
                            if (json != null && !json.isEmpty()) {
                                sendToOHealth(scene, 0, json, proc, xp);
                            }
                        }
                    } catch (Throwable t) {
                        xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] " + scene + " dispatch error: " + t);
                    }
                    return chain.proceed();
                }
            });
            xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc + "] hooked "
                    + m.getDeclaringClass().getSimpleName() + "#" + m.getName() + " -> " + scene);
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc + "] hook " + scene + " failed: " + t);
            failedHooks.add(scene + "(" + dexKitKey + ")");
        }
    }

    private static void hookCruiseDispatch(ClassLoader cl, String proc, XposedInterface xp) {
        try {
            final Class<?> infoClass = Class.forName(CLS_CRUISE_LIGHT_INFO, false, cl);
            final Method a0 = resolveMethod(cl, CLS_INNER_CLIENT, "a0", "inner_cruise", infoClass);
            final Method toCruiseJson = resolveMethod(cl, CLS_CRUISE_HELPER, "c", "cruise_to_json", infoClass);
            if (a0 == null || toCruiseJson == null) {
                return;
            }
            xp.hook(a0).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    try {
                        final Object info = chain.getArg(0);
                        if (info == null) {
                            sendToOHealth(SCENE_END, 0, SUBSCRIBE_CRUISE, proc, xp);
                        } else {
                            final Object jObj = toCruiseJson.invoke(null, info);
                            final String json = (jObj instanceof String) ? (String) jObj : null;
                            if (json == null || json.isEmpty() || "{}".equals(json)) {
                                sendToOHealth(SCENE_END, 0, SUBSCRIBE_CRUISE, proc, xp);
                            } else {
                                sendToOHealth(SCENE_CRUISE, 0, json, proc, xp);
                            }
                        }
                    } catch (Throwable t) {
                        xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] cruise dispatch error: " + t);
                    }
                    return chain.proceed();
                }
            });
            xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc + "] hooked "
                    + a0.getDeclaringClass().getSimpleName() + "#" + a0.getName() + " -> cruise");
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc + "] hook cruise failed: " + t);
        }
    }

    private static void hookWalkTrafficLight(ClassLoader cl, String proc, XposedInterface xp) {
        try {
            final Class<?> jniCls = Class.forName(CLS_WALK_JNI_CONTROL, false, cl);
            final Class<?> navCls = Class.forName(CLS_WNAVIGATOR, false, cl);
            try {
                final Method setEnable = jniCls.getDeclaredMethod(
                        "setEnableTrafficLightOutData", long.class, boolean.class);
                setEnable.setAccessible(true);
                sWalkSetEnableMethod = setEnable;
                xp.hook(setEnable).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        final Object self = chain.getThisObject();
                        final Object arg0 = chain.getArg(0);
                        final Object arg1 = chain.getArg(1);
                        final long handle = arg0 instanceof Long ? ((Long) arg0).longValue() : 0L;
                        final boolean req = arg1 instanceof Boolean && ((Boolean) arg1).booleanValue();
                        if (self != null) {
                            sWalkJniControl = self;
                        }
                        if (handle != 0L) {
                            sWalkNativeHandle = handle;
                        }
                        if (!req && !Boolean.TRUE.equals(sAllowDisableWalkTraffic.get())) {
                            return chain.proceed(new Object[]{Long.valueOf(handle), Boolean.TRUE});
                        }
                        return chain.proceed();
                    }
                });
                xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc + "] hooked JNIGuidanceControl#setEnableTrafficLightOutData");
            } catch (Throwable t) {
                xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc + "] hook setEnableTrafficLightOutData failed: " + t.getClass().getSimpleName());
            }

            try {
                final Method getData = jniCls.getDeclaredMethod("getTrafficLightOutData", long.class);
                getData.setAccessible(true);
                xp.hook(getData).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        final Object self = chain.getThisObject();
                        final Object arg0 = chain.getArg(0);
                        final long handle = arg0 instanceof Long ? ((Long) arg0).longValue() : 0L;
                        if (self != null) {
                            sWalkJniControl = self;
                        }
                        if (handle != 0L) {
                            sWalkNativeHandle = handle;
                        }
                        final Object ret = chain.proceed();
                        try {
                            final String json = ret instanceof String ? (String) ret : null;
                            if (json == null || json.isEmpty() || "{}".equals(json)) {
                                if (!sLastWalkTrafficJson.isEmpty()) {
                                    sLastWalkTrafficJson = "";
                                    sLastWalkTrafficSentMs = 0L;
                                    sendToOHealth(SCENE_WALK_TRAFFIC, 0, "{}", proc, xp);
                                }
                            } else {
                                sWalkTrafficConfirmed = true;
                                final long now = System.currentTimeMillis();
                                if (!json.equals(sLastWalkTrafficJson)
                                        || (now - sLastWalkTrafficSentMs) >= 2_500L) {
                                    sLastWalkTrafficJson = json;
                                    sLastWalkTrafficSentMs = now;
                                    if (!sLoggedFirstWalkTrafficPush) {
                                        sLoggedFirstWalkTrafficPush = true;
                                        xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] walk_tl first push json=" + json);
                                    }
                                    sendToOHealth(SCENE_WALK_TRAFFIC, 0, json, proc, xp);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        return ret;
                    }
                });
                xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc + "] hooked JNIGuidanceControl#getTrafficLightOutData");
            } catch (Throwable t) {
                xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc + "] hook getTrafficLightOutData failed: " + t.getClass().getSimpleName());
            }

            try {
                final Method startRouteGuide = jniCls.getDeclaredMethod("startRouteGuide", long.class);
                startRouteGuide.setAccessible(true);
                xp.hook(startRouteGuide).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        final Object ret = chain.proceed();
                        try {
                            final Object self = chain.getThisObject();
                            final Object arg0 = chain.getArg(0);
                            final long handle = arg0 instanceof Long ? ((Long) arg0).longValue() : 0L;
                            if (self != null) {
                                sWalkJniControl = self;
                            }
                            if (handle != 0L) {
                                sWalkNativeHandle = handle;
                            }
                            sWalkTrafficConfirmed = false;
                            sLastEnabledWalkHandle = 0L;
                            if (handle != 0L) {
                                enableWalkTrafficLight(null, xp, true);
                            }
                        } catch (Throwable ignored) {
                        }
                        return ret;
                    }
                });
                xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc + "] hooked JNIGuidanceControl#startRouteGuide");
            } catch (Throwable t) {
                xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc + "] hook startRouteGuide failed: " + t.getClass().getSimpleName());
            }

            try {
                final Method getGuidance = navCls.getDeclaredMethod("getNaviGuidance");
                getGuidance.setAccessible(true);
                xp.hook(getGuidance).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        final Object g = chain.proceed();
                        if (g != null) {
                            sWalkGuidanceRef = new java.lang.ref.WeakReference<Object>(g);
                            final long nowG = System.currentTimeMillis();
                            if (sLastEnabledWalkHandle == 0L
                                    || (sWalkNavActive
                                    && !sWalkTrafficConfirmed
                                    && (nowG - sLastWalkEnableAttemptMs) >= WALK_ENABLE_RETRY_MS)) {
                                enableWalkTrafficLight(g, xp, false);
                            }
                        }
                        return g;
                    }
                });
                xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc + "] hooked WNavigator#getNaviGuidance");
            } catch (Throwable t) {
                xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc + "] hook WNavigator#getNaviGuidance failed: " + t.getClass().getSimpleName());
            }
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc + "] walk traffic light hooks skipped: " + t.getClass().getSimpleName());
        }
    }

    private static void enableWalkTrafficLight(Object guidance, XposedInterface xp, boolean force) {
        sLastWalkEnableAttemptMs = System.currentTimeMillis();
        Object g = guidance != null ? guidance : sWalkGuidanceRef.get();
        if (g == null) {
            try {
                final Context ctx = resolveContext();
                if (ctx != null) {
                    final Class<?> navCls = Class.forName(CLS_WNAVIGATOR, false, ctx.getClassLoader());
                    final Object nav = navCls.getMethod("getInstance").invoke(null);
                    if (nav != null) {
                        g = navCls.getMethod("getNaviGuidance").invoke(nav);
                        if (g != null) {
                            sWalkGuidanceRef = new java.lang.ref.WeakReference<Object>(g);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        Object jniObj = sWalkJniControl;
        long handle = 0L;
        if (g != null) {
            try {
                final Field[] fields = g.getClass().getDeclaredFields();
                for (int i = 0; i < fields.length; i++) {
                    final Field f = fields[i];
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    if (f.getType() == long.class && "A".equals(f.getName())) {
                        f.setAccessible(true);
                        handle = f.getLong(g);
                    } else if (jniObj == null && CLS_WALK_JNI_CONTROL.equals(f.getType().getName())) {
                        f.setAccessible(true);
                        jniObj = f.get(g);
                    }
                }
                if (jniObj != null) {
                    sWalkJniControl = jniObj;
                }
                if (handle != 0L) {
                    sWalkNativeHandle = handle;
                }
            } catch (Throwable ignored) {
            }
        }
        if (handle == 0L) {
            handle = sWalkNativeHandle;
        }
        if (!force && handle != 0L && handle == sLastEnabledWalkHandle && sWalkTrafficConfirmed) {
            return;
        }
        final boolean logEnable = (handle != sLastEnabledWalkHandle);
        final Method setM = sWalkSetEnableMethod;
        if (jniObj != null && handle != 0L && setM != null) {
            try {
                setM.invoke(jniObj, Long.valueOf(handle), Boolean.TRUE);
                sLastEnabledWalkHandle = handle;
                if (logEnable && xp != null) {
                    xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] walk_tl enabled handle=" + handle);
                }
                return;
            } catch (Throwable ignored) {
            }
        }
        if (g != null && handle != 0L) {
            try {
                final Method x0 = g.getClass().getDeclaredMethod("x0", boolean.class);
                x0.setAccessible(true);
                x0.invoke(g, Boolean.TRUE);
                sLastEnabledWalkHandle = handle;
                if (logEnable && xp != null) {
                    xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] walk_tl enabled via x0 handle=" + handle);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void disableWalkTrafficLight() {
        final Object jniObj = sWalkJniControl;
        final long handle = sWalkNativeHandle;
        final Method setM = sWalkSetEnableMethod;
        if (jniObj == null || handle == 0L || setM == null) {
            return;
        }
        sAllowDisableWalkTraffic.set(Boolean.TRUE);
        try {
            setM.invoke(jniObj, Long.valueOf(handle), Boolean.FALSE);
        } catch (Throwable ignored) {
        } finally {
            sAllowDisableWalkTraffic.remove();
        }
    }

    private static void hookSendEnd(Class<?> subscribeTypeClass, ClassLoader cl,
                                    String proc, XposedInterface xp, List<String> failedHooks) {
        final Method sendEnd = resolveMethod(cl, CLS_INNER_CLIENT, "O", "inner_send_end",
                subscribeTypeClass, String.class);
        if (sendEnd == null) {
            failedHooks.add("导航结束(inner_send_end)");
            return;
        }
        try {
            xp.hook(sendEnd).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    try {
                        final Object subType = chain.getArg(0);
                        final String val = subType != null ? readFieldString(subType, "mValue") : null;
                        if (val != null && ALLOWED_SUBSCRIBES.contains(val)) {
                            if (SUBSCRIBE_BUS.equals(val)) {
                                sBusNavActive = false;
                                sPendingInitialRealtime = false;
                                stopRtBusKeepalive();
                            } else if (SUBSCRIBE_WALK.equals(val)) {
                                sWalkNavActive = false;
                                sLastEnabledWalkHandle = 0L;
                                sLastWalkEnableAttemptMs = 0L;
                                sWalkTrafficConfirmed = false;
                                sLoggedFirstWalkTrafficPush = false;
                                sLastWalkTrafficJson = "";
                                sLastWalkTrafficSentMs = 0L;
                                disableWalkTrafficLight();
                            }
                            sendToOHealth(SCENE_END, 0, val, proc, xp);
                        }
                    } catch (Throwable t) {
                        xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] sendEnd dispatch error: " + t);
                    }
                    return chain.proceed();
                }
            });
            xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc + "] hooked "
                    + sendEnd.getDeclaringClass().getSimpleName() + "#" + sendEnd.getName());
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "[BAIDU_GUIDE] [" + proc + "] hook sendEnd failed: " + t);
            failedHooks.add("导航结束(inner_send_end)");
        }
    }

    private static String serializeJson(Method toJson, Object obj) throws Exception {
        final Object jObj = toJson.invoke(null, obj);
        if (!(jObj instanceof String)) {
            return null;
        }
        final String json = (String) jObj;
        if (json.length() > MAX_PAYLOAD) {
            return null;
        }
        return json;
    }

    private static void ensureSyncReceiver(Context ctx) {
        if (ctx == null || !sSyncReceiverRegistered.compareAndSet(false, true)) {
            return;
        }
        try {
            final android.content.BroadcastReceiver receiver = new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null
                            || !dev.ohealth.bridge.miums.NavProbeProtocol.ACTION_REQUEST_SYNC
                                    .equals(intent.getAction())) {
                        return;
                    }
                    repushAllSessions("request_sync");
                }
            };
            final android.content.IntentFilter filter = new android.content.IntentFilter(
                    dev.ohealth.bridge.miums.NavProbeProtocol.ACTION_REQUEST_SYNC);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(receiver, filter);
            }
        } catch (Throwable ignored) {
            sSyncReceiverRegistered.set(false);
        }
    }

    private static void repushSession(String mainScene, String reason) {
        final String scene;
        final int type;
        final String payload;
        final String proc;
        final XposedInterface xp;
        final String sessionId;
        synchronized (PROBE_LOCK) {
            ActiveSession s = ACTIVE_SESSIONS.get(mainScene);
            if (s == null || s.payload.isEmpty()) {
                return;
            }
            scene = s.scene;
            type = s.type;
            payload = s.payload;
            proc = s.proc;
            xp = s.xp;
            sessionId = s.navSessionId;
        }
        if (xp != null) {
            xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] repush session reason=" + reason
                    + " scene=" + scene + " session=" + sessionId);
            sendToOHealth(scene, type, payload, proc, xp);
        }
    }

    private static void repushAllSessions(String reason) {
        final List<String> keys;
        synchronized (PROBE_LOCK) {
            keys = new ArrayList<String>(ACTIVE_SESSIONS.keySet());
        }
        for (String key : keys) {
            repushSession(key, reason);
        }
    }

    private static void sendToOHealth(String scene, int type, String payload,
                                      String proc, XposedInterface xp) {
        final Context ctx = resolveContext();
        if (ctx == null) {
            return;
        }
        ensureSyncReceiver(ctx);
        final String sessionId;
        synchronized (PROBE_LOCK) {
            if (SCENE_END.equals(scene)) {
                boolean endAll = END_ALL.equals(payload)
                        || (payload != null && payload.contains("\"scene\":\"*\""));
                String endedSession = "";
                if (endAll) {
                    ACTIVE_SESSIONS.clear();
                } else if (payload != null) {
                    java.util.Iterator<Map.Entry<String, ActiveSession>> it =
                            ACTIVE_SESSIONS.entrySet().iterator();
                    while (it.hasNext()) {
                        Map.Entry<String, ActiveSession> entry = it.next();
                        if (payload.contains("\"scene\":\"" + entry.getKey() + "\"")) {
                            endedSession = entry.getValue().navSessionId;
                            it.remove();
                        }
                    }
                }
                sessionId = endedSession;
            } else {
                String mainScene = mainSceneFor(scene);
                ActiveSession s = ACTIVE_SESSIONS.get(mainScene);
                if (s == null) {
                    s = new ActiveSession(mainScene, java.util.UUID.randomUUID().toString());
                    ACTIVE_SESSIONS.put(mainScene, s);
                }
                boolean isTrafficSub = SCENE_WALK_TRAFFIC.equals(scene)
                        || SCENE_CAR_TRAFFIC.equals(scene);
                if (!isTrafficSub || s.payload.isEmpty()) {
                    s.scene = scene == null ? "" : scene;
                    s.type = type;
                    s.payload = payload == null ? "" : payload;
                    s.proc = proc == null ? "" : proc;
                    s.xp = xp;
                }
                sessionId = s.navSessionId;
            }
        }
        final Intent intent = new Intent(ACTION);
        intent.setPackage(OHEALTH_PKG);
        intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        intent.putExtra("scene", scene);
        intent.putExtra("type", type);
        intent.putExtra("json", payload);
        intent.putExtra("sentAt", android.os.SystemClock.elapsedRealtime());
        intent.putExtra("navSessionId", sessionId);
        final android.os.Bundle hostBundle = new android.os.Bundle();
        hostBundle.putBinder("hostToken", HOST_TOKEN);
        intent.putExtra("hostBundle", hostBundle);
        if (Build.VERSION.SDK_INT >= 34) {
            final BroadcastOptions options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true);
            ctx.sendBroadcast(intent, null, options.toBundle());
        } else {
            ctx.sendBroadcast(intent);
        }
        xp.log(Log.INFO, TAG, "[BAIDU_GUIDE] [" + proc + "] sent scene=" + scene
                + ", type=" + type + ", len=" + (payload == null ? 0 : payload.length()));
    }

    private static Context resolveContext() {
        if (sAppContext != null) {
            return sAppContext;
        }
        try {
            final Class<?> at = Class.forName("android.app.ActivityThread");
            final Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) {
                sAppContext = ((Context) app).getApplicationContext();
                return sAppContext != null ? sAppContext : (Context) app;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Class<?> findClassOrNull(String name, ClassLoader cl) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String readFieldString(Object obj, String fieldName) {
        try {
            final Field f = obj.getClass().getDeclaredField(fieldName);
            f.setAccessible(true);
            final Object v = f.get(obj);
            return v instanceof String ? (String) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String currentProcessName() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            final String p = Application.getProcessName();
            if (p != null) {
                return p;
            }
        }
        return BAIDU_MAP_PKG;
    }
}

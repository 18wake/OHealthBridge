/* Adapted from OHealth Fluid Unlock, MIT License.
 * Copyright (c) 2026 OHealth Fluid Unlock contributors.
 * See META-INF/OHealthFluidUnlock-LICENSE.txt.
 */
package dev.ohealth.bridge.fluid;

import android.app.BroadcastOptions;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import dev.ohealth.bridge.Config;
import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;

/** 读取百度地图已经生成的导航更新。 */
public final class BaiduTransitHook {
    public static final String BAIDU_MAP_PKG = "com.baidu.BaiduMap";
    static final String ACTION = "dev.ohealth.bridge.action.BAIDU_GUIDANCE";
    static final String SCENE_BUS = "bus";
    static final String SCENE_WALK = "walk";
    static final String SCENE_CAR = "car";
    static final String SCENE_CAR_TRAFFIC = "car_traffic";
    static final String SCENE_CRUISE = "cruise";
    static final String SCENE_END = "end";
    static final String END_ALL = "*";
    static final String SUBSCRIBE_BUS = "busGuideInfo";
    static final String SUBSCRIBE_WALK = "walkGuideInfo";
    static final String SUBSCRIBE_CAR = "carGuideInfo";
    static final String SUBSCRIBE_CRUISE = "cruiseTrafficLightInfo";
    static final int MAX_PAYLOAD = 380_000;

    private static final String BASE = "com.baidu.baidumaps.desktopwidget.walkinfo.";
    private static final String CLIENT = "v0";
    private static final String TAG = "OHealthBridge.BaiduSource";

    private BaiduTransitHook() {
    }

    public static void install() {
        if (Build.VERSION.SDK_INT < 34) {
            return;
        }
        Method json = find("ExtGuideInfoUtils", "i", Object.class);
        if (json != null && (!Modifier.isStatic(json.getModifiers()) || json.getReturnType() != String.class)) {
            json = null;
        }
        Class<?> busInfo = type("ExtBusGuideInfo");
        Method busType = find("ExtBusGuideInfo", "i");
        if (busType != null && busType.getReturnType() != int.class) {
            busType = null;
        }
        boolean bus = busType != null && watch("ExtBusGuideInfoManager", "e0", busInfo,
                SCENE_BUS, json, busType);
        boolean walk = watch(CLIENT, "b0", type("ExtGuideInfo"), SCENE_WALK, json, null);
        boolean car = watch(CLIENT, "Y", type("ExtCarGuideInfo"), SCENE_CAR, json, null);
        boolean traffic = watch(CLIENT, "Z", type("ExtCarTrafficInfo"), SCENE_CAR_TRAFFIC, json, null);
        Class<?> cruiseInfo = type("ExtCruiseTrafficLightInfo");
        Method cruiseJson = cruiseInfo == null ? null : find("p0", "c", cruiseInfo);
        if (cruiseJson != null && (!Modifier.isStatic(cruiseJson.getModifiers())
                || cruiseJson.getReturnType() != String.class)) {
            cruiseJson = null;
        }
        boolean cruise = watch(CLIENT, "a0", cruiseInfo, SCENE_CRUISE, cruiseJson, null);
        Class<?> subscribe = type("ExtGuideClientManager$SubscribeType");
        Method end = subscribe == null ? null : find(CLIENT, "O", subscribe, String.class);
        boolean endHook = end != null && Xp.hookMethod(end, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                Object name = Xp.getObjectField(chain.getArg(0), "mValue");
                if (SUBSCRIBE_BUS.equals(name) || SUBSCRIBE_WALK.equals(name)
                        || SUBSCRIBE_CAR.equals(name) || SUBSCRIBE_CRUISE.equals(name)) {
                    send(SCENE_END, 0, (String) name);
                }
                return PROCEED;
            }
        });
        Method destroy = find("ExtGuideService", "onDestroy");
        if (destroy != null && destroy.getDeclaringClass().getName().equals(BASE + "ExtGuideService")) {
            Xp.hookMethod(destroy, new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    send(SCENE_END, 0, END_ALL);
                    return PROCEED;
                }
            });
        }
        Xp.log(TAG, "observing bus=" + bus + " walk=" + walk + " car=" + car
                + " traffic=" + traffic + " cruise=" + cruise + " end=" + endHook);
    }

    private static boolean watch(String owner, String method, Class<?> arg,
                                 String scene, Method json, Method type) {
        Method update = arg == null ? null : find(owner, method, arg);
        return update != null && json != null && Xp.hookMethod(update, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                try {
                    Object info = chain.getArg(0);
                    String payload = info == null ? null : (String) json.invoke(null, info);
                    if (payload != null && !payload.isEmpty() && !"{}".equals(payload)) {
                        send(scene, type == null ? 0 : (Integer) type.invoke(info), payload);
                    } else if (SCENE_CRUISE.equals(scene)) {
                        send(SCENE_END, 0, SUBSCRIBE_CRUISE);
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    Xp.log(TAG, "update skipped " + e.getClass().getSimpleName());
                }
                return PROCEED;
            }
        });
    }

    private static Class<?> type(String name) {
        try {
            return Xp.findClass(BASE + name);
        } catch (ClassNotFoundException ignored) {
            return null;
        }
    }

    private static Method find(String owner, String method, Class<?>... args) {
        Class<?> type = type(owner);
        if (type == null) {
            return null;
        }
        try {
            return Xp.findMethodExact(type, method, args);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static void send(String scene, int type, String payload) {
        if (payload.length() > MAX_PAYLOAD) {
            return;
        }
        try {
            Class<?> thread = Class.forName("android.app.ActivityThread");
            Context context = (Context) thread.getMethod("currentApplication").invoke(null);
            if (context == null) {
                return;
            }
            Intent event = new Intent(ACTION).setPackage(Config.TARGET_PKG);
            event.putExtra("scene", scene).putExtra("type", type).putExtra("json", payload);
            BroadcastOptions options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true);
            context.sendBroadcast(event, null, options.toBundle());
        } catch (ReflectiveOperationException | RuntimeException e) {
            Xp.log(TAG, "send skipped " + e.getClass().getSimpleName());
        }
    }
}

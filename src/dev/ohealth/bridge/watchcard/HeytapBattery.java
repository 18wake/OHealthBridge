/* Adapted from WatchBridge (酷安@无心者眠) for OHealthBridge. */
package dev.ohealth.bridge.watchcard;

import android.content.pm.ApplicationInfo;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 在 {@code com.heytap.health} 进程采集手表真实电量、MAC 与型号，写入 {@link WatchStateProvider}
 * （集成自 WatchBridge，致谢：酷安@无心者眠）。
 */
public final class HeytapBattery {

    private static final String TAG = "OHealthBridge.WatchCard";
    private static final long REPUBLISH_MS = 60000L;

    private static final Map<String, Integer> LAST_PCT = new HashMap<>();
    private static final Map<String, Long> LAST_TS = new HashMap<>();
    private static volatile boolean sInstalled;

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
        Log.i(TAG, "HeytapBattery installed proc=" + processName + " groups=" + groups);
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

            final Method isBatM = findOneArgMethod(extCls, targets.isBatteryMethod);
            final Method parseFromM = findStaticOneArgMethod(infoCls, targets.batteryParseFromMethod, byte[].class);
            final Method getPctM = findZeroArgMethod(infoCls, targets.batteryGetPercentMethod);
            if (isBatM == null || parseFromM == null || getPctM == null) {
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
                if (pts.length < 2 || pts[0] != String.class) {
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
                                        publish((String) arg0, pct, null);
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
                if (!setName.equals(m.getName())) {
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
                            publish(readDeviceMac(self), pct, readStringField(self, "deviceMarketName"));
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
                if (!getName.equals(m.getName()) || m.getParameterTypes().length != 0) {
                    continue;
                }
                m.setAccessible(true);
                module.hook(m).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object res = chain.proceed();
                        try {
                            Object self = chain.getThisObject();
                            int pct = res instanceof Number ? ((Number) res).intValue() : -1;
                            publish(readDeviceMac(self), pct, readStringField(self, "deviceMarketName"));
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

    private static void publish(String mac, int pct, String model) {
        if (mac == null || mac.isEmpty() || pct < 0 || pct > 100) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (LAST_PCT) {
            Integer last = LAST_PCT.get(mac);
            Long ts = LAST_TS.get(mac);
            if (last != null && last == pct && ts != null && now - ts < REPUBLISH_MS) {
                return;
            }
            LAST_PCT.put(mac, pct);
            LAST_TS.put(mac, now);
        }
        WatchState.publishBattery(mac, pct, model);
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

    private static Method findOneArgMethod(Class<?> cls, String name) {
        for (Method m : cls.getDeclaredMethods()) {
            if (name.equals(m.getName()) && m.getParameterTypes().length == 1) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    private static Method findStaticOneArgMethod(Class<?> cls, String name, Class<?> paramType) {
        try {
            Method m = cls.getDeclaredMethod(name, paramType);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }
}

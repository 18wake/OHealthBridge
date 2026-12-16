package dev.ohealth.bridge.clock;

import android.content.Context;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.util.Diag;

/**
 * ClockLinkManager / AlarmDataController 解析器 (支持 6.7.x - 6.10.x)。
 *
 * 旧版 (6.7 - 6.9):
 *  - 6.9.x: AlarmDataController 为 Kotlin lazy 属性, 公开 getMAlarmDataController();
 *  - 6.7.x: init(Context) 网关内直接赋值字段 mAlarmDataController;
 *  - 兜底: mAlarmDataController$delegate (kotlin.Lazy) 调 getValue()。
 *
 * 新版 (6.10+): 类名被 R8 混淅
 *  - ClockLinkManager -> com.heytap.wearable.watch.clock.manager.f
 *      字段 a/b/c 均为 kotlin.Lazy: a->AlarmDataController(d), b->Global(g), c->Third(h)
 *  - AlarmDataController -> com.heytap.wearable.watch.clock.manager.d
 *      方法名保留: alarmClockRing(PlatformClockInfo) / dismissClock(J) / snoozeClock(J)
 */
public final class ClockLink {

    private static final String TAG = "OHealthBridge.ClockLink";
    private static final String CLM = "com.heytap.wearable.watch.clock.manager.ClockLinkManager";
    private static final String ADC = "com.heytap.wearable.watch.clock.manager.AlarmDataController";
    private static final String NEW_CLM = "com.heytap.wearable.watch.clock.manager.f";
    private static final String NEW_ADC = "com.heytap.wearable.watch.clock.manager.d";

    private static boolean sLoggedUnavailable = false;

    private ClockLink() {
    }

    /** 主界面 onResume 时预热: 提前物化单例与控制器 */
    public static void warmUp() {
        getAlarmController(null);
    }

    /** 判断对象是否具备 alarmClockRing(PlatformClockInfo) 能力 */
    private static boolean looksLikeAlarmController(Object o) {
        if (o == null) {
            return false;
        }
        try {
            Class<?> info = Xp.findClass("com.coloros.platformalarmclock.PlatformClockInfo");
            o.getClass().getMethod("alarmClockRing", info);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 取 AlarmDataController 实例(按版本多策略)。
     * @param context 可空; 仅旧版 init(Context) 需要
     */
    public static Object getAlarmController(Context context) {
        Object found = null;

        // ---- 旧版 (6.7 - 6.9) ----
        try {
            Class<?> clmCls = Xp.findClass(CLM);
            Object clm = resolveManager(clmCls);

            // 策略1: 6.9.x getter (lazy 自动创建)
            try {
                Method m = clmCls.getMethod("getMAlarmDataController");
                Object r = m.invoke(clm);
                if (r != null) {
                    Diag.record("clocklink", "strategy1 ok");
                    found = r;
                }
            } catch (Throwable ignored) {
            }

            // 策略2: 直接字段 (6.7.x)
            if (found == null) {
                found = getFieldValue(clm, "mAlarmDataController");
                if (found != null) {
                    Diag.record("clocklink", "strategy2 ok");
                }
            }

            // 策略3: 旧版 init(Context) 赋值后再读
            if (found == null && context != null && hasMethod(clmCls, "init", Context.class)) {
                Xp.callMethod(clm, "init", context);
                found = getFieldValue(clm, "mAlarmDataController");
                if (found == null) {
                    // 旧版网关在 OPPO 分支内, 手动 new 并赋值
                    Object created = Xp.newInstance(Xp.findClass(ADC));
                    trySetField(clm, "mContext", context);
                    trySetField(clm, "mAlarmDataController", created);
                    found = created;
                }
                if (found != null) {
                    Diag.record("clocklink", "strategy3 ok");
                }
            }

            // 策略4: lazy delegate
            if (found == null) {
                Object delegate = getFieldValue(clm, "mAlarmDataController$delegate");
                if (delegate != null) {
                    found = Xp.callMethod(delegate, "getValue");
                    if (found != null) {
                        Diag.record("clocklink", "strategy4 ok");
                    }
                }
            }
        } catch (Throwable ignoredOld) {
            // 新版下旧类名不存在, 正常
        }

        if (found != null) {
            return found;
        }

        // ---- 新版 (6.10+): ClockLinkManager (DexKit / manager.f) INSTANCE + kotlin.Lazy 字段 ----
        try {
            Class<?> f = dev.ohealth.bridge.Targets.clockLinkManagerClass();
            Object inst = Xp.getStaticObjectField(f, "INSTANCE");
            if (inst != null) {
                for (Field fl : f.getDeclaredFields()) {
                    if (!"kotlin.Lazy".equals(fl.getType().getName())) {
                        continue;
                    }
                    fl.setAccessible(true);
                    Object lazy = fl.get(inst);
                    if (lazy == null) {
                        continue;
                    }
                    Object ctrl = Xp.callMethod(lazy, "getValue");
                    if (looksLikeAlarmController(ctrl)) {
                        Diag.record("clocklink", "strategy5 ok(field=" + fl.getName() + ")");
                        return ctrl;
                    }
                }
            }
        } catch (Throwable t) {
            Diag.record("clocklink", "strategy5 failed: " + t);
        }

        // ---- 新版兜底: 直接实例化 AlarmDataController (DexKit / manager.d) ----
        try {
            Object ctrl = Xp.newInstance(dev.ohealth.bridge.Targets.alarmControllerClass());
            if (ctrl != null) {
                Diag.record("clocklink", "strategy6 ok(direct new)");
                return ctrl;
            }
        } catch (Throwable t) {
            Diag.record("clocklink", "strategy6 failed: " + t);
        }

        if (!sLoggedUnavailable) {
            sLoggedUnavailable = true;
            Xp.log(TAG, "getAlarmController: all strategies failed");
        }
        return null;
    }

    /**
     * 解析 ClockLinkManager 单例。
     *  - 6.9.x: Kotlin object, 静态字段 INSTANCE, 无 getInstance() 方法
     *  - 6.7.x: 静态 getInstance()
     */
    private static Object resolveManager(Class<?> clmCls) {
        Object m = Xp.getStaticObjectField(clmCls, "INSTANCE");
        if (m != null) {
            Diag.record("clocklink", "singleton=INSTANCE");
            return m;
        }
        m = Xp.callStaticMethod(clmCls, "getInstance");
        if (m != null) {
            Diag.record("clocklink", "singleton=getInstance");
        }
        return m;
    }

    private static Object getFieldValue(Object o, String name) {
        try {
            return Xp.getObjectField(o, name);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void trySetField(Object o, String name, Object value) {
        try {
            Xp.setObjectField(o, name, value);
        } catch (Throwable ignored) {
        }
    }

    private static boolean hasMethod(Class<?> c, String name, Class<?>... params) {
        try {
            c.getMethod(name, params);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}

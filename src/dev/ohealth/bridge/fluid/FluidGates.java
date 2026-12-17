/* Adapted from OHealth Fluid Unlock, MIT License.
 * Copyright (c) 2026 OHealth Fluid Unlock contributors.
 * See META-INF/OHealthFluidUnlock-LICENSE.txt.
 */
package dev.ohealth.bridge.fluid;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import dev.ohealth.bridge.Config;
import dev.ohealth.bridge.CoreDexResolver;
import dev.ohealth.bridge.Targets;
import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.util.Diag;
import io.github.libxposed.api.XposedInterface;

/**
 * OPPO 健康流体云闸门、兼容降级禁用、指示窗刷新、震动档位覆写、forceAbandon 解除与设置页解锁。
 */
public final class FluidGates {

    private static final String TAG = "OHealthBridge.Fluid";
    private static final Set<String> GATE_LOGGED = ConcurrentHashMap.newKeySet();
    private static volatile boolean sInstalled = false;

    private FluidGates() {
    }

    public static void install(ClassLoader cl, XposedInterface xp, boolean isMainProcess) {
        if (cl == null || xp == null) {
            return;
        }
        synchronized (FluidGates.class) {
            if (sInstalled) {
                return;
            }
            sInstalled = true;
        }
        hookGates(cl, xp);
        InAppFluidDetailPage.installWatchSendGate(cl, xp);
        if (isMainProcess) {
            FluidSettingsGate.install(cl, xp);
            CrashGuard.install(cl, xp);
            scheduleOHealthHealthCheck(cl);
        }
        Diag.record("fluid_gates", "installed main=" + isMainProcess);
    }

    private static void scheduleOHealthHealthCheck(ClassLoader cl) {
        try {
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        final Context ctx = OHealthCompat.appContext();
                        if (ctx == null) {
                            return;
                        }
                        final List<String> failed = new ArrayList<>();
                        if (OHealthCompat.resolveDoInject(cl) == null) {
                            failed.add("ExternalFluidCloudInjector#doInject");
                        }
                        if (OHealthCompat.resolveDoRemove(cl) == null) {
                            failed.add("ExternalFluidCloudInjector#doRemove");
                        }
                        if (OHealthCompat.resolveConvertFluidNew(cl) == null) {
                            failed.add("ConverterWorker#convertFluidNew");
                        }
                        HookAlertNotifier.notifyIfFailed(ctx, "OPPO 健康", Config.TARGET_PKG, failed);
                    } catch (Throwable ignored) {
                    }
                }
            }, 4000L);
        } catch (Throwable ignored) {
        }
    }

    private static void hookGates(ClassLoader cl, XposedInterface xp) {
        // 1) Seedling 支持判定的总入口
        hookBool(cl, xp, "com.oplus.pantanal.seedling.util.BaseTool$Companion",
                "isSupport$seedling_support_manualRelease",
                "android.content.Context", "java.lang.String", "java.lang.String", "long");

        // 2) 真正决定 is_fluid_cloud_support 的 UMS 特性查询
        hookBool(cl, xp, "com.oplus.seedling.sdk.utils.SeedlingIntentUtil",
                "isSupportFeatureFromUms",
                "android.content.Context", "java.lang.String", "java.lang.String");

        // 3) 对外暴露的流体云支持查询（FluidViewModel#loadData 内需返回 false 以跳过 Pantanal Content SDK 查询）
        hookSeedlingFluidCloud(cl, xp);
        hookBool(cl, xp, "com.oplus.pantanal.seedling.util.SeedlingTool",
                "isSupportFluidCloud", "android.content.Context");

        // 4) 能力判定：接口默认方法（6.9.40 未混淆路径）
        final String base = "com.heytap.health.watch.notification.NotificationBaseAbility$Info";
        hookBool(cl, xp, base, "isSupportFluid");
        hookBool(cl, xp, base, "isSupportSecondFluid");
        hookInt(cl, xp, base, "isDeviceSupportFluid", 1);

        // 4b) 能力判定：DexKit 动态定位 (6.11.10 / 6.13.2+ R8 混淆路径)
        CoreDexResolver.Targets dex = Targets.coreDex();
        if (dex != null && !dex.fluidSupportClass.isEmpty() && !dex.fluidSupportMethod.isEmpty()) {
            hookBool(cl, xp, dex.fluidSupportClass, dex.fluidSupportMethod);
        } else {
            hookBool(cl, xp, "zs.h1", "n3");
        }
        if (dex != null && !dex.fluidSecondSupportClass.isEmpty() && !dex.fluidSecondSupportMethod.isEmpty()) {
            hookBool(cl, xp, dex.fluidSecondSupportClass, dex.fluidSecondSupportMethod);
        } else {
            hookBool(cl, xp, "com.heytap.health.watch.notification.t0", "H1");
        }
        if (dex != null && !dex.fluidDeviceSupportClass.isEmpty() && !dex.fluidDeviceSupportMethod.isEmpty()) {
            hookInt(cl, xp, dex.fluidDeviceSupportClass, dex.fluidDeviceSupportMethod, 1);
        } else {
            hookInt(cl, xp, "com.heytap.health.watch.notification.t0", "q", 1);
        }

        // 4c) 禁用 compat 降级闸门（isNewPbFieldCompat / op.g1#o3 / zs.f1#o3）
        if (dex != null && !dex.fluidCompatClass.isEmpty() && !dex.fluidCompatMethod.isEmpty()) {
            hookFalse(cl, xp, dex.fluidCompatClass, dex.fluidCompatMethod);
        } else {
            hookFalse(cl, xp, "zs.f1", "o3");
        }
        hookFalse(cl, xp, base, "isNewPbFieldCompat");
        hookFalse(cl, xp, "com.heytap.health.watch.notification.impl.ability.NotificationAbility$Info",
                "isNewPbFieldCompat");

        // 4d) 禁用 travel / game fluid 能力闸门（external.a#a 在 op.g1#r3/q3 为 false 时直接丢弃出行/游戏流体云）
        if (dex != null && !dex.fluidTravelSupportClass.isEmpty() && !dex.fluidTravelSupportMethod.isEmpty()) {
            hookBool(cl, xp, dex.fluidTravelSupportClass, dex.fluidTravelSupportMethod);
        }
        if (dex != null && !dex.fluidGameSupportClass.isEmpty() && !dex.fluidGameSupportMethod.isEmpty()) {
            hookBool(cl, xp, dex.fluidGameSupportClass, dex.fluidGameSupportMethod);
        }

        // 5) 具体实现类
        final String[] impls = {
                "com.heytap.health.watch.notification.impl.ability.NotificationAbility$Info",
                "com.heytap.health.deviceability.NotificationBaseAbilityDevice",
                "com.heytap.health.deviceability.NotificationAbilityDevice",
                "com.heytap.health.deviceability.DeviceEntranceAbilityDevice",
                "com.heytap.health.deviceability.OobeAbilityDevice",
                "com.heytap.health.deviceability.MoreSettingItemAbilityDevice",
        };
        for (String impl : impls) {
            hookBool(cl, xp, impl, "isSupportFluid");
            hookBool(cl, xp, impl, "isSupportSecondFluid");
            hookInt(cl, xp, impl, "isDeviceSupportFluid", 1);
        }

        // 6) 兜底：FluidManager.supportFluid = true
        hookSupportFlag(cl, xp);

        // 7) 震动档位覆写
        hookNotifyLevel(cl, xp);

        // 8) 桌面指示窗持续刷新
        hookForceIndicator(cl, xp);

        // 9) 解除 forceAbandon 强制屏蔽
        hookUnblockForceAbandon(cl, xp);
    }

    private static void hookUnblockForceAbandon(ClassLoader cl, XposedInterface xp) {
        final String clsName = "com.heytap.health.watch.notification.impl.module.NotificationConfigBean";
        try {
            final Class<?> cls = Class.forName(clsName, false, cl);
            final Method m = cls.getDeclaredMethod("getForceAbandon");
            m.setAccessible(true);
            xp.hook(m).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) {
                    return Collections.emptyList();
                }
            });
            Xp.log(TAG, "hooked forceAbandon: " + clsName + "#getForceAbandon() -> emptyList()");
        } catch (Throwable t) {
            logSoft("hookUnblockForceAbandon", clsName + "#getForceAbandon", t);
        }
    }

    private static void hookForceIndicator(ClassLoader cl, XposedInterface xp) {
        final String protoBuilder = "com.heytap.health.watch.notification.SeedingCardStyleProto$Builder";
        try {
            final Class<?> bc = Class.forName(protoBuilder, false, cl);
            final Method setInd = bc.getDeclaredMethod("setUpdateIndicator", int.class);
            setInd.setAccessible(true);
            xp.hook(setInd).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    final Object arg0 = chain.getArg(0);
                    if (arg0 instanceof Integer && ((Integer) arg0) == 1) {
                        return chain.proceed(new Object[]{2});
                    }
                    return chain.proceed();
                }
            });
            Xp.log(TAG, "hooked indicator: SeedingCardStyleProto$Builder#setUpdateIndicator(1->2)");
        } catch (Throwable t) {
            logSoft("hookForceIndicator", protoBuilder + "#setUpdateIndicator", t);
        }

        final String cls = "com.heytap.health.watch.notification.impl.transceiver.convert.ConverterWorker";
        try {
            final Class<?> c = Class.forName(cls, false, cl);
            Method target = null;
            for (Method m : c.getDeclaredMethods()) {
                if ("isDuplicateFluidSeedingCard".equals(m.getName()) && m.getReturnType() == boolean.class) {
                    if (target != null) return;
                    target = m;
                }
            }
            if (target == null) {
                logSoft("hookForceIndicator", cls + "#isDuplicateFluidSeedingCard",
                        new NoSuchMethodException("not found"));
                return;
            }
            target.setAccessible(true);
            xp.hook(target).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    final Object result = chain.proceed();
                    for (Object arg : chain.getArgs()) {
                        if (arg != null
                                && arg.getClass().getName().contains("SeedingCardStyleProto$Builder")) {
                            try {
                                arg.getClass().getMethod("setUpdateIndicator", int.class)
                                        .invoke(arg, 2);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    return result;
                }
            });
            Xp.log(TAG, "hooked indicator: " + cls + "#isDuplicateFluidSeedingCard -> updateIndicator=2");
        } catch (Throwable t) {
            logSoft("hookForceIndicator", cls + "#isDuplicateFluidSeedingCard", t);
        }
    }

    private static void hookNotifyLevel(ClassLoader cl, XposedInterface xp) {
        final String cls = "com.heytap.health.watch.notification.impl.fluid.external"
                + ".ExternalFluidCloudInjector";
        try {
            final Class<?> c = Class.forName(cls, false, cl);
            final Method m = c.getDeclaredMethod("normalizeFluidBundle", Bundle.class, String.class);
            m.setAccessible(true);
            xp.hook(m).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    final Object result = chain.proceed();
                    if (result instanceof Bundle) {
                        applyDesiredNotifyLevel((Bundle) result);
                    }
                    return result;
                }
            });
            Xp.log(TAG, "hooked level : " + cls + "#normalizeFluidBundle");
        } catch (Throwable t) {
            logSoft("hookNotifyLevel", cls + "#normalizeFluidBundle", t);
        }

        try {
            final Method convM = OHealthCompat.resolveConvertFluidNew(cl);
            if (convM != null) {
                convM.setAccessible(true);
                xp.hook(convM).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        final Object arg1 = chain.getArg(1);
                        if (arg1 instanceof Bundle) {
                            applyDesiredNotifyLevel((Bundle) arg1);
                        }
                        return chain.proceed();
                    }
                });
                Xp.log(TAG, "hooked level : " + convM.getDeclaringClass().getName()
                        + "#" + convM.getName());
            }
        } catch (Throwable t) {
            logSoft("hookNotifyLevel", "ConverterWorker#convertFluidNew", t);
        }
    }

    private static void applyDesiredNotifyLevel(Bundle b) {
        if (b.containsKey(FluidCardPayload.NOTIFY_LEVEL_KEY)) {
            final int level = b.getInt(FluidCardPayload.NOTIFY_LEVEL_KEY, 1);
            b.putInt("KEY_NOTIFY_LEVEL", level);
            logOnce("normalizeFluidBundle", "[GATE] KEY_NOTIFY_LEVEL -> " + level
                    + " (injector would force 1)");
        }
    }

    private static void hookSupportFlag(ClassLoader cl, XposedInterface xp) {
        final String cls = "com.heytap.health.watch.notification.impl.fluid.FluidManager";
        try {
            final Class<?> c = Class.forName(cls, false, cl);
            final Method init = c.getDeclaredMethod("init");
            init.setAccessible(true);
            final Field flag = c.getDeclaredField("supportFluid");
            flag.setAccessible(true);

            xp.hook(init).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    final Object result = chain.proceed();
                    final Object self = chain.getThisObject();
                    if (self != null) {
                        try {
                            flag.setBoolean(self, true);
                            logOnce("FluidManager#init", "[GATE] FluidManager.supportFluid forced -> true"
                                    + " (original init()=" + result + ")");
                        } catch (Throwable t) {
                            Xp.log(TAG, "force supportFluid failed: " + t);
                        }
                    }
                    return result;
                }
            });
            Xp.log(TAG, "hooked flag  : " + cls + "#init -> supportFluid=true");
        } catch (Throwable t) {
            logSoft("hookSupportFlag", cls + "#init / supportFluid", t);
        }
    }

    private static void hookSeedlingFluidCloud(ClassLoader cl, XposedInterface xp) {
        final String className = "com.oplus.seedling.sdk.SeedlingSdk";
        final String methodName = "isSupportFluidCloud";
        final Method m = findMethod(cl, className, methodName, "android.content.Context");
        if (m == null || m.getReturnType() != boolean.class) {
            return;
        }
        xp.hook(m).intercept(new XposedInterface.Hooker() {
            @Override
            public Object intercept(XposedInterface.Chain chain) {
                final StackTraceElement[] stack = Thread.currentThread().getStackTrace();
                for (StackTraceElement frame : stack) {
                    if (frame.getClassName().startsWith(
                            "com.heytap.health.watch.notification.impl.ui.FluidViewModel")) {
                        logOnce(className + "#" + methodName + "#FluidViewModel",
                                "[GATE] SeedlingSdk#isSupportFluidCloud -> false (FluidViewModel skip pantanal sdk)");
                        return Boolean.FALSE;
                    }
                }
                String original;
                try {
                    original = String.valueOf(chain.proceed());
                } catch (Throwable t) {
                    original = "threw:" + t.getClass().getSimpleName();
                }
                logOnce(className + "#" + methodName,
                        "[GATE] " + className + "#" + methodName + " -> true (original=" + original + ")");
                return Boolean.TRUE;
            }
        });
        Xp.log(TAG, "hooked bool  : " + className + "#" + methodName + " -> stack-conditional");
    }

    private static void hookBool(ClassLoader cl, XposedInterface xp, String className,
                                 String methodName, String... paramTypes) {
        hookBoolValue(cl, xp, className, methodName, true, paramTypes);
    }

    private static void hookFalse(ClassLoader cl, XposedInterface xp, String className,
                                  String methodName, String... paramTypes) {
        hookBoolValue(cl, xp, className, methodName, false, paramTypes);
    }

    private static void hookBoolValue(ClassLoader cl, XposedInterface xp, String className,
                                      String methodName, boolean targetValue, String... paramTypes) {
        final Method m = findMethod(cl, className, methodName, paramTypes);
        if (m == null || m.getReturnType() != boolean.class) {
            return;
        }
        xp.hook(m).intercept(new XposedInterface.Hooker() {
            @Override
            public Object intercept(XposedInterface.Chain chain) {
                String original;
                try {
                    original = String.valueOf(chain.proceed());
                } catch (Throwable t) {
                    original = "threw:" + t.getClass().getSimpleName();
                }
                logOnce(className + "#" + methodName,
                        "[GATE] " + className + "#" + methodName + " -> " + targetValue
                                + " (original=" + original + ")");
                return Boolean.valueOf(targetValue);
            }
        });
        Xp.log(TAG, "hooked bool  : " + className + "#" + methodName + " -> " + targetValue);
    }

    private static void hookInt(ClassLoader cl, XposedInterface xp, String className,
                                String methodName, int value, String... paramTypes) {
        final Method m = findMethod(cl, className, methodName, paramTypes);
        if (m == null || m.getReturnType() != int.class) {
            return;
        }
        xp.hook(m).intercept(new XposedInterface.Hooker() {
            @Override
            public Object intercept(XposedInterface.Chain chain) {
                String original;
                try {
                    original = String.valueOf(chain.proceed());
                } catch (Throwable t) {
                    original = "threw:" + t.getClass().getSimpleName();
                }
                logOnce(className + "#" + methodName,
                        "[GATE] " + className + "#" + methodName + " -> " + value
                                + " (original=" + original + ")");
                return value;
            }
        });
        Xp.log(TAG, "hooked int   : " + className + "#" + methodName);
    }

    private static Method findMethod(ClassLoader cl, String className, String methodName, String... paramTypes) {
        Class<?> c;
        try {
            c = Class.forName(className, false, cl);
        } catch (Throwable t) {
            logSoft(className, methodName, t);
            return null;
        }

        try {
            final Method m = c.getDeclaredMethod(methodName, resolve(cl, paramTypes));
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException ignored) {
        } catch (Throwable t) {
            logSoft(className, methodName, t);
            return null;
        }

        Xp.log(TAG, "SKIP (not declared): " + className + "#" + methodName);
        return null;
    }

    private static void logSoft(String className, String methodName, Throwable t) {
        if (t instanceof ClassNotFoundException || t instanceof NoSuchMethodException
                || t instanceof NoSuchFieldException) {
            Xp.log(TAG, "SKIP (absent): " + className + "#" + methodName
                    + " :: " + t.getClass().getSimpleName());
        } else {
            Xp.log(TAG, "hook FAILED: " + className + "#" + methodName + " :: " + t);
        }
    }

    private static void logOnce(String key, String message) {
        if (GATE_LOGGED.add(key)) {
            Xp.log(TAG, message);
        }
    }

    private static Class<?>[] resolve(ClassLoader cl, String... names) throws ClassNotFoundException {
        final Class<?>[] out = new Class<?>[names.length];
        for (int i = 0; i < names.length; i++) {
            out[i] = resolveOne(cl, names[i]);
        }
        return out;
    }

    private static Class<?> resolveOne(ClassLoader cl, String name) throws ClassNotFoundException {
        switch (name) {
            case "boolean":
                return boolean.class;
            case "int":
                return int.class;
            case "long":
                return long.class;
            default:
                return Class.forName(name, false, cl);
        }
    }
}

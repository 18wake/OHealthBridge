/* Adapted from OHealth Fluid Unlock, MIT License.
 * Copyright (c) 2026 OHealth Fluid Unlock contributors.
 * See META-INF/OHealthFluidUnlock-LICENSE.txt.
 */
package dev.ohealth.bridge.fluid;

import android.content.Context;
import android.os.Bundle;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.security.MessageDigest;
import java.util.Map;

import dev.ohealth.bridge.CoreDexResolver;
import dev.ohealth.bridge.Targets;
import dev.ohealth.bridge.Xp;

/**
 * OPPO 健康 6.9.40（未混淆）与 6.11.10+（R8 混淆）的双版本兼容定位层。
 */
public final class OHealthCompat {

    private static final String TAG = "OHealthBridge.Fluid";

    static final String[] EXTERNAL_INJECTOR_CLASSES = {
            "com.heytap.health.watch.notification.impl.fluid.external.ExternalFluidCloudInjector",
            "com.heytap.health.watch.notification.impl.fluid.external.a",
    };

    static final String[] FLUID_CONFIG_CENTER_CLASSES = {
            "com.heytap.health.watch.notification.impl.fluid.FluidConfigCenter",
            "com.heytap.health.watch.notification.impl.fluid.j",
    };

    static final String[] FLUID_MANAGER_CLASSES = {
            "com.heytap.health.watch.notification.impl.fluid.FluidManager",
            "com.heytap.health.watch.notification.impl.fluid.u",
    };

    static final String[] CONVERTER_WORKER_CLASSES = {
            "com.heytap.health.watch.notification.impl.transceiver.convert.ConverterWorker",
            "jg0.f",
            "dd0.f",
    };

    private static volatile Map<String, DexKitResolver.TargetMethod> sDexKitTargets;

    private OHealthCompat() {
    }

    static Context appContext() {
        final Context ctx = Targets.appContext();
        if (ctx != null) {
            return ctx;
        }
        try {
            final Class<?> at = Class.forName("android.app.ActivityThread");
            final Object thread = at.getMethod("currentActivityThread").invoke(null);
            final Object app = thread == null ? null : at.getMethod("getApplication").invoke(thread);
            return app instanceof Context ? (Context) app : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Map<String, DexKitResolver.TargetMethod> dexKitTargets() {
        if (sDexKitTargets == null) {
            synchronized (OHealthCompat.class) {
                if (sDexKitTargets == null) {
                    sDexKitTargets = DexKitResolver.resolveOHealthTargets(appContext());
                }
            }
        }
        return sDexKitTargets;
    }

    public static Method resolveConvertFluidNew(ClassLoader cl) {
        final CoreDexResolver.Targets dex = Targets.coreDex();
        if (dex != null && !dex.fluidConvertClass.isEmpty() && !dex.fluidConvertMethod.isEmpty()) {
            final Class<?> dexCls = findFirstClass(cl, dex.fluidConvertClass);
            if (dexCls != null) {
                Method m = converter(dexCls, dex.fluidConvertMethod);
                if (m != null) return m;
            }
        }
        final Class<?> conv = findFirstClass(cl, CONVERTER_WORKER_CLASSES);
        if (conv != null) {
            Method known = converter(conv, "convertFluidNew");
            if (known == null) known = converter(conv, "f");
            if (known != null) return known;
        }
        DexKitResolver.TargetMethod tm = dexKitTargets().get("convert_fluid_new");
        if (tm == null) return null;
        Class<?> resolved = findFirstClass(cl, tm.className);
        return resolved == null ? null : converter(resolved, tm.methodName);
    }

    static Method converter(Class<?> type, String name) {
        Method hit = null;
        for (Method method : type.getDeclaredMethods()) {
            if (name.equals(method.getName()) && method.getParameterCount() == 3
                    && method.getParameterTypes()[1] == Bundle.class && !method.isSynthetic()) {
                if (hit != null) return null;
                hit = method;
            }
        }
        if (hit != null) hit.setAccessible(true);
        return hit;
    }

    static Class<?> findFirstClass(ClassLoader cl, String... classNames) {
        for (String name : classNames) {
            try {
                return Class.forName(name, false, cl);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    static Object getSingleton(Class<?> cls) {
        if (cls == null) {
            return null;
        }
        try {
            Field f;
            try {
                f = cls.getField("INSTANCE");
            } catch (NoSuchFieldException missing) {
                f = FluidMethods.uniqueField(cls, cls, true);
            }
            f.setAccessible(true);
            return f.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Method findFirstMethod(Class<?> cls, String[] names, Class<?>... paramTypes) {
        if (cls == null) {
            return null;
        }
        for (String name : names) {
            try {
                final Method m = cls.getDeclaredMethod(name, paramTypes);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable t) {
                Xp.log(TAG, "findFirstMethod(" + cls.getName() + "#" + name + "): " + t);
            }
        }
        return null;
    }

    public static Object[] resolveDoInject(ClassLoader cl) {
        try {
            Method hit = FluidMethods.resolve(cl, "inject", EXTERNAL_INJECTOR_CLASSES[1], "a",
                    void.class, Bundle.class);
            Object singleton = getSingleton(hit.getDeclaringClass());
            if (singleton != null || Modifier.isStatic(hit.getModifiers())) return new Object[]{singleton, hit};
        } catch (ReflectiveOperationException | LinkageError ignored) {}
        final Class<?> cls = findFirstClass(cl, EXTERNAL_INJECTOR_CLASSES);
        if (cls != null) {
            final Object inst = getSingleton(cls);
            final Method m = findFirstMethod(cls, new String[]{"doInject", "a"}, Bundle.class);
            if (m != null && (inst != null || Modifier.isStatic(m.getModifiers()))) {
                return new Object[]{inst, m};
            }
        }
        final DexKitResolver.TargetMethod tm = dexKitTargets().get("do_inject");
        final Method m = DexKitResolver.loadMethod(cl, tm, Bundle.class);
        if (m != null) {
            final Object inst = getSingleton(m.getDeclaringClass());
            if (inst != null || Modifier.isStatic(m.getModifiers())) {
                return new Object[]{inst, m};
            }
        }
        return null;
    }

    public static Object[] resolveDoRemove(ClassLoader cl) {
        try {
            Method hit = FluidMethods.resolve(cl, "remove", EXTERNAL_INJECTOR_CLASSES[1], "b",
                    void.class, Bundle.class);
            Object singleton = getSingleton(hit.getDeclaringClass());
            if (singleton != null || Modifier.isStatic(hit.getModifiers())) return new Object[]{singleton, hit};
        } catch (ReflectiveOperationException | LinkageError ignored) {}
        final Class<?> cls = findFirstClass(cl, EXTERNAL_INJECTOR_CLASSES);
        if (cls != null) {
            final Object inst = getSingleton(cls);
            final Method m = findFirstMethod(cls, new String[]{"doRemove", "b"}, Bundle.class);
            if (m != null && (inst != null || Modifier.isStatic(m.getModifiers()))) {
                return new Object[]{inst, m};
            }
        }
        final DexKitResolver.TargetMethod tm = dexKitTargets().get("do_remove");
        final Method m = DexKitResolver.loadMethod(cl, tm, Bundle.class);
        if (m != null) {
            final Object inst = getSingleton(m.getDeclaringClass());
            if (inst != null || Modifier.isStatic(m.getModifiers())) {
                return new Object[]{inst, m};
            }
        }
        return null;
    }

    static Class<?> resolveConfigCenterClass(ClassLoader cl) {
        try {
            return FluidMethods.resolve(cl, "traffic", FLUID_CONFIG_CENTER_CLASSES[1], "h",
                    boolean.class, String.class, String.class).getDeclaringClass();
        } catch (ReflectiveOperationException | LinkageError ignored) {}
        final Class<?> cls = findFirstClass(cl, FLUID_CONFIG_CENTER_CLASSES);
        if (cls != null) {
            return cls;
        }
        final DexKitResolver.TargetMethod tm = dexKitTargets().get("config_center_cls");
        if (tm != null && tm.className != null && !tm.className.isEmpty()) {
            try {
                return Class.forName(tm.className, false, cl);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Method configMethod(Class<?> cls, String resultName, String[] names, Class<?>... params) {
        Method found = null;
        for (Method candidate : cls.getDeclaredMethods()) {
            if (!resultName.equals(candidate.getReturnType().getName())
                    || !java.util.Arrays.equals(params, candidate.getParameterTypes())) continue;
            if (found != null) return findFirstMethod(cls, names, params);
            found = candidate;
        }
        if (found == null) return findFirstMethod(cls, names, params);
        found.setAccessible(true);
        return found;
    }

    static Object getSupportApp(ClassLoader cl, String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return null;
        }
        final Class<?> cls = resolveConfigCenterClass(cl);
        final Object inst = getSingleton(cls);
        if (inst == null) {
            return null;
        }
        final Method m = configMethod(cls, "com.heytap.health.watch.notification.impl.fluid.FluidAppInfo", new String[]{"getSupportApp", "f"}, String.class);
        if (m == null) {
            return null;
        }
        try {
            return m.invoke(inst, pkg);
        } catch (Throwable t) {
            return null;
        }
    }

    static Object getDefaultApps(ClassLoader cl) {
        final Class<?> cls = resolveConfigCenterClass(cl);
        final Object inst = getSingleton(cls);
        if (inst == null) {
            return null;
        }
        final Method m = configMethod(cls, "java.util.List", new String[]{"defaultApps", "c"});
        if (m == null) {
            return null;
        }
        try {
            return m.invoke(inst);
        } catch (Throwable t) {
            return null;
        }
    }

    static Object getSupportAppsMap(ClassLoader cl) {
        final Class<?> cls = resolveConfigCenterClass(cl);
        final Object inst = getSingleton(cls);
        if (inst == null) {
            return null;
        }
        final Method m = findFirstMethod(cls, new String[]{"getSUPPORT_APPS", "e"});
        if (m == null) {
            return null;
        }
        try {
            return m.invoke(inst);
        } catch (Throwable t) {
            return null;
        }
    }

    static String md5Hex(byte[] data) {
        if (data == null || data.length == 0) {
            return "";
        }
        try {
            final byte[] digest = MessageDigest.getInstance("MD5").digest(data);
            final StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }
}

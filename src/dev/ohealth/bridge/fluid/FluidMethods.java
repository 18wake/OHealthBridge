package dev.ohealth.bridge.fluid;

import dev.ohealth.bridge.CoreDexResolver;
import dev.ohealth.bridge.Targets;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** DexKit 只缓存名称，始终用当前进程的 ClassLoader 复核签名。 */
public final class FluidMethods {
    private FluidMethods() {}

    public static Method resolve(ClassLoader cl, String key, String owner, String name,
                                 Class<?> result, Class<?>... params) throws ReflectiveOperationException {
        CoreDexResolver.Targets dex = Targets.coreDex();
        String hit = dex == null ? null : dex.fluidHooks.getProperty("hook." + key);
        return select(cl, hit, owner, name, result, params);
    }

    static Method select(ClassLoader cl, String hit, String owner, String name,
                         Class<?> result, Class<?>... params) throws ReflectiveOperationException {
        if (hit != null && hit.indexOf('#') > 0) {
            int split = hit.indexOf('#');
            try {
                return checked(Class.forName(hit.substring(0, split), false, cl),
                        hit.substring(split + 1), result, params);
            } catch (ReflectiveOperationException | LinkageError ignored) {}
        }
        return checked(Class.forName(owner, false, cl), name, result, params);
    }

    // null 参数仅代表一个被混淆的引用类型，不接受基本类型或歧义重载。
    private static Method checked(Class<?> owner, String name, Class<?> result, Class<?>[] params)
            throws NoSuchMethodException {
        Method match = null;
        outer: for (Method method : owner.getDeclaredMethods()) {
            if (!name.equals(method.getName()) || method.getReturnType() != result
                    || Modifier.isAbstract(method.getModifiers())) continue;
            Class<?>[] actual = method.getParameterTypes();
            if (actual.length != params.length) continue;
            for (int i = 0; i < actual.length; i++) {
                if (params[i] == null ? actual[i].isPrimitive() : actual[i] != params[i]) continue outer;
            }
            if (match != null) throw new NoSuchMethodException("ambiguous " + name);
            match = method;
        }
        if (match == null) throw new NoSuchMethodException(name);
        match.setAccessible(true);
        return match;
    }

    public static boolean converterReady(Class<?> manager) {
        CoreDexResolver.Targets dex = Targets.coreDex();
        if (dex != null && !dex.fluidConvertClass.isEmpty()) {
            try {
                Class<?> converter = Class.forName(dex.fluidConvertClass, false, manager.getClassLoader());
                Field holder = null;
                Field value = null;
                for (Field field : manager.getDeclaredFields()) {
                    if (!Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                    for (Field inner : field.getType().getDeclaredFields()) {
                        if (Modifier.isStatic(inner.getModifiers()) || inner.getType() != converter) continue;
                        if (holder != null) return true;
                        holder = field;
                        value = inner;
                    }
                }
                if (holder != null) {
                    holder.setAccessible(true);
                    value.setAccessible(true);
                    Object instance = holder.get(null);
                    return instance != null && value.get(instance) != null;
                }
            } catch (ReflectiveOperationException | LinkageError ignored) {}
        }
        try {
            Object instance = manager.getField("c").get(null);
            if (instance == null) return false;
            Field inner = instance.getClass().getDeclaredField("a");
            inner.setAccessible(true);
            return inner.get(instance) != null;
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return true;
        }
    }

    public static Field uniqueField(Class<?> owner, Class<?> type, boolean isStatic)
            throws NoSuchFieldException {
        Field match = null;
        for (Field f : owner.getDeclaredFields()) {
            if (f.getType() != type || Modifier.isStatic(f.getModifiers()) != isStatic) continue;
            if (match != null) throw new NoSuchFieldException("ambiguous " + type.getName());
            match = f;
        }
        if (match == null) throw new NoSuchFieldException(type.getName());
        match.setAccessible(true);
        return match;
    }
}

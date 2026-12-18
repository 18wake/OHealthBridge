package com.oplus.wrapper.os;

import java.lang.reflect.Method;

/** 小米上没有 ColorOS 的包装类，读取系统属性时转发给 Android 自身实现。 */
public final class SystemProperties {
    private SystemProperties() {
    }

    private static Object invoke(String name, Object... args) throws Exception {
        Class<?> type = Class.forName("android.os.SystemProperties");
        for (Method method : type.getMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != args.length) {
                continue;
            }
            Class<?>[] parameters = method.getParameterTypes();
            boolean compatible = true;
            for (int i = 0; i < parameters.length; i++) {
                Object value = args[i];
                if (parameters[i] == int.class ? !(value instanceof Integer)
                        : parameters[i] == long.class ? !(value instanceof Long)
                        : parameters[i] == boolean.class ? !(value instanceof Boolean)
                        : !parameters[i].isInstance(value)) {
                    compatible = false;
                    break;
                }
            }
            if (compatible) {
                return method.invoke(null, args);
            }
        }
        return null;
    }

    public static String get(String name) {
        try {
            return String.valueOf(invoke("get", name));
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String get(String name, String def) {
        try {
            Object value = invoke("get", name, def);
            return value == null ? def : String.valueOf(value);
        } catch (Throwable ignored) {
            return def;
        }
    }

    public static boolean getBoolean(String name, boolean def) {
        try {
            return Boolean.parseBoolean(String.valueOf(invoke("getBoolean", name, def)));
        } catch (Throwable ignored) {
            return def;
        }
    }

    public static int getInt(String name, int def) {
        try {
            return Integer.parseInt(String.valueOf(invoke("getInt", name, def)));
        } catch (Throwable ignored) {
            return def;
        }
    }

    public static long getLong(String name, long def) {
        try {
            return Long.parseLong(String.valueOf(invoke("getLong", name, def)));
        } catch (Throwable ignored) {
            return def;
        }
    }
}

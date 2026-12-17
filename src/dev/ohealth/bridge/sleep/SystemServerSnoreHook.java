package dev.ohealth.bridge.sleep;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;

/**
 * system_server Hook：允许 OPPO 健康在后台免弹窗直接启动 AudioRecordService2（麦克风前台服务）。
 */
public final class SystemServerSnoreHook {

    private static final String TAG = "OHealthBridge.SnoreSys";
    private static final String TARGET_PKG = "com.heytap.health";
    private static final String TARGET_SERVICE_FRAGMENT = "AudioRecordService2";
    private static final String ACTIVE_SERVICES_CLASS = "com.android.server.am.ActiveServices";
    private static final String SERVICE_RECORD_CLASS = "com.android.server.am.ServiceRecord";
    private static final int REASON_DENIED = -1;
    private static final int REASON_SYSTEM_ALLOW_LISTED = 300;

    private static volatile boolean sInstalled;

    private SystemServerSnoreHook() {
    }

    public static void install(XposedInterface xp, ClassLoader cl) {
        if (xp == null || cl == null) {
            return;
        }
        synchronized (SystemServerSnoreHook.class) {
            if (sInstalled) {
                return;
            }
            sInstalled = true;
        }

        try {
            Class<?> cls = Class.forName(ACTIVE_SERVICES_CLASS, false, cl);
            Method[] methods = cls.getDeclaredMethods();
            int hookedCount = 0;
            for (int i = 0; i < methods.length; i++) {
                final Method method = methods[i];
                final String name = method.getName();
                if (method.getReturnType() != int.class) {
                    continue;
                }
                if (!isTargetGateMethod(name)) {
                    continue;
                }
                try {
                    method.setAccessible(true);
                    xp.hook(method).intercept(new Xp.MethodHook() {
                        @Override
                        protected Object after(XposedInterface.Chain chain, Object result) {
                            if (!(result instanceof Integer)
                                    || ((Integer) result).intValue() != REASON_DENIED) {
                                return result;
                            }
                            if (isTargetHealthFgsCall(chain.getArgs())) {
                                Xp.log(TAG, "Exempted " + name + " for " + TARGET_PKG);
                                return Integer.valueOf(REASON_SYSTEM_ALLOW_LISTED);
                            }
                            return result;
                        }
                    });
                    hookedCount++;
                } catch (Throwable t) {
                    Xp.log(TAG, "Failed to hook " + name, t);
                }
            }
            Xp.log(TAG, "ActiveServices FGS exemption hooks installed: count=" + hookedCount);
        } catch (Throwable t) {
            sInstalled = false;
            Xp.log(TAG, "ActiveServices FGS hook installation failed", t);
        }
    }

    private static boolean isTargetGateMethod(String name) {
        return "shouldAllowFgsWhileInUsePermissionLocked".equals(name)
                || "shouldAllowFgsStartForegroundNoBindingCheckLocked".equals(name)
                || "shouldAllowFgsStartForegroundWithBindingCheckLocked".equals(name);
    }

    private static boolean isTargetHealthFgsCall(List<Object> args) {
        if (args == null || args.isEmpty()) {
            return false;
        }
        for (int i = 0; i < args.size(); i++) {
            Object arg = args.get(i);
            if (arg == null) {
                continue;
            }
            if (SERVICE_RECORD_CLASS.equals(arg.getClass().getName())) {
                Object pkgObj = readField(arg, "packageName");
                if (!TARGET_PKG.equals(pkgObj)) {
                    return false;
                }
                Object shortName = readField(arg, "shortInstanceName");
                if (shortName != null && String.valueOf(shortName).contains(TARGET_SERVICE_FRAGMENT)) {
                    return true;
                }
                Object nameObj = readField(arg, "name");
                if (nameObj != null && String.valueOf(nameObj).contains(TARGET_SERVICE_FRAGMENT)) {
                    return true;
                }
                return false;
            }
        }
        for (int i = 0; i < args.size(); i++) {
            if (TARGET_PKG.equals(args.get(i))) {
                return true;
            }
        }
        return false;
    }

    private static Object readField(Object obj, String fieldName) {
        Class<?> cls = obj.getClass();
        while (cls != null && cls != Object.class) {
            try {
                Field f = cls.getDeclaredField(fieldName);
                f.setAccessible(true);
                return f.get(obj);
            } catch (NoSuchFieldException ignored) {
                cls = cls.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }
}

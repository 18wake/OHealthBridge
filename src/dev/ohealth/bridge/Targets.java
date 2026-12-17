package dev.ohealth.bridge;

import android.content.Context;
import android.content.pm.ApplicationInfo;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import dev.ohealth.bridge.alarm.AlarmBridge;
import dev.ohealth.bridge.util.Diag;
import io.github.libxposed.api.XposedModule;

/**
 * 目标 App 版本解析器 (v2.20)。
 *
 * GEN_OLD: 6.7.x - 6.9.x  — 关键类名完整可读
 *   (DoNotDisturbManager / DoNotDisturbRepository$Companion / AlarmDataController /
 *    ClockLinkManager / DNDMsgProcessor / SystemUtils / MessageEventBuild / DMHeytap ...)
 * GEN_NEW: 6.10.x+        — R8 混淆改名, 但包结构 / 单例字段名 / 协议类保留
 *   实测 6.10.15 映射:
 *     com.heytap.device.sleep.DoNotDisturbManager               -> com.heytap.device.sleep.d
 *     com.heytap.device.sleep.DoNotDisturbRepository$Companion  -> com.heytap.device.sleep.e
 *     com.heytap.device.data.sporthealth.receive.DNDMsgProcessor-> com.heytap.device.data.sporthealth.receive.q
 *     com.heytap.wearable.watch.clock.manager.AlarmDataController-> com.heytap.wearable.watch.clock.manager.d
 *     com.heytap.wearable.watch.clock.manager.ClockLinkManager  -> com.heytap.wearable.watch.clock.manager.f
 *     com.heytap.health.base.app.SystemUtils                    -> com.heytap.health.base.app.v
 *     com.heytap.health.devicemanager.client.DMHeytap           -> ys.n
 *     com.heytap.health.base.base.GlobalApplicationHolder       -> com.heytap.health.base.base.m
 * GEN_611: 6.11.10，单独解析勿扰、传输和应用上下文锚点。
 * 解析策略: 方法优先按旧名查找, 失败后按实测新名(含参数校验)兜底;
 * 类则旧/新双候选逐个尝试, 两代目标 App 都能命中。
 */
public final class Targets {

    public static final int GEN_OLD = 0;
    public static final int GEN_NEW = 1;
    public static final int GEN_611 = 2;

    private static volatile int sGen = -1;
    private static volatile CoreDexResolver.Targets sDex;

    private Targets() {
    }

    public static void init(XposedModule module, ApplicationInfo appInfo) {
        if (module != null && appInfo != null && sDex == null) {
            sDex = CoreDexResolver.resolve(module, appInfo);
        }
    }

    public static CoreDexResolver.Targets coreDex() {
        return sDex;
    }

    public static String handshakeClassName() {
        return sDex != null ? sDex.handshakeClass : "";
    }

    public static String sysRomVersionMethodName() {
        return sDex != null && !sDex.sysRomVersionMethod.isEmpty() ? sDex.sysRomVersionMethod : "g";
    }

    public static String sysLinkageRomMethodName() {
        return sDex != null && !sDex.sysLinkageRomMethod.isEmpty() ? sDex.sysLinkageRomMethod : "o";
    }

    public static String sysOplusRomMethodName() {
        return sDex != null && !sDex.sysOplusRomMethod.isEmpty() ? sDex.sysOplusRomMethod : "r";
    }

    public static int gen() {
        int g = sGen;
        if (g >= 0) {
            return g;
        }
        synchronized (Targets.class) {
            if (sGen >= 0) {
                return sGen;
            }
            CoreDexResolver.Targets dex = sDex;
            if (hasClass("com.heytap.device.sleep.DoNotDisturbManager")) {
                sGen = GEN_OLD;
            } else if (hasClass("com.heytap.device.sleep.c") && hasClass("ft.n")) {
                sGen = GEN_611;
            } else if (hasClass("com.heytap.device.sleep.d")
                    && hasClass("ys.n")) {
                sGen = GEN_NEW;
            } else if (dex != null && (!dex.dmHolderClass.isEmpty() || !dex.dndManagerClass.isEmpty())) {
                sGen = GEN_611;
            } else if (hasClass("com.heytap.device.sleep.d")
                    && hasClass("com.heytap.device.sleep.e")) {
                sGen = GEN_NEW;
            } else {
                sGen = GEN_OLD;
            }
            return sGen;
        }
    }

    public static boolean isNewGen() {
        return gen() != GEN_OLD;
    }

    private static boolean hasClass(String name) {
        try {
            Xp.findClass(name);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Class<?> pick(String oldName, String newName) throws ClassNotFoundException {
        try {
            return Xp.findClass(oldName);
        } catch (Throwable ignoredOld) {
            return Xp.findClass(newName);
        }
    }

    /* ================= 勿扰 ================= */

    /** DoNotDisturbManager 或其混淆名 */
    public static Class<?> dndManagerClass() throws ClassNotFoundException {
        if (sDex != null && !sDex.dndManagerClass.isEmpty()) {
            try {
                return Xp.findClass(sDex.dndManagerClass);
            } catch (Throwable ignored) {
            }
        }
        if (gen() == GEN_611) {
            try {
                return Xp.findClass("com.heytap.device.sleep.c");
            } catch (Throwable ignored) {
            }
        }
        return pick("com.heytap.device.sleep.DoNotDisturbManager", "com.heytap.device.sleep.d");
    }

    /** DoNotDisturbRepository$Companion 或其混淆名 */
    public static Class<?> dndRepoCompanionClass() throws ClassNotFoundException {
        if (sDex != null && !sDex.dndRepoCompanionClass.isEmpty()) {
            try {
                return Xp.findClass(sDex.dndRepoCompanionClass);
            } catch (Throwable ignored) {
            }
        }
        if (gen() == GEN_611) {
            try {
                return Xp.findClass("com.heytap.device.sleep.d");
            } catch (Throwable ignored) {
            }
        }
        return pick("com.heytap.device.sleep.DoNotDisturbRepository$Companion",
                "com.heytap.device.sleep.e");
    }

    /** DNDMsgProcessor 或其混淆名; 手表 cmd109 勿扰上报入口 */
    public static Class<?> dndMsgProcessorClass() throws ClassNotFoundException {
        if (sDex != null && !sDex.dndMsgProcessorClass.isEmpty()) {
            try {
                return Xp.findClass(sDex.dndMsgProcessorClass);
            } catch (Throwable ignored) {
            }
        }
        if (gen() == GEN_611) {
            try {
                return Xp.findClass("com.heytap.device.data.sporthealth.receive.r");
            } catch (Throwable ignored) {
            }
        }
        return pick("com.heytap.device.data.sporthealth.receive.DNDMsgProcessor",
                "com.heytap.device.data.sporthealth.receive.q");
    }

    /** isPhoneSupportDND(): 0 参数且返回 boolean */
    public static Method dndIsPhoneSupportMethod(Class<?> companion) throws NoSuchMethodException {
        if (sDex != null && !sDex.dndIsPhoneSupportMethod.isEmpty()) {
            try {
                return uniqueMethod(companion, sDex.dndIsPhoneSupportMethod, 0, boolean.class);
            } catch (Throwable ignored) {
            }
        }
        try {
            return Xp.findMethodExact(companion, "isPhoneSupportDND");
        } catch (Throwable ignored) {
            return uniqueMethod(companion, "b", 0, boolean.class);
        }
    }

    /** readDNDFromPhone(): 0 参数返回 DNDProto$DoNotDisturb */
    public static Method dndReadPhoneMethod(Class<?> companion) throws NoSuchMethodException {
        try {
            Class<?> proto = Xp.findClass("com.heytap.health.protocol.dnd.DNDProto$DoNotDisturb");
            if (sDex != null && !sDex.dndReadPhoneMethod.isEmpty()) {
                try {
                    return uniqueMethod(companion, sDex.dndReadPhoneMethod, 0, proto);
                } catch (Throwable ignored) {
                }
            }
            try {
                return Xp.findMethodExact(companion, "readDNDFromPhone");
            } catch (Throwable ignored) {
                try {
                    return uniqueMethod(companion, "d", 0, proto);
                } catch (Throwable ignoredD) {
                    return uniqueMethod(companion, "e", 0, proto);
                }
            }
        } catch (Throwable t) {
            throw new NoSuchMethodException("readDNDFromPhone/" + companion.getName());
        }
    }

    /** changePhoneDND(Z) / (J, Z): 单 boolean 或 (long, boolean) 参数且返回 void */
    public static Method dndChangePhoneMethod(Class<?> companion) throws NoSuchMethodException {
        if (sDex != null && !sDex.dndChangePhoneMethod.isEmpty()) {
            try {
                if (sDex.dndChangePhoneParamCount == 2) {
                    return uniqueMethod(companion, sDex.dndChangePhoneMethod, 2, void.class,
                            long.class, boolean.class);
                }
                return uniqueMethod(companion, sDex.dndChangePhoneMethod, 1, void.class,
                        boolean.class);
            } catch (Throwable ignored) {
            }
        }
        try {
            return Xp.findMethodExact(companion, "changePhoneDND", boolean.class);
        } catch (Throwable ignored) {
            try {
                return uniqueMethod(companion, "a", 1, void.class, boolean.class);
            } catch (Throwable ignored1) {
                return uniqueMethod(companion, "a", 2, void.class, long.class, boolean.class);
            }
        }
    }

    /** readDNDFromDevice(...): 按参数含 Continuation 查找 */
    public static Method dndReadDeviceMethod(Class<?> companion) throws NoSuchMethodException {
        if (sDex != null && !sDex.dndReadDeviceMethod.isEmpty()) {
            for (Method m : companion.getDeclaredMethods()) {
                if (sDex.dndReadDeviceMethod.equals(m.getName())
                        && m.getParameterTypes().length == 1
                        && m.getParameterTypes()[0].getName().contains("Continuation")) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        try {
            Method m = Xp.findMethodExact(companion, "readDNDFromDevice",
                    Class.forName("kotlin.coroutines.Continuation"));
            return m;
        } catch (Throwable ignored) {
            for (Method m : companion.getDeclaredMethods()) {
                if (m.getParameterTypes().length == 1
                        && m.getParameterTypes()[0].getName().contains("Continuation")
                        && m.getReturnType() == Object.class) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        throw new NoSuchMethodException("readDNDFromDevice/" + companion.getName());
    }

    /**
     * 初始化勿扰监听: 优先使用 DexKit 解析到的方法, 兼容 static 与 INSTANCE 调用。
     */
    public static boolean tryInitDnd() {
        try {
            Class<?> mgr = dndManagerClass();
            if (sDex != null && !sDex.dndInitMethod.isEmpty()) {
                Method m = mgr.getDeclaredMethod(sDex.dndInitMethod);
                m.setAccessible(true);
                Object target = Modifier.isStatic(m.getModifiers())
                        ? null : Xp.getStaticObjectField(mgr, "INSTANCE");
                m.invoke(target);
                return true;
            }
            if (isNewGen()) {
                Method m = mgr.getDeclaredMethod("e");
                m.setAccessible(true);
                m.invoke(null);
            } else {
                Object instance = Xp.getStaticObjectField(mgr, "INSTANCE");
                Xp.callMethod(instance, "tryInitDND");
            }
            return true;
        } catch (Throwable t) {
            Xp.log("OHealthBridge", "tryInitDnd failed", t);
            return false;
        }
    }

    /**
     * 走 App 自带全量同步 (读手表 cmd107 + 读手机 + 合并下发);
     * 若新版已移除同步 String 入口 (如 6.13.2), 返回 FAILED 交由 DndSync 直发 MessageEvent(1,108)。
     */
    public static String triggerPhoneDndSync(String reason) {
        try {
            Class<?> mgr = dndManagerClass();
            if (sDex != null) {
                if (sDex.dndSyncMethod.isEmpty()) {
                    return "FAILED: no syncPhoneAndDeviceDND(String) in target version";
                }
                Method m = mgr.getDeclaredMethod(sDex.dndSyncMethod, String.class);
                m.setAccessible(true);
                Object target = Modifier.isStatic(m.getModifiers())
                        ? null : Xp.getStaticObjectField(mgr, "INSTANCE");
                m.invoke(target, reason);
                return "native " + sDex.dndSyncMethod + "(\"" + reason + "\")";
            }
            if (isNewGen()) {
                Method m = mgr.getDeclaredMethod("d", String.class);
                m.setAccessible(true);
                m.invoke(null, reason);
                return "native d(\"" + reason + "\")";
            }
            Object instance = Xp.getStaticObjectField(mgr, "INSTANCE");
            Xp.callMethod(instance, "syncPhoneAndDeviceDND", reason);
            return "native syncPhoneAndDeviceDND(\"" + reason + "\")";
        } catch (Throwable t) {
            return "FAILED: " + t;
        }
    }

    /**
     * 手表 DND 变化入口方法:
     * 旧 gen: onDeviceDNDChanged(Z enable, I statusChangedTime, Z syncOpen);
     * 新 gen: static c(I statusChangedTime, Z enable, Z fromSleep)。
     */
    public static java.lang.reflect.Method deviceDndChangedMethod() throws NoSuchMethodException {
        Class<?> mgr;
        try {
            mgr = dndManagerClass();
        } catch (Throwable t) {
            throw new NoSuchMethodException("dndManager: " + t);
        }
        if (sDex != null && !sDex.dndDeviceChangedMethod.isEmpty()) {
            try {
                Method m = sDex.dndDeviceChangedNewSig
                        ? mgr.getDeclaredMethod(sDex.dndDeviceChangedMethod,
                                int.class, boolean.class, boolean.class)
                        : mgr.getDeclaredMethod(sDex.dndDeviceChangedMethod,
                                boolean.class, int.class, boolean.class);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
            }
        }
        if (!isNewGen()) {
            try {
                return Xp.findMethodExact(mgr, "onDeviceDNDChanged",
                        boolean.class, int.class, boolean.class);
            } catch (Throwable t) {
                throw new NoSuchMethodException("onDeviceDNDChanged: " + t);
            }
        }
        for (java.lang.reflect.Method cand : mgr.getDeclaredMethods()) {
            Class<?>[] p = cand.getParameterTypes();
            if (Modifier.isStatic(cand.getModifiers())
                    && p.length == 3 && p[0] == int.class
                    && p[1] == boolean.class && p[2] == boolean.class) {
                cand.setAccessible(true);
                return cand;
            }
        }
        throw new NoSuchMethodException("deviceDndChanged/" + mgr.getName());
    }

    /* ================= 闹钟 ================= */

    /** AlarmDataController 或其混淆名 */
    public static Class<?> alarmControllerClass() throws ClassNotFoundException {
        if (sDex != null && !sDex.alarmControllerClass.isEmpty()) {
            try {
                return Xp.findClass(sDex.alarmControllerClass);
            } catch (Throwable ignored) {
            }
        }
        return pick("com.heytap.wearable.watch.clock.manager.AlarmDataController",
                "com.heytap.wearable.watch.clock.manager.d");
    }

    /** ClockLinkManager 或其混淆名 */
    public static Class<?> clockLinkManagerClass() throws ClassNotFoundException {
        if (sDex != null && !sDex.clockLinkManagerClass.isEmpty()) {
            try {
                return Xp.findClass(sDex.clockLinkManagerClass);
            } catch (Throwable ignored) {
            }
        }
        return pick("com.heytap.wearable.watch.clock.manager.ClockLinkManager",
                "com.heytap.wearable.watch.clock.manager.f");
    }

    /** 手表闹钟命令入口 (新旧同名类, 首参类型不同: DeviceBasegetRole -> gt.g) */
    public static Class<?> clockSyncHandlerClass() throws ClassNotFoundException {
        return Xp.findClass("com.heytap.wearable.watch.export.ClockSyncHandler");
    }

    /**
     * ClockSyncHandler 在 6.10.15 和 6.11.10 按命令号处理手表侧关闭/贪睡。
     * 成功转交手机闹钟后才跳过 App 原有处理。
     */
    public static boolean dispatchWatchAlarmCommand(Object evt) {
        if (evt == null || !Integer.valueOf(10).equals(Xp.callMethod(evt, "getServiceId"))) {
            return false;
        }
        Object command = Xp.callMethod(evt, "getCommandId");
        if (!(command instanceof Integer)) {
            return false;
        }
        int commandId = (Integer) command;
        switch (commandId) {
            case 9:
            case 24:
                Diag.record("watch_alarm_cmd", "cmd=" + commandId + " dismiss");
                return AlarmBridge.dismissCurrent();
            case 10:
            case 25:
                Diag.record("watch_alarm_cmd", "cmd=" + commandId + " snooze");
                return AlarmBridge.snoozeCurrent();
            default:
                return false;
        }
    }

    /* ================= DM 传输层 ================= */

    /** DMHeytap (旧) / ys.n / ft.n / up.n (新) — 静态字段 managerApi / devicePrimary 同名 */
    public static Class<?> dmHolderClass() throws ClassNotFoundException {
        if (sDex != null && !sDex.dmHolderClass.isEmpty()) {
            try {
                return Xp.findClass(sDex.dmHolderClass);
            } catch (Throwable ignored) {
            }
        }
        if (gen() == GEN_611) {
            try {
                return Xp.findClass("ft.n");
            } catch (Throwable ignored) {
            }
        }
        return pick("com.heytap.health.devicemanager.client.DMHeytap", "ys.n");
    }

    public static Object managerApi() {
        try {
            return Xp.getStaticObjectField(dmHolderClass(), "managerApi");
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean isCurrentConnected() {
        try {
            Object api = managerApi();
            if (api == null) {
                return false;
            }
            Object r = Xp.callMethod(api, "isCurrentConnected");
            return Boolean.TRUE.equals(r);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 主设备消息发送通道:
     * 旧 DMHeytap.devicePrimary.messageApi (DMClientPrimary)
     * 新 dmHolder.devicePrimary.b (dt.h / zp.h, d(MessageEvent)Z)
     */
    public static Object primaryMessageApi() {
        try {
            Object dp = Xp.getStaticObjectField(dmHolderClass(), "devicePrimary");
            if (dp == null) {
                return null;
            }
            Object api = Xp.getObjectField(dp, "messageApi");
            if (api != null) {
                return api;
            }
            api = Xp.getObjectField(dp, "b");
            if (api != null) {
                return api;
            }
            Class<?> msgEvt = Xp.findClass("com.oplus.wearable.linkservice.sdk.common.MessageEvent");
            for (Field f : dp.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                f.setAccessible(true);
                Object cand = f.get(dp);
                if (cand != null && findMessageSendMethod(cand.getClass(), msgEvt) != null) {
                    return cand;
                }
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Method findMessageSendMethod(Class<?> type, Class<?> eventClass) {
        Method m = messageSender(type, "sendMessage", eventClass);
        if (m != null) return m;
        m = messageSender(type, "d", eventClass);
        if (m != null) return m;
        for (Method cand : type.getDeclaredMethods()) {
            Class<?>[] pts = cand.getParameterTypes();
            if (!Modifier.isStatic(cand.getModifiers()) && !cand.isBridge() && !cand.isSynthetic()
                    && pts.length == 1 && pts[0] == eventClass && cand.getReturnType() == boolean.class) {
                cand.setAccessible(true);
                return cand;
            }
        }
        return null;
    }

    /** 只调用已知发送入口，不能把 equals(Object) 或其他单参方法当成发送成功。 */
    public static Method messageSender(Class<?> type, String name, Class<?> eventClass) {
        if (eventClass == Object.class) return null;
        try {
            Method method = Xp.findMethodExact(type, name, eventClass);
            Class<?> result = method.getReturnType();
            if (Modifier.isStatic(method.getModifiers()) || method.isBridge() || method.isSynthetic()
                    || (result != boolean.class && result != Boolean.class
                    && !(result == void.class && "sendMessage".equals(name)))) {
                return null;
            }
            return method;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    public static boolean sendMessageToWatch(Object evt) {
        try {
            Object api = primaryMessageApi();
            if (api == null || evt == null) return false;
            Method method = findMessageSendMethod(api.getClass(), evt.getClass());
            if (method == null) return false;
            Object result = method.invoke(api, evt);
            return method.getReturnType() == void.class || Boolean.TRUE.equals(result);
        } catch (Throwable t) {
            Xp.log("OHealthBridge", "sendMessageToWatch failed", t);
            return false;
        }
    }

    /* ================= 杂项 ================= */

    /** SystemUtils (旧 com.heytap.health.base.app.SystemUtils / 新 …base.app.v) */
    public static Class<?> systemUtilsClass() throws ClassNotFoundException {
        if (sDex != null && !sDex.systemUtilsClass.isEmpty()) {
            try {
                return Xp.findClass(sDex.systemUtilsClass);
            } catch (Throwable ignored) {
            }
        }
        return pick("com.heytap.health.base.app.SystemUtils", "com.heytap.health.base.app.v");
    }

    /** App 全局 Context: 优先 GlobalApplicationHolder / BaseApplication 静态字段 / ActivityThread */
    public static Context appContext() {
        try {
            Class<?> holder = Xp.findClass("com.heytap.health.base.base.GlobalApplicationHolder");
            Method getCtx = holder.getDeclaredMethod("getAppContext");
            getCtx.setAccessible(true);
            Object c = getCtx.invoke(null);
            if (c instanceof Context) {
                return (Context) c;
            }
        } catch (Throwable ignoredOld) {
        }
        try {
            Class<?> baseApp = Xp.findClass("com.heytap.health.base.base.BaseApplication");
            for (Field f : baseApp.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) && Context.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    Object v = f.get(null);
                    if (v instanceof Context) {
                        return (Context) v;
                    }
                }
            }
        } catch (Throwable ignoredBaseApp) {
        }
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) {
                return (Context) app;
            }
        } catch (Throwable ignoredAt) {
        }
        for (String clsName : new String[]{
                "com.heytap.health.base.base.n",
                "com.badlogic.gdx.scenes.scene2d.ui.s",
                "com.heytap.health.base.base.m"
        }) {
            try {
                Class<?> m = Xp.findClass(clsName);
                Object c = null;
                try {
                    Field fa = m.getDeclaredField("a");
                    if (Modifier.isStatic(fa.getModifiers())) {
                        fa.setAccessible(true);
                        c = fa.get(null);
                    }
                } catch (Throwable ignoredField) {
                }
                if (!(c instanceof Context)) {
                    try {
                        Method ma = m.getDeclaredMethod("a");
                        if (Modifier.isStatic(ma.getModifiers())) {
                            ma.setAccessible(true);
                            c = ma.invoke(null);
                        }
                    } catch (Throwable ignoredMethod) {
                    }
                }
                if (c instanceof Context) {
                    return (Context) c;
                }
            } catch (Throwable ignoredNew) {
            }
        }
        return null;
    }

    /* ================= 内部 ================= */

    /** 按 (名称, 参数个数, 返回类型, 参数类型) 精确匹配唯一方法 */
    private static Method uniqueMethod(Class<?> cls, String name, int paramCount,
                                       Class<?> returnType, Class<?>... paramTypes)
            throws NoSuchMethodException {
        Method hit = null;
        for (Class<?> k = cls; k != null && hit == null; k = k.getSuperclass()) {
            for (Method m : k.getDeclaredMethods()) {
                if (!m.getName().equals(name) || m.getParameterTypes().length != paramCount) {
                    continue;
                }
                if (returnType != void.class && m.getReturnType() != returnType) {
                    continue;
                }
                if (returnType == void.class && m.getReturnType() != void.class) {
                    continue;
                }
                boolean ok = true;
                for (int i = 0; i < paramTypes.length; i++) {
                    if (m.getParameterTypes()[i] != paramTypes[i]) {
                        ok = false;
                        break;
                    }
                }
                if (ok) {
                    hit = m;
                    break;
                }
            }
        }
        if (hit == null) {
            throw new NoSuchMethodException(cls.getName() + "#" + name);
        }
        hit.setAccessible(true);
        return hit;
    }
}


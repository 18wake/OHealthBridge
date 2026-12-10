package dev.ohealth.bridge;

import android.content.Context;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import dev.ohealth.bridge.alarm.AlarmBridge;
import dev.ohealth.bridge.util.Diag;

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

    private Targets() {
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
            if (hasClass("com.heytap.device.sleep.DoNotDisturbManager")) {
                sGen = GEN_OLD;
            } else if (hasClass("com.heytap.device.sleep.c") && hasClass("ft.n")) {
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

    /** DoNotDisturbManager 或其混淆名 (com.heytap.device.sleep.d) */
    public static Class<?> dndManagerClass() throws ClassNotFoundException {
        if (gen() == GEN_611) {
            return Xp.findClass("com.heytap.device.sleep.c");
        }
        return pick("com.heytap.device.sleep.DoNotDisturbManager", "com.heytap.device.sleep.d");
    }

    /** DoNotDisturbRepository$Companion 或其混淆名 (com.heytap.device.sleep.e) */
    public static Class<?> dndRepoCompanionClass() throws ClassNotFoundException {
        if (gen() == GEN_611) {
            return Xp.findClass("com.heytap.device.sleep.d");
        }
        return pick("com.heytap.device.sleep.DoNotDisturbRepository$Companion",
                "com.heytap.device.sleep.e");
    }

    /** DNDMsgProcessor 或其混淆名 (…receive.q); 手表 cmd109 勿扰上报入口 */
    public static Class<?> dndMsgProcessorClass() throws ClassNotFoundException {
        if (gen() == GEN_611) {
            return Xp.findClass("com.heytap.device.data.sporthealth.receive.r");
        }
        return pick("com.heytap.device.data.sporthealth.receive.DNDMsgProcessor",
                "com.heytap.device.data.sporthealth.receive.q");
    }

    /** isPhoneSupportDND(): 旧按名; 新 b() 静态, 0 参数且返回 boolean */
    public static Method dndIsPhoneSupportMethod(Class<?> companion) throws NoSuchMethodException {
        try {
            return Xp.findMethodExact(companion, "isPhoneSupportDND");
        } catch (Throwable ignored) {
            return uniqueMethod(companion, "b", 0, boolean.class);
        }
    }

    /** readDNDFromPhone(): 旧按名; 新 d() 静态, 0 参数返回 DNDProto$DoNotDisturb */
    public static Method dndReadPhoneMethod(Class<?> companion) throws NoSuchMethodException {
        try {
            return Xp.findMethodExact(companion, "readDNDFromPhone");
        } catch (Throwable ignored) {
            try {
                Class<?> proto = Xp.findClass(
                        "com.heytap.health.protocol.dnd.DNDProto$DoNotDisturb");
                return uniqueMethod(companion, "d", 0, proto);
            } catch (Throwable t) {
                throw new NoSuchMethodException("readDNDFromPhone/" + companion.getName());
            }
        }
    }

    /** changePhoneDND(Z): 旧按名; 新 a(Z) 静态, 单 boolean 参数且返回 void */
    public static Method dndChangePhoneMethod(Class<?> companion) throws NoSuchMethodException {
        try {
            return Xp.findMethodExact(companion, "changePhoneDND", boolean.class);
        } catch (Throwable ignored) {
            return uniqueMethod(companion, "a", 1, void.class, boolean.class);
        }
    }

    /** readDNDFromDevice(...): 旧按名 (Continuation); 新 c(ContinuationImpl) — 按参数含 Continuation 兜底 */
    public static Method dndReadDeviceMethod(Class<?> companion) throws NoSuchMethodException {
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
     * 初始化勿扰监听: 旧 INSTANCE.tryInitDND() (实例), 新 static e()。
     * 必须在 App 全局 Context 就绪后调用。
     */
    public static boolean tryInitDnd() {
        try {
            Class<?> mgr = dndManagerClass();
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
     * 走 App 自带全量同步 (读手表 cmd107 + 读手机 + 合并下发):
     * 旧 syncPhoneAndDeviceDND(String) 实例方法, 新 static d(String)。
     * 新版 App 的 readDNDFromPhone 已自带 setSupportLinkage(1),
     * 该路径等价旧版自拼 cmd108, 且继承 App 自带的时间戳合并/互斥逻辑。
     */
    public static String triggerPhoneDndSync(String reason) {
        try {
            Class<?> mgr = dndManagerClass();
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
     * 旧 gen: onDeviceDNDChanged(Z enable, I statusChangedTime, Z syncOpen) 实例方法;
     * 新 gen: static c(I statusChangedTime, Z enable, Z fromSleep)。
     * HookEntry 负责按 gen 取参。
     */
    public static java.lang.reflect.Method deviceDndChangedMethod() throws NoSuchMethodException {
        Class<?> mgr;
        try {
            mgr = dndManagerClass();
        } catch (Throwable t) {
            throw new NoSuchMethodException("dndManager: " + t);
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

    /** AlarmDataController 或其混淆名 (…clock.manager.d) */
    public static Class<?> alarmControllerClass() throws ClassNotFoundException {
        return pick("com.heytap.wearable.watch.clock.manager.AlarmDataController",
                "com.heytap.wearable.watch.clock.manager.d");
    }

    /** ClockLinkManager 或其混淆名 (…clock.manager.f) */
    public static Class<?> clockLinkManagerClass() throws ClassNotFoundException {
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

    /** DMHeytap (旧) / ys.n (新) — 静态字段 managerApi / devicePrimary 两代同名 */
    public static Class<?> dmHolderClass() throws ClassNotFoundException {
        if (gen() == GEN_611) {
            return Xp.findClass("ft.n");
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
     * 新 ys.n.devicePrimary.b (dt.h, d(MessageEvent)Z)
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
            return Xp.getObjectField(dp, "b");
        } catch (Throwable t) {
            return null;
        }
    }

    /** sendMessage(MessageEvent): 旧按名, 新在通道类上找唯一 (MessageEvent) 参数方法 */
    public static boolean sendMessageToWatch(Object evt) {
        try {
            Object api = primaryMessageApi();
            if (api == null || evt == null) {
                return false;
            }
            Class<?> evtCls = evt.getClass();
            if (gen() == GEN_611) {
                try {
                    Object r = Xp.findMethodExact(api.getClass(), "d", evtCls).invoke(api, evt);
                    return !(r instanceof Boolean) || (Boolean) r;
                } catch (Throwable ignored) {
                }
            }
            try {
                Method m = api.getClass().getMethod("sendMessage", evtCls);
                Object r = m.invoke(api, evt);
                return !(r instanceof Boolean) || (Boolean) r;
            } catch (Throwable ignoredName) {
            }
            Method best = null;
            int bestScore = -1;
            StringBuilder sigs = new StringBuilder();
            for (Class<?> c = api.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Method m : c.getDeclaredMethods()) {
                    Class<?>[] p = m.getParameterTypes();
                    if (p.length != 1) {
                        continue;
                    }
                    if (sigs.length() < 300) {
                        if (sigs.length() > 0) {
                            sigs.append(", ");
                        }
                        sigs.append(m.getName()).append('(').append(p[0].getSimpleName())
                                .append(")->").append(m.getReturnType().getSimpleName());
                    }
                    if (!p[0].isAssignableFrom(evtCls)) {
                        continue;
                    }
                    int score = 1;
                    if (p[0] == evtCls) {
                        score += 2;
                    }
                    Class<?> rt = m.getReturnType();
                    if (rt == boolean.class || rt == Boolean.class) {
                        score += 4;
                    }
                    if (score > bestScore) {
                        bestScore = score;
                        best = m;
                    }
                }
            }
            if (best != null) {
                best.setAccessible(true);
                Object r = best.invoke(api, evt);
                return !(r instanceof Boolean) || (Boolean) r;
            }
            Xp.log("OHealthBridge", "sendMessageToWatch no matching method on "
                    + api.getClass().getName() + " for " + evtCls.getName() + "; 1-arg methods: [" + sigs + "]");
            return false;
        } catch (Throwable t) {
            Xp.log("OHealthBridge", "sendMessageToWatch failed", t);
            return false;
        }
    }

    /* ================= 杂项 ================= */

    /** SystemUtils (旧 com.heytap.health.base.app.SystemUtils / 新 …base.app.v) */
    public static Class<?> systemUtilsClass() throws ClassNotFoundException {
        return pick("com.heytap.health.base.app.SystemUtils", "com.heytap.health.base.app.v");
    }

    /** App 全局 Context: 旧 GlobalApplicationHolder.getAppContext() / 新 base.base.m.a() 静态 */
    public static Context appContext() {
        try {
            Class<?> holder = Xp.findClass("com.heytap.health.base.base.GlobalApplicationHolder");
            Object c = Xp.callStaticMethod(holder, "getAppContext");
            if (c instanceof Context) {
                return (Context) c;
            }
        } catch (Throwable ignoredOld) {
        }
        try {
            Class<?> m = Xp.findClass(gen() == GEN_611
                    ? "com.badlogic.gdx.scenes.scene2d.ui.s" : "com.heytap.health.base.base.m");
            Object c = Xp.getStaticObjectField(m, "a");
            if (!(c instanceof Context) && gen() != GEN_611) {
                c = Xp.callStaticMethod(m, "a");
            }
            if (c instanceof Context) {
                return (Context) c;
            }
        } catch (Throwable ignoredNew) {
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


package dev.ohealth.bridge.fluid;

import io.github.libxposed.api.XposedInterface;

/** 设置页兼容入口，独立于旧版发送闸门；原生 Seedling 模式同样需要安装。 */
public final class FluidSettingsHooks {
    private static final String VIEW_MODEL =
            "com.heytap.health.watch.notification.impl.ui.FluidViewModel";
    private static boolean installed;

    private FluidSettingsHooks() {}

    public static synchronized void install(ClassLoader cl, XposedInterface xp,
                                            boolean isMainProcess) {
        if (!isMainProcess || cl == null || xp == null || installed) return;
        installed = true;
        FluidSettingsGate.install(cl, xp);
        CrashGuard.install(cl, xp);
    }

    /** 设置页跳过 Pantanal Content SDK 查询，其他调用保留各自发送模式的支持判定。 */
    public static boolean isSettingsQuery() {
        return isSettingsQuery(Thread.currentThread().getStackTrace());
    }

    static boolean isSettingsQuery(StackTraceElement[] stack) {
        if (stack == null) return false;
        for (StackTraceElement frame : stack) {
            if (frame == null) continue;
            String name = frame.getClassName();
            if (VIEW_MODEL.equals(name) || name.startsWith(VIEW_MODEL + "$")) return true;
        }
        return false;
    }
}

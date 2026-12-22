package dev.ohealth.bridge.fluid;

/** 验证设置页的调用栈判定不会覆盖原生初始化、数据通道及相似类名。 */
public final class FluidSettingsHooksTest {
    private static int checks;
    private static void check(boolean expected, String... names) {
        StackTraceElement[] stack = new StackTraceElement[names.length];
        for (int i = 0; i < names.length; i++) {
            stack[i] = names[i] == null ? null
                    : new StackTraceElement(names[i], "invoke", "Test.java", 1);
        }
        if (FluidSettingsHooks.isSettingsQuery(stack) != expected) {
            throw new AssertionError("settings scope check " + checks);
        }
        checks++;
    }
    public static void main(String[] args) {
        String vm = "com.heytap.health.watch.notification.impl.ui.FluidViewModel";
        check(true, vm);
        check(true, "com.oplus.seedling.sdk.SeedlingSdk", vm + "$loadData$1");
        check(true, null, vm + "$loadData$1$1");
        check(false, vm + "Other");
        check(false, "other.package.FluidViewModel");
        check(false, "pantanal.app.seedling.r", "dev.ohealth.bridge.miums.NativeSeedlingClient");
        check(false, "com.oplus.seedling.sdk.SeedlingSdk", "pantanal.internal.datachannel.d");
        check(false);
        check(false, (String) null);
        if (FluidSettingsHooks.isSettingsQuery((StackTraceElement[]) null)) {
            throw new AssertionError("null stack");
        }
        checks++;
        System.out.println("FluidSettingsHooksTest: " + checks + " checks passed");
    }
}

package dev.ohealth.bridge.miums;

/** 高德原生首卡与已有通道本地兜底的发布受理策略；纯 JVM，不依赖 Android。 */
public final class NativePublishPolicyTest {
    private static int checks;

    private static void check(boolean value) {
        checks++;
        if (!value) throw new AssertionError("check " + checks + " failed");
    }

    public static void main(String[] args) {
        localChannelChecks();
        acceptedChecks();
        faultScenarioChecks();
        System.out.println("NativePublishPolicyTest checks=" + checks);
    }

    private static void localChannelChecks() {
        check(NativePublishPolicy.localChannelCanDeliver(false, true, false, "instance", "instance"));
        check(!NativePublishPolicy.localChannelCanDeliver(true, true, false, "instance", "instance"));
        check(!NativePublishPolicy.localChannelCanDeliver(false, false, false, "instance", "instance"));
        check(!NativePublishPolicy.localChannelCanDeliver(false, true, true, "instance", "instance"));
        check(!NativePublishPolicy.localChannelCanDeliver(false, true, false, null, "instance"));
        check(!NativePublishPolicy.localChannelCanDeliver(false, true, false, "instance", null));
        check(!NativePublishPolicy.localChannelCanDeliver(false, true, false, "old", "new"));
    }

    private static void acceptedChecks() {
        check(NativePublishPolicy.accepted(true, false));
        check(NativePublishPolicy.accepted(true, true));
        check(NativePublishPolicy.accepted(false, true));
        check(!NativePublishPolicy.accepted(false, false));
    }

    private static void faultScenarioChecks() {
        // 首次建卡：Provider 返回空时只会记下本地镜像/pendingWrite，没有可投递通道。
        // 原实现此时仍返回 true，AmapFluidBridge 会取消首卡重试；修复后必须返回 false。
        boolean firstCardProviderWrote = false;
        boolean firstCardHasChannel = NativePublishPolicy.localChannelCanDeliver(
                false, true, false, null, "first-card");
        check(!firstCardHasChannel);
        check(!NativePublishPolicy.accepted(firstCardProviderWrote, firstCardHasChannel));

        // Provider 在有限重试内恢复：非空写入直接受理，高德停止重试并继续原生建卡。
        check(NativePublishPolicy.accepted(true, false));

        // Provider 持续不可达直到超时：重试的 false 结果进入既有兼容卡兜底；
        // 即使旧镜像和 pendingWrite 仍在，也不会被误报为已受理。
        check(!NativePublishPolicy.accepted(false, false));

        // 已登记且实例匹配的实时通道：本地镜像可继续更新，仍可直接受理。
        boolean existing = NativePublishPolicy.localChannelCanDeliver(
                false, true, false, "existing-instance", "existing-instance");
        check(NativePublishPolicy.accepted(false, existing));

        // 清空尚未送达、通道关闭、未登记或业务实例变化都不能拿旧卡硬投。
        check(!NativePublishPolicy.localChannelCanDeliver(true, true, false,
                "existing-instance", "existing-instance"));
        check(!NativePublishPolicy.localChannelCanDeliver(false, true, true,
                "existing-instance", "existing-instance"));
        check(!NativePublishPolicy.localChannelCanDeliver(false, false, false,
                "existing-instance", "existing-instance"));
        check(!NativePublishPolicy.localChannelCanDeliver(false, true, false,
                "existing-instance", "next-instance"));
    }
}

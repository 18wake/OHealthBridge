package dev.ohealth.bridge.miums;

/**
 * 一次原生建卡的 publish 是否真正被受理。
 *
 * Provider 成功写入时直接受理。Provider 不可达时，只有本来就能接收本地镜像的
 * 既有实时通道才算受理；首次建卡没有通道，不能以“已存本地镜像”为由取消高德
 * 侧的有限重试。这里只判断资格，具体摘要、退避与尝试次数仍由 deliverLocally 管。
 */
final class NativePublishPolicy {
    private NativePublishPolicy() {}

    static boolean localChannelCanDeliver(boolean pendingClear, boolean wasRegistered,
                                          boolean closed, String targetInstanceId,
                                          String stateInstanceId) {
        return !pendingClear && wasRegistered && !closed
                && targetInstanceId != null && targetInstanceId.equals(stateInstanceId);
    }

    static boolean accepted(boolean providerAccepted, boolean localChannelDeliverable) {
        return providerAccepted || localChannelDeliverable;
    }
}

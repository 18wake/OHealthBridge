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

    /** 同一卡位重新建公交卡时，仅在新实例缺少订阅时补一次决策通知。 */
    static final class TransitRefresh {
        private long instance;
        private long due = Long.MAX_VALUE;

        synchronized void published(long id, UmsBusiness.Frame frame, long elapsed) {
            if (!"transit".equals(frame.variant)) {
                instance = 0L;
                due = Long.MAX_VALUE;
                return;
            }
            if (id != instance) {
                due = instance == 0L ? Long.MAX_VALUE : elapsed + 500L;
                instance = id;
            }
            if (frame.terminal) cancel();
        }

        synchronized void cancel() {
            due = Long.MAX_VALUE;
        }

        // 返回 0 表示本次补发，正数表示剩余等待时间。超时交回常规恢复流程。
        synchronized long poll(long id, boolean subscribed, long elapsed) {
            if (id != instance || due == Long.MAX_VALUE) return Long.MAX_VALUE;
            if (subscribed || elapsed - due >= 4500L) {
                cancel();
                return Long.MAX_VALUE;
            }
            if (elapsed < due) return due - elapsed;
            cancel();
            return 0L;
        }
    }
}

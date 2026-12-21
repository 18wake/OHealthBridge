package dev.ohealth.bridge.fluid;

/** Provider 被系统冻结而暂时拒绝 Binder 事务时的有限重试窗口。 */
final class NativeStartRetry {
    static final long GRACE_MS = 3_000L;
    static final long INTERVAL_MS = 80L;

    private long firstFailureAt = -1L;

    /** 记录首次失败；窗口内返回 true，截止后返回 false。 */
    boolean arm(long now) {
        if (firstFailureAt < 0L) firstFailureAt = now;
        return now - firstFailureAt < GRACE_MS;
    }

    /** 下一次重试的延迟；窗口已关闭时返回 -1。 */
    long nextDelay(long now) {
        if (firstFailureAt < 0L) return -1L;
        long remaining = firstFailureAt + GRACE_MS - now;
        return remaining <= 0L ? -1L : Math.min(INTERVAL_MS, remaining);
    }

    void reset() {
        firstFailureAt = -1L;
    }
}
